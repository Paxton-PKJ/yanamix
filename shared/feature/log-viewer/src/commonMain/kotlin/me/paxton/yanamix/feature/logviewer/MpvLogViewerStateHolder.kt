package me.paxton.yanamix.feature.logviewer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogEntry
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSnapshot
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore

/**
 * 日志查看器的数据源。应用日志与 mpv 后端日志是**两条独立的流**，不合并时间线（ADR-0048 决策 27f）。
 */
enum class LogViewerSource {
    App,
    Mpv,
}

/**
 * mpv 日志的筛选条件。
 *
 * 三维刻意都来自 mpv **原生就有**的结构化字段，不从正文里解析任何东西：
 * - [minLevel]：mpv 每条日志自带级别，是最有效的降噪维度。
 * - [modules]：mpv 的 `prefix` 就是模块名（`vo/gpu-next` / `ffmpeg/demuxer` / `cplayer` …），排查
 *   「是解码问题还是 VO 问题」时这一维直接给出答案。
 * - [query]：mpv 正文是自由文本且信息密度高（编解码器名、分辨率、错误串），子串匹配比任何结构化拆分都实用。
 */
data class MpvLogFilter(
    /** 最低级别（含）。null＝不筛。语义与应用日志一致（[MpvLogLevel] 严重度升序）。 */
    val minLevel: MpvLogLevel? = null,
    /** 选中的模块前缀；**空集＝全部**（而不是「一个都不要」）。 */
    val modules: Set<String> = emptySet(),
    /** 正文/模块名子串（忽略大小写）。空串＝不筛。 */
    val query: String = "",
)

/** 模块筛选 chip 的一项：模块名 + 在当前（等级/搜索筛选后）结果中的条数。 */
data class MpvModuleFacet(
    val prefix: String,
    val count: Int,
)

/** 二级节点：一次会话内按 mpv 模块聚合的日志。 */
data class MpvModuleNode(
    val prefix: String,
    val entries: List<MpvLogEntry>,
    val maxLevel: MpvLogLevel,
)

/**
 * 顶层节点：一次播放会话。
 *
 * 为什么用「会话 → 模块 → 日志行」这两级而不照搬应用日志的「操作 → 请求 → 行」：mpv 日志里没有
 * 「操作」和「请求」这两个概念，硬套只会造出空层。而这两维是 mpv 日志实际具备且诊断上最要紧的
 * ——「哪一次播放」把首尾相连的流切成可读单元，「哪个模块」直接指向子系统。层级深度与应用日志相同，
 * 不为了展示而加深。
 */
data class MpvSessionNode(
    val sessionId: Long,
    /** 会话标签（通常是媒体标题）。会话记录已被淘汰或为播放前日志时为 null，由展示层兜底。 */
    val label: String?,
    val startedAt: Long?,
    val entryCount: Int,
    val maxLevel: MpvLogLevel,
    val modules: List<MpvModuleNode>,
    /** 排序时间：会话开始时刻，取不到时回退到组内最早条目。 */
    val sortTimestamp: Long,
)

sealed interface MpvLogViewerUiState {
    data object Loading : MpvLogViewerUiState

    data class Content(
        val sessions: List<MpvSessionNode>,
        /** 缓冲内总条数（不受筛选影响），用于「共 N 条」。 */
        val totalCount: Int,
        /** 通过当前筛选的条数。 */
        val matchedCount: Int,
        /** 可选模块（由**当前等级/搜索筛选后**的结果派生，故切换模块选择不会让 chip 列表跳动）。 */
        val availableModules: List<MpvModuleFacet>,
        val filter: MpvLogFilter,
    ) : MpvLogViewerUiState

    data class Error(val message: String) : MpvLogViewerUiState
}

/**
 * mpv 日志视图的状态持有者。
 *
 * 与 [LogViewerStateHolder] 是**并列的两个 Holder**，不是继承或改造——应用日志侧一行未改（用户要求
 * 「现有应用日志行为尽量保持完全不变」），而两者的筛选维度与树结构本就不同。共用的是**机制**：
 * 实时追加的门控方式、150ms 合并窗口、读取+建树切到后台 dispatcher，全部与应用日志侧同一套写法，
 * 使两个源的观感与性能特征一致。
 *
 * 采集与展示解耦：[MpvLogStore] **始终在采集**（有界环形缓冲，代价固定），本 Holder 只在
 * 「实时追加开启 且 当前源可见」时才重建视图。这是有意的——用户打开日志查看器通常是因为**已经**
 * 出了问题，若不打开就不采集，那时想看的那段恰好没有。
 */
class MpvLogViewerStateHolder(
    private val store: MpvLogStore,
    scope: CoroutineScope,
    private val workDispatcher: CoroutineContext = Dispatchers.Default,
    private val logger: AppLogger? = null,
) {
    private val _state = MutableStateFlow<MpvLogViewerUiState>(MpvLogViewerUiState.Loading)
    val state: StateFlow<MpvLogViewerUiState> = _state.asStateFlow()

    private val _autoRefreshEnabled = MutableStateFlow(true)
    val autoRefreshEnabled: StateFlow<Boolean> = _autoRefreshEnabled.asStateFlow()

    private val _visible = MutableStateFlow(false)

    private var filter = MpvLogFilter()

    // 写回代次（最新的赢），与应用日志侧同一机制：每次输入一个字符都会触发一次 applyFilter，读取跑在
    // workDispatcher 上，完成顺序可能颠倒；只有代次仍是最新的读取结果才写回。
    private var readGeneration = 0L

    init {
        scope.launch { load() }
        scope.launch {
            combine(_autoRefreshEnabled, _visible) { enabled, visible -> enabled && visible }
                .collectLatest { active ->
                    if (!active) return@collectLatest
                    // 订阅即得一次（MpvLogStore.changes 与 LogStorage.changes 同一契约）：首条信号就是
                    // 「补上订阅之前已有内容」的全量读取。不能在此之前自己先读一次，否则「读完」与
                    // 「订阅上」之间的写入信号会丢。
                    store.changes.collect {
                        if (_state.value is MpvLogViewerUiState.Content) {
                            refreshSilently()
                        } else {
                            load()
                        }
                        delay(REFRESH_COALESCE_WINDOW_MS)
                    }
                }
        }
    }

    fun setAutoRefreshEnabled(enabled: Boolean) {
        _autoRefreshEnabled.value = enabled
    }

    fun toggleAutoRefresh() {
        _autoRefreshEnabled.value = !_autoRefreshEnabled.value
    }

    /**
     * 可见性门控。注意它是**按源**的：切到应用日志时本 Holder 置不可见，停止重建视图
     * （采集不停，见类注释）。
     */
    fun setVisible(visible: Boolean) {
        _visible.value = visible
    }

    suspend fun load() {
        val generation = ++readGeneration
        _state.value = MpvLogViewerUiState.Loading
        try {
            val content = readContent(filter)
            if (generation == readGeneration) _state.value = content
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logger?.log(LogLevel.Error, LogTag, "Failed to load mpv logs", cause = e)
            if (generation == readGeneration) {
                _state.value = MpvLogViewerUiState.Error(
                    presentOperationalError(OperationalErrorCode.MpvLogViewerReadFailed),
                )
            }
        }
    }

    /** 静默刷新：沿用当前筛选重读，不切 Loading 态、失败保留现有内容（与应用日志侧同口径）。 */
    suspend fun refreshSilently() {
        if (_state.value !is MpvLogViewerUiState.Content) return
        val generation = ++readGeneration
        try {
            val fresh = readContent(filter)
            if (generation != readGeneration) return
            if (_state.value !is MpvLogViewerUiState.Content) return
            _state.value = fresh
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 静默失败：保留当前内容，等下一轮或用户手动操作。
        }
    }

    suspend fun applyFilter(next: MpvLogFilter) {
        filter = next
        val generation = ++readGeneration
        try {
            val fresh = readContent(next)
            // 期间又改了筛选或清空：本次结果已过期，丢弃（最新的赢）。
            if (generation != readGeneration) return
            // 期间状态可能已被清空等操作改成非 Content；与应用日志侧同口径，过期结果丢弃即可。
            if (_state.value !is MpvLogViewerUiState.Content && _state.value !is MpvLogViewerUiState.Loading) return
            _state.value = fresh
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logger?.log(LogLevel.Error, LogTag, "Failed to filter mpv logs", cause = e)
            if (generation == readGeneration) {
                _state.value = MpvLogViewerUiState.Error(
                    presentOperationalError(OperationalErrorCode.MpvLogViewerReadFailed),
                )
            }
        }
    }

    suspend fun setMinLevel(level: MpvLogLevel?) = applyFilter(filter.copy(minLevel = level))

    suspend fun setQuery(query: String) = applyFilter(filter.copy(query = query))

    /** 切换某个模块的选中态。空集＝全部，故取消最后一个等于回到「全部」。 */
    suspend fun toggleModule(prefix: String) {
        val next = filter.modules.toMutableSet()
        if (!next.remove(prefix)) next += prefix
        applyFilter(filter.copy(modules = next))
    }

    suspend fun clearModuleSelection() = applyFilter(filter.copy(modules = emptySet()))

    suspend fun clearLogs() {
        val generation = ++readGeneration
        try {
            store.clear()
            val content = readContent(filter)
            if (generation == readGeneration) _state.value = content
            logger?.log(
                level = LogLevel.Info,
                tag = "MpvLogViewerStateHolder",
                message = "mpv logs cleared",
                context = LogContext(
                    operation = "mpv_logs_cleared",
                    extras = mapOf(LogContext.EXTRA_DIAGNOSTIC_OUTCOME to "cleared"),
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logger?.log(LogLevel.Error, LogTag, "Failed to clear mpv logs", cause = e)
            _state.value = MpvLogViewerUiState.Error(
                presentOperationalError(OperationalErrorCode.MpvLogViewerClearFailed),
            )
        }
    }

    /**
     * 读取 + 建树，**在后台 dispatcher 上执行**。
     *
     * 与应用日志侧同一理由：Holder 的作用域派生自壳层 `rememberCoroutineScope()`（桌面即 AWT EDT），
     * 而这里要对至多 5000 条做筛选、分组、排序并重建整棵树，实时追加下最快每 150ms 一次。留在 UI 线程
     * 会把「置顶看日志 + 操作主窗口」做成主窗口掉帧。mpv 日志的密度高于业务日志，这一点比应用日志侧更要紧。
     */
    private suspend fun readContent(filter: MpvLogFilter): MpvLogViewerUiState.Content =
        withContext(workDispatcher) {
            buildMpvLogContent(store.snapshot(), filter)
        }

    private companion object {
        const val LogTag = "MpvLogViewerStateHolder"
    }
}

/**
 * 把一次快照按当前筛选组装成视图内容。纯函数，可单测。
 *
 * 筛选顺序是**分面式**的：先按等级与搜索得到 base，模块 chip 由 base 派生，最后才应用模块选择。
 * 这样勾选/取消某个模块不会让 chip 列表本身跳动——否则取消某项后它可能连 chip 都消失，无法再勾回来。
 */
internal fun buildMpvLogContent(
    snapshot: MpvLogSnapshot,
    filter: MpvLogFilter,
): MpvLogViewerUiState.Content {
    val query = filter.query.trim()
    val base = snapshot.entries.filter { entry ->
        (filter.minLevel == null || entry.level >= filter.minLevel) &&
            (query.isEmpty() || entry.matches(query))
    }

    val facets = base
        .groupingBy { it.prefix }
        .eachCount()
        // 按条数降序：模块 chip 的首要用途是**压掉噪声大户**，把它们排在最前最省操作。
        // 同条数时按名字排序，使列表在刷新之间稳定、不因 Map 顺序抖动。
        .entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .map { MpvModuleFacet(prefix = it.key, count = it.value) }

    val matched = if (filter.modules.isEmpty()) base else base.filter { it.prefix in filter.modules }

    return MpvLogViewerUiState.Content(
        sessions = buildMpvSessionNodes(matched, snapshot),
        totalCount = snapshot.totalCount,
        matchedCount = matched.size,
        availableModules = facets,
        filter = filter,
    )
}

private fun MpvLogEntry.matches(query: String): Boolean =
    line.contains(query, ignoreCase = true) || prefix.contains(query, ignoreCase = true)

private fun buildMpvSessionNodes(
    entries: List<MpvLogEntry>,
    snapshot: MpvLogSnapshot,
): List<MpvSessionNode> {
    if (entries.isEmpty()) return emptyList()
    val sessionsById = snapshot.sessions.associateBy { it.id }

    return entries
        .groupBy { it.sessionId }
        .map { (sessionId, sessionEntries) ->
            val record = sessionsById[sessionId]
            val modules = sessionEntries
                .groupBy { it.prefix }
                .map { (prefix, moduleEntries) ->
                    MpvModuleNode(
                        prefix = prefix,
                        // 组内按到达序号升序：同毫秒多条也保持真实先后（mpv 一帧可发多条）。
                        entries = moduleEntries.sortedBy { it.sequence },
                        maxLevel = moduleEntries.maxOf { it.level },
                    )
                }
                // 先按最高级别降序（Fatal/Error 的模块置顶，排查时第一眼就看到出问题的子系统），
                // 同级别再按条数降序。
                .sortedWith(
                    compareByDescending<MpvModuleNode> { it.maxLevel }.thenByDescending { it.entries.size },
                )
            MpvSessionNode(
                sessionId = sessionId,
                label = record?.label,
                startedAt = record?.startedAt,
                entryCount = sessionEntries.size,
                maxLevel = sessionEntries.maxOf { it.level },
                modules = modules,
                // 会话开始时刻优先；会话记录已被淘汰时回退到组内最早条目。
                // 用开始时刻而非「最早条目」作为主依据，使新会话总是浮到顶部——会话是有界时间段、
                // 号码单调递增，不会出现应用日志那种「节点被钉在首次出现时刻后不断下沉」的问题
                // （ADR-0048 决策 24）。
                sortTimestamp = record?.startedAt ?: sessionEntries.minOf { it.timestamp },
            )
        }
        .sortedByDescending { it.sortTimestamp }
}

/**
 * 与应用日志侧同值同理：一条日志的到达可能改变整棵树，故每次刷新都是「重读 + 全量重建」。
 * mpv 在 `msg-level=all=v` 下一帧可发多条，合并窗口在此比应用日志侧更必要。
 */
private const val REFRESH_COALESCE_WINDOW_MS = 150L

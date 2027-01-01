package me.paxton.yanamix.feature.synccenter

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.sync.SyncQueueObservation
import me.paxton.yanamix.data.sync.SyncQueueRow
import me.paxton.yanamix.data.sync.SyncQueueSnapshot
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.SyncErrorKind
import me.paxton.yanamix.domain.repository.ServerRepository

/**
 * 同步中心 sheet 内容的持有者：把队列观察状态投影成 [SyncCenterUiState]，并把用户动作原样转发给
 * [SyncQueueActions]。
 *
 * **订阅只建一次。** [observations] 在 `init` 里收集一次，不随 sheet 开合重订——sheet 的开合是 app-shell 的
 * `syncSheetOpen` 布尔（.4），与本 holder 的生命周期无关。本模块存在「订阅建立次数失控」的结构性风险
 * （sheet 反复开合 + 状态回写），故这条由测试逐次钉住。
 *
 * **动作一律只转发，不做任何本地列表修改。** 列表变化**只能**来自上游重发射：删掉一行 Pending 后，
 * 本地值的回退由既有 SQL 派生完成（ADR-0072 决策 A），因此界面侧**不得**在动作路径上自行增删行，
 * 否则会出现第二套失效传播路径。唯一例外是 [ClearConfirm] 与 `actionError`——它们与列表内容正交，
 * 不改变队列行。
 *
 * @param observations 类型化队列观察状态流。生产来源是 `SyncQueueObserver.observation`。
 * @param serverRepository 只用于把 `serverId` 换成显示名（见 [resolveServerNames]）。
 */
class SyncCenterStateHolder(
    observations: Flow<SyncQueueObservation>,
    private val actions: SyncQueueActions,
    private val serverRepository: ServerRepository,
    private val scope: CoroutineScope,
    private val onRefreshQueue: () -> Unit = {},
) {
    /**
     * 兼容快照流构造：把 [Flow<SyncQueueSnapshot>] 适配为单次订阅的 [SyncQueueObservation] 流，
     * 供既有直接驱动快照流的测试复用。
     */
    constructor(
        queue: Flow<SyncQueueSnapshot>,
        actions: SyncQueueActions,
        serverRepository: ServerRepository,
        scope: CoroutineScope,
    ) : this(
        observations = queue
            .map<SyncQueueSnapshot, SyncQueueObservation> { SyncQueueObservation.Ready(it) }
            .catch { cause ->
                if (cause is CancellationException) throw cause
                emit(
                    SyncQueueObservation.Error(
                        DomainError.StorageFailure(
                            message = "Failed to observe sync queue.",
                            cause = cause::class.simpleName ?: "Throwable",
                            code = DomainErrorCode.SyncQueueReadFailed,
                        ),
                    ),
                )
            },
        actions = actions,
        serverRepository = serverRepository,
        scope = scope,
    )

    private val mutableState = MutableStateFlow<SyncCenterUiState>(SyncCenterUiState.Loading)

    val state: StateFlow<SyncCenterUiState> = mutableState.asStateFlow()

    /** 已解析过名字的 serverId 集合；集合不变时不重查（无轮询）。 */
    private var resolvedServerIds: Set<String>? = null

    /** `serverId -> 显示名`。查不到的 id 不在此表内，由 [ServerGroup.serverName] 回落为 id 原文。 */
    private var serverNames: Map<String, String> = emptyMap()

    init {
        scope.launch {
            observations
                .catch { cause ->
                    if (cause is CancellationException) throw cause
                    emit(
                        SyncQueueObservation.Error(
                            DomainError.StorageFailure(
                                message = "Failed to observe sync queue.",
                                cause = cause::class.simpleName ?: "Throwable",
                                code = DomainErrorCode.SyncQueueReadFailed,
                            ),
                        ),
                    )
                }
                .collect { observation -> onObservation(observation) }
        }
    }

    /** 手动重试读取队列（用于 [SyncCenterUiState.Error] 态恢复）。 */
    fun retryLoad() {
        onRefreshQueue()
    }

    /** 关闭最近一次动作失败的错误提示，不触碰队列。 */
    fun dismissActionError() {
        val current = mutableState.value
        if (current !is SyncCenterUiState.Content || current.actionError == null) return
        mutableState.value = current.copy(actionError = null)
    }

    /** 取消一条尚未发出的改动（InFlight 行的取消在数据层不生效，这里同样不做本地修改）。 */
    fun cancel(id: Long) {
        runAction { actions.cancel(id) }
    }

    /** 重发一条失败的改动。三种去向（重新排队 / 被取代 / 行已不存在）都经上游重发射反映。 */
    fun retry(id: Long) {
        runAction { actions.retry(id) }
    }

    /** 丢弃一条失败的改动。 */
    fun discard(id: Long) {
        runAction { actions.discard(id) }
    }

    /**
     * 请求清空：只把确认框置为可见，并**锁定此刻的在途计数**（确认框正文要如实报出「N 项正在发送，
     * 不会被清除」）。真正的清空在 [confirmClear]。
     */
    fun clearAll() {
        mutableState.value = when (val current = mutableState.value) {
            // Loading / Error 态没有可提交的清空请求（清空按钮只存在于 Content 的标题行）。
            SyncCenterUiState.Loading,
            is SyncCenterUiState.Error,
            -> current
            is SyncCenterUiState.Content -> current.copy(
                clearConfirm = ClearConfirm.Visible(inFlightCount = current.inFlightCount),
            )
        }
    }

    /**
     * 确认清空：先关确认框（界面立即响应），再把清空动作转发给队列——列表与在途行的去留由上游
     * 重发射决定，本类不预删任何行。
     *
     * 确认框不可见时**不转发**：清空是不可撤销的批量动作，只能由一次真实确认触发，不得由其它路径
     * 悄悄调到队列上。
     */
    fun confirmClear() {
        val current = mutableState.value
        if (current !is SyncCenterUiState.Content || current.clearConfirm !is ClearConfirm.Visible) return
        mutableState.value = current.copy(clearConfirm = ClearConfirm.Hidden)
        runAction { actions.clearQueue() }
    }

    /** 取消清空：只关确认框，不触碰队列。 */
    fun dismissClear() {
        val current = mutableState.value
        if (current !is SyncCenterUiState.Content) return
        mutableState.value = current.copy(clearConfirm = ClearConfirm.Hidden)
    }

    private fun runAction(block: suspend () -> DomainResult<Unit>) {
        val current = mutableState.value
        if (current is SyncCenterUiState.Content && current.actionError != null) {
            mutableState.value = current.copy(actionError = null)
        }
        scope.launch {
            val result = try {
                block()
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                DomainResult.Failure(
                    DomainError.StorageFailure(
                        message = "Sync queue action failed.",
                        cause = cause::class.simpleName ?: "Throwable",
                        code = DomainErrorCode.SyncQueueActionFailed,
                    ),
                )
            }
            if (result is DomainResult.Failure) {
                val latest = mutableState.value
                if (latest is SyncCenterUiState.Content) {
                    mutableState.value = latest.copy(actionError = result.error)
                }
            }
        }
    }

    private suspend fun onObservation(observation: SyncQueueObservation) {
        when (observation) {
            SyncQueueObservation.Loading -> mutableState.value = SyncCenterUiState.Loading
            is SyncQueueObservation.Error -> mutableState.value = SyncCenterUiState.Error(observation.error)
            is SyncQueueObservation.Ready -> onSnapshot(observation.snapshot)
        }
    }

    private suspend fun onSnapshot(snapshot: SyncQueueSnapshot) {
        resolveServerNames(snapshot.rows)
        val previousContent = mutableState.value as? SyncCenterUiState.Content
        mutableState.value = SyncCenterUiState.Content(
            groups = groupsOf(snapshot),
            inFlightCount = snapshot.inFlightCount,
            isOnline = snapshot.isOnline,
            // 确认框的显隐与它锁定的计数**不随快照变化**：它是用户正在看的那个对话框，
            // 上游重发射只更新列表。
            clearConfirm = previousContent?.clearConfirm ?: ClearConfirm.Hidden,
            actionError = previousContent?.actionError,
        )
    }

    /**
     * 队列行里出现过的 serverId 集合变化时查一次服务器名；集合不变不重查（无轮询、无定时刷新）。
     *
     * 两种缺失都按「显示 id 原文」处置，不编造占位名：该 id 不在服务器列表里（服务器已删）、
     * 或这一次查询失败（保留上一份名字）。队列为空时不查——没有名字要显示。
     */
    private suspend fun resolveServerNames(rows: List<SyncQueueRow>) {
        val ids = rows.mapTo(mutableSetOf()) { it.serverId }
        if (ids.isEmpty() || ids == resolvedServerIds) return
        // 先记集合再查：查询失败也不对同一集合反复重查（每次发射都打一次失败的查询没有意义）。
        resolvedServerIds = ids
        val result = serverRepository.servers()
        if (result is DomainResult.Success) {
            serverNames = result.value.associate { it.id.value to it.name }
        }
    }

    /** 按服务器分组，组顺序 = 该服务器在队列中**首次出现**的行序（队列本身按 id 排序）。 */
    private fun groupsOf(snapshot: SyncQueueSnapshot): List<ServerGroup> {
        val rowsByServer = LinkedHashMap<String, MutableList<RowUi>>()
        snapshot.rows.forEach { row ->
            rowsByServer.getOrPut(row.serverId) { mutableListOf() } += row.toRowUi()
        }
        return rowsByServer.map { (serverId, rows) ->
            ServerGroup(
                serverId = serverId,
                serverName = serverNames[serverId] ?: serverId,
                blocked = serverId in snapshot.blockedServerIds,
                rows = rows,
            )
        }
    }
}

private fun SyncQueueRow.toRowUi(): RowUi = RowUi(
    id = id,
    kind = kind,
    state = state,
    summary = summaryOf(),
    lastErrorKind = SyncErrorKind.fromWireName(lastErrorKind),
    attemptCount = attemptCount,
    backoffUntilEpochMs = nextAttemptAtEpochMs,
)

/**
 * LEFT JOIN 未命中（`title == null`）即 [RowSummary.Missing]。
 *
 * **不得**回落到 `entityId`：那会把一个条目标识符显示成「标题」，用户看到的是一个伪造的条目名
 * （stage plan §4 `.3` / .1 的 LEFT JOIN 说明）。
 */
private fun SyncQueueRow.summaryOf(): RowSummary {
    val knownTitle = title ?: return RowSummary.Missing
    return RowSummary.Known(
        title = knownTitle,
        type = type,
        seriesTitle = seriesTitle,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
    )
}

package me.paxton.yanamix.feature.logviewer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage

/**
 * 自动刷新轮询间隔（毫秒）。日志查看器可见且自动刷新开启期间，每隔该时长静默拉取一次最新日志。
 *
 * 此为**功能性节奏参数**而非防御性限制：自动刷新按定义需要一个周期，2 秒是"近实时可见新日志"
 * 与"避免过度频繁读库"之间的平衡点。间隔仅决定刷新快慢，不会截断内容、不会让请求失败，
 * 集中为具名常量便于后续按需调整。
 */
private const val AUTO_REFRESH_INTERVAL_MS = 2_000L

class LogViewerStateHolder(
    private val logStorage: LogStorage,
    scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<LogViewerUiState>(LogViewerUiState.Loading)
    val state: StateFlow<LogViewerUiState> = _state.asStateFlow()

    // 自动刷新开关：默认开启，进入页面即周期性静默刷新；用户可通过顶栏按钮暂停/恢复。
    private val _autoRefreshEnabled = MutableStateFlow(true)
    val autoRefreshEnabled: StateFlow<Boolean> = _autoRefreshEnabled.asStateFlow()

    // 页面可见性：由壳层依 currentRoute 驱动（ADR-0041 可见性边界），而非绑定组合生命周期。
    // 页面被切走标签 / 被其它页覆盖时 Holder 仍存活（entryHolder 随出栈才释放），故必须显式用
    // "是否为当前路由"这一权威信号门控轮询，避免离开日志页后仍在后台读库刷新。
    private val _visible = MutableStateFlow(false)

    init {
        // 首次加载：Holder 创建时加载一次初始日志，后续通过自动刷新或手动操作更新。
        // 不在 UI 组合时加载（LogViewerRoute 的 LaunchedEffect），避免切换标签回到页面时
        // 因组合重入而触发额外加载——暂停后切走再回来应保持静止画面，不应有任何加载闪烁。
        scope.launch {
            load()
        }

        // 轮询宿主：唯一常驻协程跑在 Holder 自己的作用域（entryHolder 提供，随条目出栈取消），
        // 仅当"自动刷新开启 且 页面可见"时才进入循环。任一条件变化经 collectLatest 立即取消当前循环：
        // - 用户点暂停 → autoRefreshEnabled=false → 循环即刻停（暂停权威生效，不依赖组合时序）。
        // - 导航离开日志页 → visible=false → 循环即刻停（后台不再刷新）。
        // 恢复开启且回到页面时再次进入循环。将轮询移入 Holder（而非 UI 组合）后，暂停在任何导航
        // 状态下都可靠生效——修复"离开日志页后暂停未生效、后台仍刷新"的问题。
        scope.launch {
            combine(_autoRefreshEnabled, _visible) { enabled, visible -> enabled && visible }
                .collectLatest { active ->
                    if (!active) return@collectLatest
                    while (true) {
                        delay(AUTO_REFRESH_INTERVAL_MS)
                        refreshSilently()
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

    /** 壳层依 currentRoute 调用：日志页成为当前路由时置 true，切走 / 被覆盖时置 false。门控自动刷新轮询。 */
    fun setVisible(visible: Boolean) {
        _visible.value = visible
    }

    suspend fun load() {
        _state.value = LogViewerUiState.Loading
        try {
            val logs = logStorage.readRecentLogs(maxCount = 2000, minLevel = null)
            val totalCount = logStorage.getLogCount()
            _state.value = LogViewerUiState.Content(
                nodes = buildLogTree(logs),
                totalCount = totalCount,
                filterLevel = null,
            )
        } catch (e: Exception) {
            _state.value = LogViewerUiState.Error(e.message ?: "Unknown error")
        }
    }

    /**
     * 静默刷新：供自动刷新周期性调用。沿用当前筛选等级重新读取日志，**不**切到 Loading 态、
     * 也不改变筛选值，故不会闪现全屏加载指示、不会打断用户查看。仅当前处于 Content 态时生效
     * （Loading/Error 态由 load 负责，避免自动刷新覆盖首次加载或错误提示）。读取失败保持原内容
     * 不动——自动刷新是后台增量行为，单次失败不应把用户已看到的日志替换成错误页。
     */
    suspend fun refreshSilently() {
        val current = _state.value as? LogViewerUiState.Content ?: return
        try {
            val logs = logStorage.readRecentLogs(maxCount = 2000, minLevel = current.filterLevel)
            val totalCount = logStorage.getLogCount()
            // 再次确认仍为 Content（期间用户可能切了筛选/清空）：以最新 Content 为基准写回。
            val latest = _state.value as? LogViewerUiState.Content ?: return
            _state.value = latest.copy(nodes = buildLogTree(logs), totalCount = totalCount)
        } catch (_: Exception) {
            // 静默失败：保留当前内容不变，等待下一轮或用户手动操作。
        }
    }

    suspend fun filterByLevel(level: LogLevel?) {
        val currentState = _state.value as? LogViewerUiState.Content ?: return
        _state.value = currentState.copy(filterLevel = level)

        try {
            val logs = logStorage.readRecentLogs(maxCount = 2000, minLevel = level)
            _state.value = (_state.value as LogViewerUiState.Content).copy(nodes = buildLogTree(logs))
        } catch (e: Exception) {
            _state.value = LogViewerUiState.Error(e.message ?: "Unknown error")
        }
    }

    suspend fun clearLogs() {
        try {
            logStorage.clearAllLogs()
            load()
        } catch (e: Exception) {
            _state.value = LogViewerUiState.Error("Failed to clear logs: ${e.message}")
        }
    }
}

/**
 * 把扁平日志列表组装成「操作 → 请求」两级树（阶段 3）。
 *
 * 分组规则（依赖阶段 1/2 注入的 traceId / requestId）：
 * - 有 traceId 的日志按 traceId 聚为一个 [LogNode.Operation]（一次业务操作，如「获取继续观看」）。
 * - 操作内：有 requestId 的日志按 requestId 聚为一个 [RequestGroup]（一次逻辑 HTTP 请求；该请求内
 *   Ktor 自动跟随的 307/308 重定向共享同一 requestId，故重定向跳转与最终响应自然聚在一个子节点）。
 * - 操作内无 requestId 的日志（业务层日志，如「获取继续观看: ...」）作为操作自身日志。
 * - 无 traceId 的日志（如弹幕源，本轮未接入 trace）平铺为顶层 [LogNode.Standalone]，向后兼容。
 *
 * 排序：输入为最新在前；顶层节点按各自最新条目时间倒序（最新操作在上），操作内子节点按时间升序
 * （请求内 REQUEST→重定向→RESPONSE 的先后关系得以保留）。
 */
internal fun buildLogTree(logs: List<LogEntry>): List<LogNode> {
    // LinkedHashMap 保留插入顺序（= 遇见顺序 = 最新在前），每个 traceId 锚定在其最新一条的位置。
    val traceGroups = LinkedHashMap<String, MutableList<LogEntry>>()
    val standalones = mutableListOf<LogEntry>()

    for (entry in logs) {
        val traceId = entry.traceId
        if (traceId == null) {
            standalones += entry
        } else {
            traceGroups.getOrPut(traceId) { mutableListOf() }.add(entry)
        }
    }

    val nodes = mutableListOf<LogNode>()
    standalones.forEach { nodes += LogNode.Standalone(it) }
    traceGroups.forEach { (traceId, entries) -> nodes += buildOperationNode(traceId, entries) }

    // 顶层按最新条目时间倒序：最新的操作/日志浮到列表顶部（与筛选前的既有体验一致）。
    return nodes.sortedByDescending { it.sortTimestamp }
}

private fun buildOperationNode(traceId: String, entries: List<LogEntry>): LogNode.Operation {
    // 操作自身业务日志（无 requestId）与请求组（按 requestId）分离。
    val requestGroups = LinkedHashMap<String, MutableList<LogEntry>>()
    val ownLogs = mutableListOf<LogEntry>()

    for (entry in entries) {
        val requestId = entry.requestId
        if (requestId == null) {
            ownLogs += entry
        } else {
            requestGroups.getOrPut(requestId) { mutableListOf() }.add(entry)
        }
    }

    // 操作标题：必须优先取「操作自身业务日志」（ownLogs，requestId == null），而非传输层 HTTP 请求日志
    // （requestId != null，其 operation 恒为 "HTTP请求"）。原先按 entries 顺序取首个带 operation 的条目，
    // 当业务日志发生在 HTTP 请求「之前」（如「获取继续观看」先记业务日志再发请求），最新在前排序会把
    // HTTP 请求日志排到最前，导致标题误取成 "HTTP请求"。改为在 ownLogs 内选取，从根上规避该问题；
    // ownLogs 为空（理论上罕见）才回退到全部 entries。
    val titleCandidates = ownLogs.ifEmpty { entries }
    val labelSource = titleCandidates.firstOrNull { it.context?.operation != null }
        ?: titleCandidates.firstOrNull { it.context?.component != null }
        ?: titleCandidates.first()
    val component = labelSource.context?.component
    val operation = labelSource.context?.operation
    val title = operation ?: component ?: labelSource.tag

    val children = buildList {
        ownLogs.forEach { add(OperationChild.Log(it)) }
        requestGroups.forEach { (requestId, reqEntries) ->
            add(OperationChild.Request(buildRequestGroup(requestId, reqEntries)))
        }
    }.sortedBy { it.sortTimestamp } // 操作内按时间升序交织：业务日志与其触发的请求按发生先后排列。

    // 服务器名：由数据源层写入业务日志的 extras[EXTRA_SERVER_NAME]（见 EmbyDatasource.embyLogContext）。
    // 取首个非空即可——同一操作内所有业务日志的服务器名一致；连接/认证类操作无 session 故无此项。
    val serverName = entries.firstNotNullOfOrNull {
        it.context?.extras?.get(LogContext.EXTRA_SERVER_NAME)
    }
    // 最终状态码：取操作内「时间最晚」且带 EXTRA_HTTP_STATUS 的条目状态码，代表本次操作最终打到服务器的结果。
    // 无网络请求（无任何带状态码的条目）时为 null，折叠态不显示 HTTP 标签。
    val finalHttpStatus = entries
        .filter { it.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS) != null }
        .maxByOrNull { it.timestamp }
        ?.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS)

    // 缓存结果：由缓存层（CachingMediaRepository）写入业务日志的 extras[EXTRA_CACHE_RESULT]。
    // 取首个非空即可——一次操作只记一条缓存结果日志（命中/回源）。不走缓存的操作无此项，折叠态不显示缓存标签。
    // 特殊处理陈旧缓存：若操作内既有 CACHE_RESULT_HIT_STALE（陈旧命中），又有 refresh.status=success（后台刷新成功），
    // 则合成 CACHE_RESULT_REFRESHED，使"陈旧缓存·刷新中"标签在刷新成功后切换为"缓存已刷新"。
    val cacheResult = entries.firstNotNullOfOrNull {
        it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT)
    }.let { initialCacheResult ->
        if (initialCacheResult == LogContext.CACHE_RESULT_HIT_STALE) {
            // 检查操作内是否有刷新成功日志（extras["refresh.status"] == "success"）
            val refreshSucceeded = entries.any {
                it.context?.extras?.get("refresh.status") == "success"
            }
            if (refreshSucceeded) LogContext.CACHE_RESULT_REFRESHED else initialCacheResult
        } else {
            initialCacheResult
        }
    }

    return LogNode.Operation(
        traceId = traceId,
        title = title,
        component = component,
        operation = operation,
        children = children,
        entryCount = entries.size,
        maxLevel = entries.maxOf { it.level },
        sortTimestamp = entries.minOf { it.timestamp },
        serverName = serverName,
        finalHttpStatus = finalHttpStatus,
        cacheResult = cacheResult,
    )
}

private fun buildRequestGroup(requestId: String, entries: List<LogEntry>): RequestGroup {
    // 请求内按时间升序：首跳 → (307 → 下一跳)* → 最终响应，保留重定向跳转顺序。
    // 每条 message 现为 HttpSend 拦截器输出的单行结构化格式 "METHOD url → status"（阶段：请求-结果合并）。
    val ordered = entries.sortedBy { it.timestamp }
    // 折叠态摘要取「首跳的方法+URL（请求身份）+ 末跳的状态码（最终结果）」：折叠时一眼看到请求去向与最终结果，
    // 展开后逐跳（含中间 307）仍可见。首跳 message 通常形如 "GET https://origin/... → 307"，取 "→" 前作请求身份。
    val firstMessage = ordered.firstOrNull()?.message?.trim().orEmpty()
    val requestIdentity = firstMessage.substringBeforeLast(" → ", firstMessage)
    val finalStatus = ordered.lastOrNull()?.message?.trim()?.substringAfterLast(" → ", "")?.takeIf { it.isNotBlank() }
    val summary = if (finalStatus != null) "$requestIdentity → $finalStatus" else firstMessage
    return RequestGroup(
        requestId = requestId,
        entries = ordered,
        maxLevel = ordered.maxOf { it.level },
        summary = summary,
    )
}

/** 顶层节点：一次业务操作，或一条无 trace 的独立日志。 */
sealed interface LogNode {
    val sortTimestamp: Long

    /** 一次业务操作（同一 traceId），可展开查看自身日志与其触发的 HTTP 请求。 */
    data class Operation(
        val traceId: String,
        val title: String,
        val component: String?,
        val operation: String?,
        val children: List<OperationChild>,
        val entryCount: Int,
        val maxLevel: LogLevel,
        override val sortTimestamp: Long,
        /** 服务器名（本地服务器记录名，含用户自定义），拿不到时为 null（如连接/认证类操作）。折叠态展示。 */
        val serverName: String? = null,
        /** 本次操作最终 HTTP 状态码；无网络请求时为 null。折叠态展示 HTTP 标签用。 */
        val finalHttpStatus: String? = null,
        val cacheResult: String? = null,
    ) : LogNode

    /** 无 traceId 的独立日志（如弹幕源，本轮未接入 trace），平铺展示。 */
    data class Standalone(val entry: LogEntry) : LogNode {
        override val sortTimestamp: Long get() = entry.timestamp
    }
}

/** 操作节点的子项：业务日志行，或一次 HTTP 请求（含重定向链）。 */
sealed interface OperationChild {
    val sortTimestamp: Long

    data class Log(val entry: LogEntry) : OperationChild {
        override val sortTimestamp: Long get() = entry.timestamp
    }

    data class Request(val group: RequestGroup) : OperationChild {
        override val sortTimestamp: Long get() = group.entries.firstOrNull()?.timestamp ?: 0L
    }
}

/** 一次逻辑 HTTP 请求（同一 requestId），其 entries 含重定向跳转与最终响应，按时间升序。 */
data class RequestGroup(
    val requestId: String,
    val entries: List<LogEntry>,
    val maxLevel: LogLevel,
    val summary: String,
)

sealed interface LogViewerUiState {
    data object Loading : LogViewerUiState
    data class Content(
        val nodes: List<LogNode>,
        val totalCount: Long,
        val filterLevel: LogLevel?,
    ) : LogViewerUiState
    data class Error(val message: String) : LogViewerUiState
}

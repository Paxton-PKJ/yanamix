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
import me.paxton.yanamix.platform.api.logging.LogDomain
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
 * 一条日志所处的**架构层**：日志标签体系的第二维（ADR-0048），与 [LogDomain]（业务域）正交。
 *
 * 全部由既有信号派生、不需调用方声明——见 [deriveLayer]。展开日志行以此渲染单个 chip，取代原先
 * 同时挂 component + operation 两个 chip 的做法（前者已由父节点的域标签表达，后者就是父节点标题）。
 */
enum class LogLayer {
    /** 业务层：表达业务意图的日志（如「获取继续观看」「加载图片: Images/Primary」）。 */
    Business,

    /** 缓存层：回答「数据从哪来」的日志（缓存命中/回源、图片 dataSource）。 */
    Cache,

    /** 传输层：一次 HTTP 跳转的收发日志。 */
    Transport,
}

/**
 * 从既有信号派生日志所处层次（ADR-0048），调用方无需声明。
 *
 * 判定顺序有意把缓存信号排在 requestId 之前：图片结果日志（`kind → MEMORY_CACHE`）由
 * Coil 拦截器写在 `withNewRequest {}` **内部**，故同时带 requestId 与
 * [LogContext.EXTRA_IMAGE_SOURCE]。它实际回答的是「数据从哪来」而非「网络收发了什么」——
 * 缓存命中时根本没走网络，判成传输层会与内容自相矛盾。故缓存信号优先。
 *
 * `domain` 非空同样优先于 requestId：**传输层从不写 domain**（ADR-0048 决策 2——同一 HTTP 客户端服务
 * 多个域，填任何单一值都会矛盾），故「带 domain」是「这是业务日志」的确定信号。此判据使业务日志可以
 * 安全地写在 `withNewRequest` 内——弹幕客户端正是如此（把取数结果与其 HTTP 收发聚成一个自解释的请求
 * 子节点，见决策 19e），若仅按 requestId 判定，它们会被误标为「传输」。
 */
internal fun LogEntry.deriveLayer(): LogLayer {
    val extras = context?.extras
    return when {
        extras != null &&
            (extras.containsKey(LogContext.EXTRA_CACHE_RESULT) ||
                extras.containsKey(LogContext.EXTRA_IMAGE_SOURCE)) -> LogLayer.Cache
        // 带 HTTP 状态码即传输层自身的收发日志，须先于 domain 判定——图片传输日志无 domain，
        // 但其他传输日志将来若带上 domain 也不应被误判为业务。
        extras?.containsKey(LogContext.EXTRA_HTTP_STATUS) == true -> LogLayer.Transport
        context?.domain != null -> LogLayer.Business
        requestId != null -> LogLayer.Transport
        else -> LogLayer.Business
    }
}

/**
 * 图片操作节点的数据来源汇总：把节点内全部 [LogContext.EXTRA_IMAGE_SOURCE] 按「缓存系 vs 网络」
 * 两档计数，供折叠态渲染成「缓存 N · 网络 M」标签。
 *
 * 为什么需要：图片节点标题恒为「加载图片」，且同页同类型的请求会持续并入同一节点（稳定 traceId），
 * 折叠态若不给汇总，「这页图是否真在重下」必须逐条展开才能判断——而这正是图片日志接入的初衷。
 */
data class ImageSourceSummary(
    /** 来自内存/磁盘缓存的张数（Coil DataSource 的 MEMORY_CACHE / MEMORY / DISK）。 */
    val cachedCount: Int,
    /** 真正走网络下载的张数（Coil DataSource 的 NETWORK）。 */
    val networkCount: Int,
)

/**
 * 把扁平日志列表组装成「操作 → 请求」两级树（阶段 3）。
 *
 * 分组规则（依赖阶段 1/2 注入的 traceId / requestId）：
 * - 有 traceId 的日志按 traceId 聚为一个 [LogNode.Operation]（一次业务操作，如「获取继续观看」）。
 * - 操作内：有 requestId 的日志按 requestId 聚为一个 [RequestGroup]（一次逻辑 HTTP 请求；该请求内
 *   Ktor 自动跟随的 307/308 重定向共享同一 requestId，故重定向跳转与最终响应自然聚在一个子节点）。
 * - 操作内无 requestId 的日志（业务层日志，如「获取继续观看: ...」）作为操作自身日志。
 * - 无 traceId 的日志平铺为顶层 [LogNode.Standalone]，向后兼容。
 *
 * 排序：输入为最新在前；顶层节点按各自最新条目时间倒序（最新操作在上），操作内子节点按时间升序
 * （请求内 REQUEST→重定向→RESPONSE 的先后关系得以保留）。
 *
 * 标签派生（ADR-0048）：域冒泡、层派生、图片来源汇总三条规则均在此完成并存入节点模型，
 * 使其可被 BuildLogTreeTest 单测覆盖；展示层只做「枚举 → 文案/颜色」映射。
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

    // 操作标题：直接取组内首个非空 operation。原先必须「先在 ownLogs 里找、再回退 entries」来绕开
    // 传输层日志——那时 HTTP 日志的 operation 恒为 "HTTP请求"，而最新在前排序会把它排到业务日志之前，
    // 导致标题误取成 "HTTP请求"。ADR-0048 把 operation 收敛为「只表业务目的」、传输层不再写它之后，
    // 该冲突从根上消失，无需再分两批候选。全组都无 operation（理论上罕见）时回退到 tag。
    val operation = entries.firstNotNullOfOrNull { it.context?.operation }
    val title = operation ?: entries.first().tag

    // 业务域：取组内首个非空（传输层不写 domain，由此自然冒泡到操作节点），与 serverName 同路径。
    val domain = entries.firstNotNullOfOrNull { it.context?.domain }

    // 页面归属：由日志框架经协程上下文自动注入（见 LogEntry.pageScope），取组内首个非空。
    // 同一操作的全部日志共享发起页面，故取首个即可；无页面上下文（启动期/纯后台任务）时为 null。
    val pageScope = entries.firstNotNullOfOrNull { it.pageScope }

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
            val refreshSucceeded = entries.any {
                it.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) ==
                    LogContext.REFRESH_STATUS_SUCCESS
            }
            if (refreshSucceeded) LogContext.CACHE_RESULT_REFRESHED else initialCacheResult
        } else {
            initialCacheResult
        }
    }

    // 图片页面 / 类型：由 Coil 拦截器写入 extras，取首个非空——同一节点的 traceId 正是由这两者派生，
    // 故组内取值必然一致。非图片操作无此项，折叠态不显示对应标签。
    val imagePage = entries.firstNotNullOfOrNull {
        it.context?.extras?.get(LogContext.EXTRA_IMAGE_PAGE)
    }
    val imageKind = entries.firstNotNullOfOrNull {
        it.context?.extras?.get(LogContext.EXTRA_IMAGE_KIND)
    }

    // 图片来源汇总：统计节点内全部结果日志的 dataSource，按「网络 vs 缓存系」两档计数。
    // 一个节点可能累积上百张图（同页同类型持续并入），故这是折叠态判断「是否真在重下」的唯一依据。
    val imageSources = entries.mapNotNull { it.context?.extras?.get(LogContext.EXTRA_IMAGE_SOURCE) }
    val imageSourceSummary = imageSources
        .takeIf { it.isNotEmpty() }
        ?.let { sources ->
            val networkCount = sources.count { it == LogContext.IMAGE_SOURCE_NETWORK }
            ImageSourceSummary(
                cachedCount = sources.size - networkCount,
                networkCount = networkCount,
            )
        }

    return LogNode.Operation(
        traceId = traceId,
        title = title,
        domain = domain,
        pageScope = pageScope,
        operation = operation,
        children = children,
        entryCount = entries.size,
        maxLevel = entries.maxOf { it.level },
        sortTimestamp = entries.minOf { it.timestamp },
        serverName = serverName,
        finalHttpStatus = finalHttpStatus,
        cacheResult = cacheResult,
        imagePage = imagePage,
        imageKind = imageKind,
        imageSourceSummary = imageSourceSummary,
    )
}

private fun buildRequestGroup(requestId: String, entries: List<LogEntry>): RequestGroup {
    // 请求内按时间升序：首跳 → (307 → 下一跳)* → 最终响应，保留重定向跳转顺序。
    // 每条 message 现为 HttpSend 拦截器输出的单行结构化格式 "METHOD url → status"（阶段：请求-结果合并）。
    val ordered = entries.sortedBy { it.timestamp }
    // 传输层条目数 = 真实网络跳数。图片请求子节点内除 HTTP 日志外还有一条 ImageLoader 结果日志（缓存层），
    // 故不能用 entries.size 当跳数——缓存命中时它为 1（仅结果日志、零次网络），走网络时为 2。
    val transportLogs = ordered.filter { it.deriveLayer() == LogLayer.Transport }
    val transportCount = transportLogs.size
    // 折叠态摘要只取**传输层**条目：请求组内现在可能同时含业务日志（弹幕客户端把取数结果写在
    // withNewRequest 内，使「HTTP 收发 + 结果」聚成一个自解释子节点，见 ADR-0048 决策 19e）。若按
    // 全部条目取首末，摘要会变成业务日志的文本（如「获取弹幕成功: /api/...」），丢掉请求去向与状态码。
    // 无传输条目时（图片缓存命中，零次网络）回退到首条业务/缓存日志，其 message 本身已自解释
    // （形如 `Images/Primary → MEMORY_CACHE`）。
    val summarySource = transportLogs.ifEmpty { ordered }
    val firstMessage = summarySource.firstOrNull()?.message?.trim().orEmpty()
    val requestIdentity = firstMessage.substringBeforeLast(" → ", firstMessage)
    val finalStatus = summarySource.lastOrNull()?.message?.trim()?.substringAfterLast(" → ", "")?.takeIf { it.isNotBlank() }
    val summary = if (finalStatus != null) "$requestIdentity → $finalStatus" else firstMessage
    // 请求用途（稳定 key）：由发起方写在业务日志的 extras 上，传输层日志读不到它（在另一处发出），
    // 故取组内首个非空——业务与 HTTP 配对进同组（决策 20d）之后这一步才可行。展示层据此把摘要渲染成
    // 「搜索番剧 · host → 401」，取代难以辨认的裸 URL（决策 21）。未写入时为 null，摘要保持原样。
    val requestKind = ordered.firstNotNullOfOrNull {
        it.context?.extras?.get(LogContext.EXTRA_REQUEST_KIND)
    }
    return RequestGroup(
        requestId = requestId,
        entries = ordered,
        maxLevel = ordered.maxOf { it.level },
        summary = summary,
        transportCount = transportCount,
        requestKind = requestKind,
        host = summarySource.firstOrNull()?.message?.let(::extractHost),
        finalStatus = finalStatus,
    )
}

/**
 * 从 `METHOD https://host/path?query → status` 形态的 message 中取出主机名。
 *
 * 用于折叠态摘要的「用途 · 主机」渲染：主机是区分「哪个弹幕源」的现成信息（一次自动匹配会并发访问
 * 多个源），而完整 URL 太长、路径里的数字 ID 不可读。取不出时返回 null，展示层退回完整 message。
 */
private fun extractHost(message: String): String? {
    val schemeIndex = message.indexOf("://")
    if (schemeIndex < 0) return null
    val afterScheme = message.substring(schemeIndex + 3)
    return afterScheme.takeWhile { it != '/' && it != ' ' && it != '?' }.takeIf { it.isNotBlank() }
}

/** 顶层节点：一次业务操作，或一条无 trace 的独立日志。 */
sealed interface LogNode {
    val sortTimestamp: Long

    /** 一次业务操作（同一 traceId），可展开查看自身日志与其触发的 HTTP 请求。 */
    data class Operation(
        val traceId: String,
        val title: String,
        /** 业务域（组内首个非空冒泡而来）。全组都无（如仅传输层日志）时为 null，折叠态不显示域标签。 */
        val domain: LogDomain?,
        /**
         * 发起本次操作的页面标识（路由类简单名）。由日志框架自动注入，取组内首个非空。
         * 折叠态首位 chip 显示其本地化页面名。无页面上下文时为 null。
         */
        val pageScope: String?,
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
        /** 发起图片请求的页面标识；非图片操作为 null。 */
        val imagePage: String? = null,
        /** 图片类型（如 `Images/Primary`）；非图片操作为 null。 */
        val imageKind: String? = null,
        /** 图片来源汇总（缓存 N · 网络 M）；无图片结果日志时为 null。 */
        val imageSourceSummary: ImageSourceSummary? = null,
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
    /** 传输层条目数 = 真实网络跳数（>1 即发生了重定向）。不等于 [entries] 大小，见 buildRequestGroup。 */
    val transportCount: Int = 0,
    /**
     * 请求用途的稳定 key（如 [LogContext.REQUEST_KIND_DANMAKU_SEARCH]），由发起方写入 extras。
     * 展示层映射为本地化文案后与 [host] 组成折叠态摘要；为 null 时退回 [summary]（完整 URL）。
     */
    val requestKind: String? = null,
    /** 请求目标主机（从传输日志的 URL 解析），用于在摘要里区分「哪个源/服务器」。 */
    val host: String? = null,
    /** 本请求的最终状态码文本；无传输日志（如图片缓存命中）或解析不出时为 null。 */
    val finalStatus: String? = null,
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

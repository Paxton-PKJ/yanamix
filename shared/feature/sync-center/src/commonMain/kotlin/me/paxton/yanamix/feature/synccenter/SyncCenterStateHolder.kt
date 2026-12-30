package me.paxton.yanamix.feature.synccenter

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.sync.SyncQueueRow
import me.paxton.yanamix.data.sync.SyncQueueSnapshot
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.SyncErrorKind
import me.paxton.yanamix.domain.repository.ServerRepository

/**
 * 同步中心 sheet 内容的持有者：把队列快照投影成 [SyncCenterUiState]，并把用户动作原样转发给
 * [SyncQueueActions]。
 *
 * **订阅只建一次。** [queue] 在 `init` 里收集一次，不随 sheet 开合重订——sheet 的开合是 app-shell 的
 * `syncSheetOpen` 布尔（.4），与本 holder 的生命周期无关。本模块存在「订阅建立次数失控」的结构性风险
 * （sheet 反复开合 + 状态回写），故这条由测试逐次钉住。
 *
 * **动作一律只转发，不做任何本地列表修改。** 列表变化**只能**来自上游重发射：删掉一行 Pending 后，
 * 本地值的回退由既有 SQL 派生完成（ADR-0072 决策 A），因此界面侧**不得**在动作路径上自行增删行，
 * 否则会出现第二套失效传播路径。唯一例外是 [ClearConfirm] 的显隐——它不是列表内容，而是与列表正交的
 * 对话框状态，且必须由用户动作驱动（清空按钮 / 确认 / 取消）。
 *
 * **动作结果（取消是否生效、重试的去向）不进本类状态**，全部经上游重发射反映，故 [SyncQueueActions]
 * 不返回结果。
 *
 * @param queue 队列快照流。**唯一允许的生产来源是 `SyncQueueObserver.state`**（`shared/data`，
 *   `replay = 1` 的 `SharedFlow`）；.4 接线时直接传它。本类只依赖 [Flow] 形态，使测试可以用
 *   `MutableSharedFlow` 逐条驱动判据，无需构造缓存与同步器。
 * @param serverRepository 只用于把 `serverId` 换成显示名（见 [resolveServerNames]）。
 */
class SyncCenterStateHolder(
    queue: Flow<SyncQueueSnapshot>,
    private val actions: SyncQueueActions,
    private val serverRepository: ServerRepository,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow<SyncCenterUiState>(SyncCenterUiState.Loading)

    val state: StateFlow<SyncCenterUiState> = mutableState.asStateFlow()

    /** 已解析过名字的 serverId 集合；集合不变时不重查（无轮询）。 */
    private var resolvedServerIds: Set<String>? = null

    /** `serverId -> 显示名`。查不到的 id 不在此表内，由 [ServerGroup.serverName] 回落为 id 原文。 */
    private var serverNames: Map<String, String> = emptyMap()

    init {
        scope.launch {
            queue.collect { snapshot -> onSnapshot(snapshot) }
        }
    }

    /** 取消一条尚未发出的改动（InFlight 行的取消在数据层不生效，这里同样不做本地修改）。 */
    fun cancel(id: Long) {
        scope.launch { actions.cancel(id) }
    }

    /** 重发一条失败的改动。三种去向（重新排队 / 被取代 / 行已不存在）都经上游重发射反映。 */
    fun retry(id: Long) {
        scope.launch { actions.retry(id) }
    }

    /** 丢弃一条失败的改动。 */
    fun discard(id: Long) {
        scope.launch { actions.discard(id) }
    }

    /**
     * 请求清空：只把确认框置为可见，并**锁定此刻的在途计数**（确认框正文要如实报出「N 项正在发送，
     * 不会被清除」）。真正的清空在 [confirmClear]。
     */
    fun clearAll() {
        mutableState.value = when (val current = mutableState.value) {
            // Loading 态没有可提交的清空请求（清空按钮只存在于 Content 的标题行）。
            SyncCenterUiState.Loading -> current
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
        scope.launch { actions.clearQueue() }
    }

    /** 取消清空：只关确认框，不触碰队列。 */
    fun dismissClear() {
        val current = mutableState.value
        if (current !is SyncCenterUiState.Content) return
        mutableState.value = current.copy(clearConfirm = ClearConfirm.Hidden)
    }

    private suspend fun onSnapshot(snapshot: SyncQueueSnapshot) {
        resolveServerNames(snapshot.rows)
        mutableState.value = SyncCenterUiState.Content(
            groups = groupsOf(snapshot),
            inFlightCount = snapshot.inFlightCount,
            isOnline = snapshot.isOnline,
            // 确认框的显隐与它锁定的计数**不随快照变化**：它是用户正在看的那个对话框，
            // 上游重发射只更新列表。
            clearConfirm = (mutableState.value as? SyncCenterUiState.Content)?.clearConfirm
                ?: ClearConfirm.Hidden,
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

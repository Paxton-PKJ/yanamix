package me.paxton.yanamix.data.sync

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import me.paxton.yanamix.data.cache.SelectQueueRows
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.ownedChildScope
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.network.NetworkState

/**
 * ADR-0072 决策 C：同步中心的**唯一状态源**。
 *
 * 三个输入全部是既有事实源，本类不新增任何状态：
 *
 * 1. `PendingOperation` 表的 SQL 订阅。**必须走 SQL 订阅，不得用 [PendingOperationStore.stateChanges]**：
 *    后者由 store 的公开方法手工 `tryEmit`，而决定 UI 的两次跃迁恰好都不在其中——`markInFlight`
 *    与 `markSucceeded` 自身就不发射，且 `drainBucket` 的排空热路径直接调 SQLDelight 语句、连 store
 *    方法都不过。SQL 订阅经驱动的查询通知器，对任何写入都发射，覆盖排空路径。
 * 2. 同步器的 [PendingOperationSynchronizer.blockedServers]。
 * 3. 网络门控（[NetworkState.isOnline]）。
 *
 * 行列表与三个计数出自**同一次发射**（同一次 SQL 读 + 同一次 combine 折叠），消费方不得另开第二个订阅。
 *
 * 构造收两个 `StateFlow` 而不是收同步器 / 监视器对象：本类只需要这两个可观察量，
 * 且这样测试可以直接用 `MutableStateFlow` 驱动判据表，无需构造同步器。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncQueueObserver(
    cache: YanamixCache,
    blockedServers: StateFlow<Set<String>>,
    networkState: StateFlow<NetworkState>,
    scope: CoroutineScope,
    /**
     * 查询执行上下文。生产值 `Dispatchers.IO`（同 `CachingMediaRepository.storageContext`，ADR-0051）；
     * 测试传 `EmptyCoroutineContext` 以停留在调用方调度器上。
     */
    context: CoroutineContext,
    private val logger: AppLogger? = null,
) {
    private val scope = scope.ownedChildScope()
    private val refreshTriggers = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    fun close() = scope.cancel()

    /** 手动触发一次重新订阅与读取（用于存储读失败后的恢复）。 */
    fun refresh() {
        refreshTriggers.tryEmit(Unit)
    }

    /**
     * 类型化观察状态流（ADR-0072 决策 C）：显式区分「尚未读到（Loading）」「已读到（Ready，可为空）」
     * 与「本地存储读失败（Error）」。瞬态 SQLite 读错误自动有限重试，耗尽后落入 [SyncQueueObservation.Error]
     * 而不终止共享流；调用 [refresh] 可重新尝试读取。
     */
    val observation: StateFlow<SyncQueueObservation> = run {
        var generation = 0L
        refreshTriggers
            .onStart { emit(Unit) }
            .flatMapLatest {
                val isManualRefresh = generation++ > 0L
                combine(
                    cache.pendingOperationQueries.selectQueueRows().asFlow().mapToList(context),
                    blockedServers,
                    networkState,
                ) { rows, blocked, network ->
                    SyncQueueObservation.Ready(
                        snapshotOf(rows = rows, blockedServerIds = blocked, isOnline = network.isOnline),
                    ) as SyncQueueObservation
                }
                    .retryWhen { cause, attempt ->
                        if (cause is CancellationException) throw cause
                        if (attempt < RETRY_DELAYS_MS.size) {
                            logReadFailure(cause = cause, attempt = attempt + 1L, terminal = false)
                            delay(RETRY_DELAYS_MS[attempt.toInt()])
                            true
                        } else {
                            false
                        }
                    }
                    .catch { cause ->
                        if (cause is CancellationException) throw cause
                        logReadFailure(cause = cause, attempt = RETRY_DELAYS_MS.size + 1L, terminal = true)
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
                    .onStart {
                        if (isManualRefresh) {
                            emit(SyncQueueObservation.Loading)
                        }
                    }
            }
            .stateIn(this.scope, SharingStarted.Eagerly, SyncQueueObservation.Loading)
    }

    /**
     * 队列快照流。`replay = 1` 使新订阅者立即拿到最近一次快照；**首次发射之前没有任何值**，
     * 从而让消费方能区分「还没读到」与「读到且队列为空」（ADR-0072 决策 C / stage plan .3 空态）。
     * 若改用带初值的 `stateIn`，初值只能伪造一个「空队列」快照，两个状态就再也分不开了。
     */
    val state: SharedFlow<SyncQueueSnapshot> = observation
        .mapNotNull { (it as? SyncQueueObservation.Ready)?.snapshot }
        .shareIn(this.scope, SharingStarted.Eagerly, replay = 1)

    private fun snapshotOf(
        rows: List<SelectQueueRows>,
        blockedServerIds: Set<String>,
        isOnline: Boolean,
    ): SyncQueueSnapshot {
        val mapped = rows.mapNotNull { it.toSyncQueueRowOrNull(logger) }
        val pendingCount = mapped.count { it.state == PendingOperationState.Pending }
        val inFlightCount = mapped.count { it.state == PendingOperationState.InFlight }
        val failedCount = mapped.count { it.state == PendingOperationState.Failed }
        val unsettledRows = mapped.filter { it.state != PendingOperationState.Failed }
        val activeBlockedServerIds = if (blockedServerIds.isEmpty()) {
            emptySet()
        } else {
            val unsettledServerIds = unsettledRows.mapTo(mutableSetOf()) { it.serverId }
            blockedServerIds.filterTo(mutableSetOf()) { it in unsettledServerIds }
        }
        val attention = attentionOf(
            blockedServerIds = activeBlockedServerIds,
            isOnline = isOnline,
            unsettledRows = unsettledRows,
            failedCount = failedCount,
        )
        return SyncQueueSnapshot(
            rows = mapped,
            pendingCount = pendingCount,
            inFlightCount = inFlightCount,
            failedCount = failedCount,
            blockedServerIds = activeBlockedServerIds,
            isOnline = isOnline,
            attention = attention.first,
            attentionCount = attention.second,
        )
    }

    private fun logReadFailure(cause: Throwable, attempt: Long, terminal: Boolean) {
        val errorType = cause::class.simpleName ?: "Throwable"
        val message = when (AppLanguageSettings.lockedDisplayLanguage) {
            AppDisplayLanguage.SimplifiedChinese ->
                if (terminal) {
                    "同步队列读取失败（已耗尽重试）：attempt=$attempt; errorType=$errorType"
                } else {
                    "同步队列读取发生瞬态异常，准备重试：attempt=$attempt; errorType=$errorType"
                }
            else ->
                if (terminal) {
                    "Sync queue observation failed after retries: attempt=$attempt; errorType=$errorType"
                } else {
                    "Transient sync queue observation failure, retrying: attempt=$attempt; errorType=$errorType"
                }
        }
        logger?.log(
            level = if (terminal) LogLevel.Error else LogLevel.Warning,
            tag = "SyncQueueObserver",
            message = message,
            cause = null,
            context = LogContext(),
        )
    }

    private companion object {
        // Bounded backoff for transient SQLite lock/busy read errors before surfacing a recoverable Error state.
        val RETRY_DELAYS_MS = longArrayOf(100L, 300L, 900L)
    }
}

private fun SelectQueueRows.toSyncQueueRowOrNull(logger: AppLogger?): SyncQueueRow? {
    val parsedKind = PendingOperationKind.entries.firstOrNull { it.name == op_kind }
    val parsedState = PendingOperationState.entries.firstOrNull { it.name == state }
    if (parsedKind == null || parsedState == null) {
        val message = when (AppLanguageSettings.lockedDisplayLanguage) {
            AppDisplayLanguage.SimplifiedChinese ->
                "跳过包含未知枚举值的同步队列行：rowId=$id; invalidKind=${parsedKind == null}; invalidState=${parsedState == null}"
            else ->
                "Skipping sync queue row with unknown enum value: rowId=$id; invalidKind=${parsedKind == null}; invalidState=${parsedState == null}"
        }
        logger?.log(
            level = LogLevel.Warning,
            tag = "SyncQueueObserver",
            message = message,
            cause = null,
            context = LogContext(),
        )
        return null
    }
    return SyncQueueRow(
        id = id,
        serverId = server_id,
        userId = user_id,
        entityId = entity_id,
        kind = parsedKind,
        state = parsedState,
        attemptCount = attempt_count,
        nextAttemptAtEpochMs = next_attempt_at_epoch_ms,
        lastErrorKind = last_error_kind,
        createdAtEpochMs = created_at_epoch_ms,
        title = title,
        type = type,
        seriesTitle = series_title,
        seasonNumber = season_number,
        episodeNumber = episode_number,
    )
}

/**
 * 三档取第一档命中：`Blocked > Failed > Backlog > None`。
 *
 * **本判据不读时钟**（v1.5 / .6-A 修订）。旧判据里唯一与时间有关的一项是「该行落在退避窗口内」
 * （`next_attempt_at > now`），它带来一个真机可见的缺陷：`markInFlight` 一落库，行不再是 `Pending`，
 * 判据当场不命中 ⇒ 角标熄灭；下一次失败 `markRetry` 又点亮 ⇒ **一次请求重试闪一次**。
 * 现在 Backlog 的含义是「**失败过一次且尚未成功**」，覆盖整个重试周期，只有 `markSucceeded`
 * 删行才熄灭。详见 ADR-0072 决策 D 的 v1.5 修订注。
 *
 * 注意 ADR-0072 决策 D 列出的 Backlog 三个条件里，`该行 server_id ∈ blockedServerIds`
 * 一条在最终计算中**被 Blocked 档完全吸收**——只要 `blockedServerIds` 非空就已经返回 Blocked，
 * 走到 Backlog 分支时它必然为空集，该析取项恒为假。此处按吸收后的等价形式实现，
 * 不保留恒假分支（判据本身仍是 ADR 写的那三条，只是第三条在有 Blocked 时不可能单独生效）。
 *
 * @param unsettledRows 尚未成功、也尚未终态失败的行（`Pending` + `InFlight`）。排除 `Failed`
 *   是因为那一档已经在上面被 `failedCount > 0` 吸收；把它们留在这里只会让 Backlog 的计数虚高。
 */
private fun attentionOf(
    blockedServerIds: Set<String>,
    isOnline: Boolean,
    unsettledRows: List<SyncQueueRow>,
    failedCount: Int,
): Pair<SyncAttention, Int> {
    if (blockedServerIds.isNotEmpty()) return SyncAttention.Blocked to blockedServerIds.size
    if (failedCount > 0) return SyncAttention.Failed to failedCount
    val backlogged = unsettledRows.count { row ->
        (row.state == PendingOperationState.Pending && !isOnline) || row.lastErrorKind != null
    }
    return if (backlogged > 0) SyncAttention.Backlog to backlogged else SyncAttention.None to 0
}

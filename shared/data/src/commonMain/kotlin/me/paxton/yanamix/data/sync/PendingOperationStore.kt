package me.paxton.yanamix.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Clock
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.LocalMembershipAdmission
import me.paxton.yanamix.data.cache.MediaMembershipStore
import me.paxton.yanamix.data.cache.PendingOperation
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.mapStorageErrors
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

data class PendingOperationInput(
    val serverId: String,
    val userId: String,
    val entityId: String,
    val kind: PendingOperationKind,
    val payload: String,
)

sealed class PendingOperationDisposition {
    data object Succeeded : PendingOperationDisposition()

    /** The processor already committed the confirmation and removed the row atomically. */
    data object Completed : PendingOperationDisposition()

    data class Retry(
        val nextAttemptAtEpochMs: Long,
        val errorKind: String,
        val errorDetail: String?,
        val responseReceivedAtEpochMs: Long? = null,
        /** Continue the same bucket immediately after the Pending transition is committed. */
        val continueImmediately: Boolean = false,
    ) : PendingOperationDisposition()

    /** Authentication is recoverable, so the row returns to Pending while its user scope is blocked. */
    data class Blocked(
        val errorKind: String,
        val errorDetail: String?,
        val responseReceivedAtEpochMs: Long? = null,
        /** The synchronizer can commit the marker under its session lock before publishing the block. */
        internal val alreadyCommitted: Boolean = false,
    ) : PendingOperationDisposition()

    data class Failed(
        val errorKind: String,
        val errorDetail: String?,
        val responseReceivedAtEpochMs: Long? = null,
    ) : PendingOperationDisposition()
}

/** Durable queue storage. Successful operations are represented by deleting their row. */
class PendingOperationStore(
    private val cache: YanamixCache,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val logger: AppLogger? = null,
    /**
     * 本 store 全部落库工作所在的调度器。**必须离开调用方线程**：队列的写入口
     * （收藏 / 已看 / 进度）全部由页面 Holder 的协程发起，而那些作用域派生自
     * `App.kt` 的 `rememberCoroutineScope()`，即 Compose 主线程调度器。见 ADR-0051 v1.2。
     *
     * 默认值为 [EmptyCoroutineContext]：那与「本参数不存在」等价（`withContext` 走
     * 不切线程的快路径，只多一次 `ensureActive()`），从而保证既有测试零行为变化。
     * 生产值 `Dispatchers.IO` 由 `DataModule` 显式传入，并由 `DataModuleTest` 钉住。
     */
    private val storageContext: CoroutineContext = EmptyCoroutineContext,
    private val sqlCacheLifecycle: SqlCacheLifecycle? = null,
) : FailedOperationsStore {
    private val membershipStore = MediaMembershipStore(cache)
    private val writeMutex = Mutex()
    private val bucketRegistryMutex = Mutex()
    private val bucketMutexes = mutableMapOf<PendingOperationBucket, Mutex>()
    private val changeChannel = Channel<Unit>(Channel.UNLIMITED)
    private val stateChangeFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    // Tracks in-flight enqueueProgressForSessionInternal calls per playback session BEFORE
    // acquiring writeMutex so a terminated session is never reclaimed while an older progress
    // write from that session is still suspended waiting to execute.
    private val inFlightProgressCounts = MutableStateFlow<Map<TerminatedPlaybackSession, Int>>(emptyMap())
    // Guarded by writeMutex: tracks client playback sessions that have already persisted a terminal
    // ReportStop so late non-terminal SetProgress writes from the same session cannot re-enqueue.
    // Deterministic reclamation rules (no arbitrary numeric cap):
    // 1. Retained while stopRowActive == true (the ReportStop row still exists in SQLite).
    // 2. Retained while producerReleased == false (the playback session producer has not signalled
    //    that all its progress writes have exited via releaseTerminatedPlaybackSession).
    // 3. Retained while inFlightProgressCounts[session] > 0 (an in-flight progress write for this
    //    session is still pending at the store boundary).
    // 4. Immediately reclaimed as soon as !stopRowActive && producerReleased && inFlight == 0,
    //    or immediately removed for a server on deleteByServer(serverId).
    private val terminatedPlaybackSessions = mutableMapOf<TerminatedPlaybackSession, TerminatedSessionRecord>()
    private val serverDeletionEpochs = MutableStateFlow<Map<String, Long>>(emptyMap())

    /**
     * Monotonic per-server deletion generation incremented only when a server's queue is discarded
     * (i.e. server deletion / orphan cleanup). Normal logout and media cache clears do NOT advance it.
     */
    fun currentDeletionEpoch(serverId: String): Long = serverDeletionEpochs.value[serverId] ?: 0L

    internal fun isDeletionEpochCurrent(serverId: String, expectedDeletionEpoch: Long): Boolean =
        currentDeletionEpoch(serverId) == expectedDeletionEpoch

    internal fun deletionEpochsSnapshot(): Map<String, Long> = serverDeletionEpochs.value

    internal data class ClaimedPendingOperation(
        val record: PendingOperationRecord,
        val deletionEpoch: Long,
        val writeEpoch: SqlCacheLifecycle.WriteEpoch?,
    )

    /** Emits a wake-up for newly enqueued user intent; state transitions do not self-trigger drains. */
    val enqueueEvents: Flow<Unit> = changeChannel.receiveAsFlow()

    /** Emits durable queue state changes for UI projections; it does not wake the synchronizer. */
    override val stateChanges: SharedFlow<Unit> = stateChangeFlow.asSharedFlow()

    /**
     * 详情摘要派生钩子（支持 Self / Season / Episode）。`writeCachedItems` 等条目写入路径在
     * 仓储层（CachingMediaRepository），store 无法自达，故由仓储构造时注册；钩子在
     * [enqueue] 的事务内调用，与成员插入同事务。null（替身/未注册）时 Miss 直接
     * MissingSummary，与 P5p.1 行为一致。
     */
    internal var detailSummaryMaterializer: ((CacheScope, MediaId) -> Boolean)? = null

    suspend fun enqueue(
        input: PendingOperationInput,
        /**
         * 事务提交之后的必要后续动作（通知 / 唤醒），**只有事务提交时才调用，并且恰好一次**。
         *
         * 四点约定：
         * 1. 只在事务提交后调用，恰好一次；
         * 2. 在 [storageContext] 上执行；
         * 3. 必须不挂起、不阻塞（它在存储块内，块内不得出现挂起点）；
         * 4. 不得回调本 store——此时仍持有 `writeMutex`，不可重入。
         */
        onCommitted: (PendingOperationRecord) -> Unit = {},
    ): PendingOperationRecord = writeMutex.withLock {
        withContext(storageContext) {
            enqueueLocked(input = input, onCommitted = onCommitted)
        }
    }

    /**
     * Enqueues [input] only if [input.serverId]'s deletion epoch still matches [expectedDeletionEpoch]
     * inside `writeMutex`. Returns `null` without writing SQLite, emitting queue changes, or invoking
     * [onCommitted] when the server was deleted after the caller captured its session.
     */
    suspend fun enqueueIfCurrent(
        input: PendingOperationInput,
        expectedDeletionEpoch: Long,
        onCommitted: (PendingOperationRecord) -> Unit = {},
    ): PendingOperationRecord? = writeMutex.withLock {
        withContext(storageContext) {
            if (currentDeletionEpoch(input.serverId) != expectedDeletionEpoch) {
                return@withContext null
            }
            enqueueLocked(input = input, onCommitted = onCommitted)
        }
    }

    internal suspend fun enqueueProgressForSessionInternal(
        input: PendingOperationInput,
        clientPlaybackSessionId: String?,
        expectedDeletionEpoch: Long? = null,
        onCommitted: (PendingOperationRecord) -> Unit = {},
    ): SessionProgressEnqueueOutcome {
        val sessionKey = clientPlaybackSessionId?.let {
            TerminatedPlaybackSession(
                serverId = input.serverId,
                userId = input.userId,
                entityId = input.entityId,
                clientPlaybackSessionId = it,
            )
        }
        if (sessionKey != null) {
            incrementInFlightProgress(sessionKey)
        }
        var decrementedInLock = false
        try {
            return writeMutex.withLock {
                withContext(storageContext) {
                    try {
                        if (expectedDeletionEpoch != null && currentDeletionEpoch(input.serverId) != expectedDeletionEpoch) {
                            return@withContext SessionProgressEnqueueOutcome.ServerDeleted
                        }
                        if (sessionKey != null && sessionKey in terminatedPlaybackSessions) {
                            return@withContext SessionProgressEnqueueOutcome.Suppressed
                        }
                        SessionProgressEnqueueOutcome.Enqueued(
                            enqueueLocked(input = input, onCommitted = onCommitted),
                        )
                    } finally {
                        if (sessionKey != null) {
                            decrementedInLock = true
                            if (decrementInFlightProgress(sessionKey) == 0) {
                                reclaimTerminatedSessionIfSafeLocked(sessionKey)
                            }
                        }
                    }
                }
            }
        } finally {
            if (sessionKey != null && !decrementedInLock) {
                if (decrementInFlightProgress(sessionKey) == 0 && writeMutex.tryLock()) {
                    try {
                        reclaimTerminatedSessionIfSafeLocked(sessionKey)
                    } finally {
                        writeMutex.unlock()
                    }
                }
            }
        }
    }

    /**
     * Signals that the producer for [clientPlaybackSessionId] has stopped and has no remaining
     * in-flight progress calls. Reclaims the session's late-progress isolation entry immediately
     * if its stop row is already inactive and no store-level progress write is in flight.
     */
    suspend fun releaseTerminatedPlaybackSession(
        serverId: String,
        userId: String,
        entityId: String,
        clientPlaybackSessionId: String,
    ) = writeMutex.withLock {
        val sessionKey = TerminatedPlaybackSession(
            serverId = serverId,
            userId = userId,
            entityId = entityId,
            clientPlaybackSessionId = clientPlaybackSessionId,
        )
        val record = terminatedPlaybackSessions[sessionKey] ?: return@withLock
        record.producerReleased = true
        reclaimTerminatedSessionIfSafeLocked(sessionKey)
    }

    internal suspend fun enqueueStopForSessionInternal(
        input: PendingOperationInput,
        clientPlaybackSessionId: String?,
        expectedDeletionEpoch: Long? = null,
        onCommitted: (PendingOperationRecord) -> Unit = {},
    ): PendingOperationRecord? = writeMutex.withLock {
        withContext(storageContext) {
            if (expectedDeletionEpoch != null && currentDeletionEpoch(input.serverId) != expectedDeletionEpoch) {
                return@withContext null
            }
            enqueueLocked(
                input = input,
                onCommitted = onCommitted,
                beforeEnqueueInTransaction = { queries ->
                    if (clientPlaybackSessionId != null) {
                        val progressCoalesceKey = coalesceKeyFor(
                            serverId = input.serverId,
                            userId = input.userId,
                            entityId = input.entityId,
                            kind = PendingOperationKind.SetProgress,
                        )
                        // Only Pending SetProgress rows can match selectPendingByCoalesceKey; InFlight
                        // rows are never deleted, and historical rows without matching session id are
                        // preserved intact.
                        val pendingProgress = queries.selectPendingByCoalesceKey(progressCoalesceKey)
                            .executeAsOneOrNull()
                        if (pendingProgress != null) {
                            val decoded = try {
                                decodePendingProgressPayload(pendingProgress.payload)
                            } catch (_: SerializationException) {
                                null
                            }
                            if (decoded?.clientPlaybackSessionId == clientPlaybackSessionId) {
                                queries.deleteCoalescedPending(pendingProgress.id)
                            }
                        }
                    }
                },
                afterCommitInTransaction = { record, replacedPendingId ->
                    if (replacedPendingId != null) {
                        markTerminatedStopRowInactiveLocked(replacedPendingId)
                    }
                    val currentSession = clientPlaybackSessionId?.let { sessionId ->
                        TerminatedPlaybackSession(
                            serverId = input.serverId,
                            userId = input.userId,
                            entityId = input.entityId,
                            clientPlaybackSessionId = sessionId,
                        )
                    }
                    if (currentSession != null) {
                        terminatedPlaybackSessions.remove(currentSession)
                        terminatedPlaybackSessions[currentSession] = TerminatedSessionRecord(
                            stopOperationId = record.id,
                            stopRowActive = true,
                            producerReleased = false,
                        )
                    }
                    reclaimAllSafeTerminatedSessionsLocked()
                },
            )
        }
    }

    private fun enqueueLocked(
        input: PendingOperationInput,
        onCommitted: (PendingOperationRecord) -> Unit,
        beforeEnqueueInTransaction: (me.paxton.yanamix.data.cache.PendingOperationQueries) -> Unit = {},
        afterCommitInTransaction: (PendingOperationRecord, Long?) -> Unit = { _, _ -> },
    ): PendingOperationRecord {
        val now = clock()
        val coalesceKey = input.coalesceKey()
        val isPlaybackOrWatchedFamily = input.kind.isPlaybackOrWatchedFamily()
        var result: PendingOperationRecord? = null
        var coalesced = false
        var replacedPendingId: Long? = null
        var prunedFailedIds: List<Long> = emptyList()
        var admission: LocalMembershipAdmission? = null
        cache.transaction {
            val queries = cache.pendingOperationQueries
            beforeEnqueueInTransaction(queries)
            val existing = if (isPlaybackOrWatchedFamily) {
                queries.selectPendingByCoalesceKeyOrFailedPlaybackOrWatchedByBucket(
                    coalesce_key = coalesceKey,
                    server_id = input.serverId,
                    user_id = input.userId,
                    entity_id = input.entityId,
                ).executeAsList()
            } else {
                queries.selectPendingAndFailedByCoalesceKey(coalesceKey).executeAsList()
            }
            val pending = existing.firstOrNull { it.state == PendingOperationState.Pending.name }
            prunedFailedIds = existing.filter { it.state == PendingOperationState.Failed.name }.map { it.id }
            val hasFailed = prunedFailedIds.isNotEmpty()
            if (pending != null) {
                // Coalescing is a new user intent. Reinsert the row so AUTOINCREMENT id order remains
                // the single ordering source for overlay precedence and FIFO replay. Preserve the
                // original creation time and accumulated attempts so repeated progress updates do not
                // reset backoff; retain a durable Blocked marker until session recovery clears it.
                replacedPendingId = pending.id
                if (isPlaybackOrWatchedFamily) {
                    if (hasFailed) {
                        queries.deleteCoalescedPendingAndFailedPlaybackOrWatchedByBucket(
                            id = pending.id,
                            server_id = input.serverId,
                            user_id = input.userId,
                            entity_id = input.entityId,
                        )
                    } else {
                        queries.deleteCoalescedPending(pending.id)
                    }
                } else {
                    queries.deletePendingAndFailedByCoalesceKey(coalesceKey)
                }
                queries.insertReplacement(
                    server_id = pending.server_id,
                    user_id = pending.user_id,
                    entity_id = pending.entity_id,
                    op_kind = pending.op_kind,
                    payload = input.payload,
                    coalesce_key = pending.coalesce_key,
                    created_at_epoch_ms = pending.created_at_epoch_ms,
                    updated_at_epoch_ms = now,
                    attempt_count = pending.attempt_count,
                    response_received_at_epoch_ms = pending.response_received_at_epoch_ms
                        ?.takeIf { pending.last_error_kind == "Blocked" },
                    last_error_kind = pending.last_error_kind?.takeIf { it == "Blocked" },
                    last_error_detail = pending.last_error_detail?.takeIf { pending.last_error_kind == "Blocked" },
                )
                result = queries.selectPendingByCoalesceKey(coalesceKey).executeAsOne().toRecord()
                coalesced = true
            } else {
                if (hasFailed) {
                    if (isPlaybackOrWatchedFamily) {
                        queries.deleteFailedPlaybackOrWatchedByBucket(
                            server_id = input.serverId,
                            user_id = input.userId,
                            entity_id = input.entityId,
                        )
                    } else {
                        queries.deleteFailedByCoalesceKey(coalesceKey)
                    }
                }
                queries.insert(
                    server_id = input.serverId,
                    user_id = input.userId,
                    entity_id = input.entityId,
                    op_kind = input.kind.name,
                    payload = input.payload,
                    coalesce_key = coalesceKey,
                    created_at_epoch_ms = now,
                    updated_at_epoch_ms = now,
                )
                result = queries.selectPendingByCoalesceKey(coalesceKey).executeAsOne().toRecord()
            }
            // Both public favorite/watched entry points (and progress) cross this same commit seam.
            // Read the effective state after enqueue, but publish no wake-up until both writes commit.
            admission = membershipStore.admitLocalMember(
                CacheScope(ServerId(input.serverId), UserId(input.userId)),
                MediaId(input.entityId),
                detailSummaryMaterializer,
            )
            afterCommit {
                prunedFailedIds.forEach(::markTerminatedStopRowInactiveLocked)
                result?.let { committedRecord ->
                    afterCommitInTransaction(committedRecord, replacedPendingId)
                }
                if (admission?.isAdmitted != true) {
                    logMembershipSkip(input.kind, admission)
                }
            }
        }
        val record = result ?: error("PendingOperation enqueue did not return a row")
        // P5p.5a（ADR-0068 v1.13）：入队成功留证（kind/entityId/是否合并/准入结果）——
        // 「离线操作没有变化」类问题需要先确认意图确实落了队。事务已提交，此处只读内存。
        logEnqueued(record, coalesced, admission)
        // ADR-0051 v1.2 §3.2 手段 1：提交之后的必要动作全部在存储块内完成，取消打断不了它们。
        // 在唤醒同步器之前运行 onCommitted，使调用方可在同步器消费前登记不等待标记等本地元数据。
        onCommitted(record)
        changeChannel.trySend(Unit)
        stateChangeFlow.tryEmit(Unit)
        return record
    }

    suspend fun operationById(id: Long): PendingOperationRecord? = writeMutex.withLock {
        withContext(storageContext) {
            cache.pendingOperationQueries.selectById(id).executeAsOneOrNull()?.toRecord()
        }
    }

    suspend fun pendingByBucket(serverId: String, userId: String, entityId: String): List<PendingOperationRecord> =
        writeMutex.withLock {
            withContext(storageContext) {
                cache.pendingOperationQueries
                    .selectPendingByBucket(serverId, userId, entityId)
                    .executeAsList()
                    .map(PendingOperation::toRecord)
            }
        }

    suspend fun markInFlight(id: Long): PendingOperationRecord? = writeMutex.withLock {
        withContext(storageContext) {
            val now = clock()
            val queries = cache.pendingOperationQueries
            queries.markInFlight(now, id)
            queries.selectById(id).executeAsOneOrNull()?.toRecord()
        }
    }

    suspend fun markSucceeded(id: Long) = writeMutex.withLock {
        withContext(storageContext) {
            cache.pendingOperationQueries.markSucceeded(id)
        }
    }

    /**
     * InFlight → Pending（退避重试）。若请求在途期间同键已入队 Pending 后继，本行已被后继取代：
     * 部分唯一索引不允许两条同键 Pending，故删除本行（与 [recoverInFlight] 同一处理），返回 null。
     * 后继是更新的 set-to-value 意图，按自身 attempt/next-attempt 发送，不继承本行退避。
     */
    suspend fun markRetry(
        id: Long,
        nextAttemptAtEpochMs: Long,
        errorKind: String,
        errorDetail: String?,
        responseReceivedAtEpochMs: Long? = null,
    ): PendingOperationRecord? = writeMutex.withLock {
        withContext(storageContext) {
            val now = clock()
            val queries = cache.pendingOperationQueries
            var record: PendingOperationRecord? = null
            cache.transaction {
                if (deleteIfSuperseded(id) != null) {
                    afterCommit { markTerminatedStopRowInactiveLocked(id) }
                    return@transaction
                }
                queries.markRetry(
                    updated_at_epoch_ms = now,
                    next_attempt_at_epoch_ms = nextAttemptAtEpochMs,
                    response_received_at_epoch_ms = responseReceivedAtEpochMs,
                    last_error_kind = errorKind,
                    last_error_detail = errorDetail,
                    id = id,
                )
                record = queries.selectById(id).executeAsOneOrNull()?.toRecord()
            }
            stateChangeFlow.tryEmit(Unit)
            record
        }
    }

    /**
     * InFlight → Pending 并记录 Blocked 原因。有同键 Pending 后继时删除本行，并把 Blocked 原因写到后继上，
     * 让重启后的阻塞集恢复（[PendingOperationSynchronizer] 读 `last_error_kind`）不因取代而丢失。返回 null。
     */
    suspend fun markBlocked(
        id: Long,
        errorKind: String,
        errorDetail: String?,
        responseReceivedAtEpochMs: Long? = null,
    ): PendingOperationRecord? = writeMutex.withLock {
        withContext(storageContext) {
            val now = clock()
            val queries = cache.pendingOperationQueries
            var record: PendingOperationRecord? = null
            cache.transaction {
                val successor = deleteIfSuperseded(id)
                if (successor != null) {
                    queries.transferBlockedToPending(
                        updated_at_epoch_ms = now,
                        response_received_at_epoch_ms = responseReceivedAtEpochMs,
                        last_error_kind = errorKind,
                        last_error_detail = errorDetail,
                        id = successor.id,
                    )
                    afterCommit { markTerminatedStopRowInactiveLocked(id) }
                    return@transaction
                }
                queries.markBlocked(
                    updated_at_epoch_ms = now,
                    response_received_at_epoch_ms = responseReceivedAtEpochMs,
                    last_error_kind = errorKind,
                    last_error_detail = errorDetail,
                    id = id,
                )
                record = queries.selectById(id).executeAsOneOrNull()?.toRecord()
            }
            stateChangeFlow.tryEmit(Unit)
            record
        }
    }

    /**
     * 须在事务内调用。目标仍是 InFlight 且同键已有 Pending 后继时删除目标并返回后继；否则不改动并返回 null。
     */
    private fun deleteIfSuperseded(id: Long): PendingOperation? {
        val queries = cache.pendingOperationQueries
        val inFlight = queries.selectById(id).executeAsOneOrNull()
            ?.takeIf { it.state == PendingOperationState.InFlight.name }
            ?: return null
        val successor = queries.selectPendingByCoalesceKey(inFlight.coalesce_key).executeAsOneOrNull() ?: return null
        queries.deleteSuperseded(id)
        return successor
    }

    suspend fun clearBlockedByServer(serverId: String) = writeMutex.withLock {
        withContext(storageContext) {
            cache.pendingOperationQueries.clearBlockedByServer(serverId)
            stateChangeFlow.tryEmit(Unit)
        }
    }

    /**
     * Clears `next_attempt_at_epoch_ms` on non-blocked `Pending` rows after an offline-to-online
     * reconnect so queued operations drain immediately instead of waiting for backoff expiry.
     * Preserves `attempt_count` and `last_error_kind` so [SyncQueueObserver] keeps backlog state
     * without badge flicker until the operation actually succeeds.
     */
    suspend fun clearPendingRetryBackoff(): Int = writeMutex.withLock {
        withContext(storageContext) {
            val now = clock()
            var cleared = 0
            cache.transaction {
                val queries = cache.pendingOperationQueries
                queries.clearPendingRetryBackoff(now)
                cleared = queries.selectChanges().executeAsOne().toInt()
            }
            if (cleared > 0) {
                stateChangeFlow.tryEmit(Unit)
            }
            cleared
        }
    }

    /** Atomically writes the confirmed favorite and removes its successful queue row. */
    suspend fun completeFavorite(
        id: Long,
        favorite: Boolean,
        responseReceivedAtEpochMs: Long,
    ): Boolean = completeFavoriteFenced(
        id = id,
        favorite = favorite,
        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
        expectedWriteEpoch = null,
    )

    internal suspend fun completeFavoriteFenced(
        id: Long,
        favorite: Boolean,
        responseReceivedAtEpochMs: Long,
        expectedWriteEpoch: SqlCacheLifecycle.WriteEpoch?,
    ): Boolean = writeMutex.withLock {
        withSqlCacheWriteLock {
            withContext(storageContext) {
                var completed = false
                cache.transaction {
                    val operation = cache.pendingOperationQueries.selectById(id).executeAsOneOrNull()
                    if (operation == null || operation.state != PendingOperationState.InFlight.name ||
                        operation.op_kind != PendingOperationKind.SetFavorite.name
                    ) {
                        return@transaction
                    }
                    if (isWriteEpochAllowed(operation.server_id, operation.user_id, expectedWriteEpoch)) {
                        val existing = cache.cachedMediaUserStateQueries
                            .selectByMediaIds(operation.server_id, operation.user_id, listOf(operation.entity_id))
                            .executeAsOneOrNull()
                        val shouldApply = existing == null || responseReceivedAtEpochMs >= existing.cached_at_epoch_ms
                        if (shouldApply) {
                            cache.cachedMediaUserStateQueries.insertOrReplace(
                                server_id = operation.server_id,
                                user_id = operation.user_id,
                                media_id = operation.entity_id,
                                watched_status = existing?.watched_status,
                                playback_position_ms = existing?.playback_position_ms,
                                playback_duration_ms = existing?.playback_duration_ms,
                                last_played_epoch_ms = existing?.last_played_epoch_ms,
                                is_favorite = if (favorite) 1L else 0L,
                                unplayed_item_count = existing?.unplayed_item_count,
                                cached_at_epoch_ms = responseReceivedAtEpochMs,
                            )
                        }
                    }
                    cache.pendingOperationQueries.markSucceeded(id)
                    completed = true
                }
                completed
            }
        }
    }

    /** Atomically writes the confirmed explicit watched state and removes its successful queue row. */
    suspend fun completeWatched(
        id: Long,
        status: WatchStatus,
        responseReceivedAtEpochMs: Long,
    ): Boolean = completeWatchedFenced(
        id = id,
        status = status,
        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
        expectedWriteEpoch = null,
    )

    internal suspend fun completeWatchedFenced(
        id: Long,
        status: WatchStatus,
        responseReceivedAtEpochMs: Long,
        expectedWriteEpoch: SqlCacheLifecycle.WriteEpoch?,
    ): Boolean = writeMutex.withLock {
        withSqlCacheWriteLock {
            withContext(storageContext) {
                var completed = false
                var prunedOlderFailed = false
                cache.transaction {
                    val operation = cache.pendingOperationQueries.selectById(id).executeAsOneOrNull()
                    if (operation == null || operation.state != PendingOperationState.InFlight.name ||
                        operation.op_kind != PendingOperationKind.SetWatched.name
                    ) {
                        return@transaction
                    }
                    if (isWriteEpochAllowed(operation.server_id, operation.user_id, expectedWriteEpoch)) {
                        val hasNewerActiveIntent = cache.pendingOperationQueries
                            .selectNewerActivePlaybackOrWatchedIntentId(
                                operation.server_id,
                                operation.user_id,
                                operation.entity_id,
                                operation.id,
                            )
                            .executeAsOneOrNull() != null
                        val maxConfirmedId = cache.pendingOperationWatermarkQueries
                            .selectMaxConfirmedPlaybackOrWatchedId(
                                operation.server_id,
                                operation.user_id,
                                operation.entity_id,
                            )
                            .executeAsOneOrNull()
                        val newerConfirmedAlreadyApplied =
                            maxConfirmedId != null && maxConfirmedId > operation.id
                        val existing = cache.cachedMediaUserStateQueries
                            .selectByMediaIds(operation.server_id, operation.user_id, listOf(operation.entity_id))
                            .executeAsOneOrNull()
                        val staleByCacheTimestamp =
                            existing != null && responseReceivedAtEpochMs < existing.cached_at_epoch_ms
                        val shouldApply = !hasNewerActiveIntent &&
                            !newerConfirmedAlreadyApplied &&
                            !staleByCacheTimestamp
                        if (shouldApply) {
                            // Explicit mark operations carry no playback metadata. Keep those three columns NULL
                            // rather than fabricating a position/duration/date; the status itself is authoritative.
                            cache.cachedMediaUserStateQueries.insertOrReplace(
                                server_id = operation.server_id,
                                user_id = operation.user_id,
                                media_id = operation.entity_id,
                                watched_status = status.name,
                                playback_position_ms = null,
                                playback_duration_ms = null,
                                last_played_epoch_ms = null,
                                is_favorite = existing?.is_favorite,
                                unplayed_item_count = existing?.unplayed_item_count,
                                cached_at_epoch_ms = responseReceivedAtEpochMs,
                            )
                        }
                    }
                    cache.pendingOperationWatermarkQueries.upsertMaxConfirmedPlaybackOrWatchedId(
                        serverId = operation.server_id,
                        userId = operation.user_id,
                        entityId = operation.entity_id,
                        operationId = operation.id,
                    )
                    cache.pendingOperationQueries.deleteOlderFailedPlaybackOrWatchedByBucket(
                        server_id = operation.server_id,
                        user_id = operation.user_id,
                        entity_id = operation.entity_id,
                        id = operation.id,
                    )
                    prunedOlderFailed = cache.pendingOperationQueries.selectChanges().executeAsOne() > 0
                    cache.pendingOperationQueries.markSucceeded(id)
                    completed = true
                    if (prunedOlderFailed) {
                        afterCommit {
                            reconcileTerminatedStopRowsForBucketLocked(
                                serverId = operation.server_id,
                                userId = operation.user_id,
                                entityId = operation.entity_id,
                                confirmedOperationId = operation.id,
                            )
                        }
                    }
                }
                if (prunedOlderFailed) {
                    stateChangeFlow.tryEmit(Unit)
                }
                completed
            }
        }
    }

    /** Atomically writes confirmed playback progress and removes its successful queue row. */
    suspend fun completeProgress(
        id: Long,
        positionMs: Long,
        durationMs: Long?,
        lastPlayedEpochMs: Long,
        responseReceivedAtEpochMs: Long,
    ): Boolean = completeProgressFenced(
        id = id,
        positionMs = positionMs,
        durationMs = durationMs,
        lastPlayedEpochMs = lastPlayedEpochMs,
        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
        expectedWriteEpoch = null,
    )

    internal suspend fun completeProgressFenced(
        id: Long,
        positionMs: Long,
        durationMs: Long?,
        lastPlayedEpochMs: Long,
        responseReceivedAtEpochMs: Long,
        expectedWriteEpoch: SqlCacheLifecycle.WriteEpoch?,
    ): Boolean = completePlaybackPosition(
        id = id,
        expectedKind = PendingOperationKind.SetProgress,
        positionMs = positionMs,
        durationMs = durationMs,
        lastPlayedEpochMs = lastPlayedEpochMs,
        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
        expectedWriteEpoch = expectedWriteEpoch,
    )

    /** Atomically writes confirmed playback stop position and removes its successful queue row. */
    suspend fun completeStop(
        id: Long,
        positionMs: Long,
        durationMs: Long?,
        lastPlayedEpochMs: Long,
        responseReceivedAtEpochMs: Long,
        onCommitted: () -> Unit = {},
    ): Boolean = completeStopFenced(
        id = id,
        positionMs = positionMs,
        durationMs = durationMs,
        lastPlayedEpochMs = lastPlayedEpochMs,
        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
        expectedWriteEpoch = null,
        onCommitted = onCommitted,
    )

    internal suspend fun completeStopFenced(
        id: Long,
        positionMs: Long,
        durationMs: Long?,
        lastPlayedEpochMs: Long,
        responseReceivedAtEpochMs: Long,
        expectedWriteEpoch: SqlCacheLifecycle.WriteEpoch?,
        onCommitted: () -> Unit = {},
    ): Boolean = completePlaybackPosition(
        id = id,
        expectedKind = PendingOperationKind.ReportStop,
        positionMs = positionMs,
        durationMs = durationMs,
        lastPlayedEpochMs = lastPlayedEpochMs,
        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
        expectedWriteEpoch = expectedWriteEpoch,
        onCommitted = onCommitted,
    )

    private suspend fun completePlaybackPosition(
        id: Long,
        expectedKind: PendingOperationKind,
        positionMs: Long,
        durationMs: Long?,
        lastPlayedEpochMs: Long,
        responseReceivedAtEpochMs: Long,
        expectedWriteEpoch: SqlCacheLifecycle.WriteEpoch?,
        onCommitted: () -> Unit = {},
    ): Boolean = writeMutex.withLock {
        withSqlCacheWriteLock {
            withContext(storageContext) {
                var completed = false
                var prunedOlderFailed = false
                cache.transaction {
                    val operation = cache.pendingOperationQueries.selectById(id).executeAsOneOrNull()
                    if (operation == null || operation.state != PendingOperationState.InFlight.name ||
                        operation.op_kind != expectedKind.name
                    ) {
                        return@transaction
                    }
                    if (isWriteEpochAllowed(operation.server_id, operation.user_id, expectedWriteEpoch)) {
                        val hasNewerActiveIntent = cache.pendingOperationQueries
                            .selectNewerActivePlaybackOrWatchedIntentId(
                                operation.server_id,
                                operation.user_id,
                                operation.entity_id,
                                operation.id,
                            )
                            .executeAsOneOrNull() != null
                        val maxConfirmedId = cache.pendingOperationWatermarkQueries
                            .selectMaxConfirmedPlaybackOrWatchedId(
                                operation.server_id,
                                operation.user_id,
                                operation.entity_id,
                            )
                            .executeAsOneOrNull()
                        val newerConfirmedAlreadyApplied =
                            maxConfirmedId != null && maxConfirmedId > operation.id
                        val existing = cache.cachedMediaUserStateQueries
                            .selectByMediaIds(operation.server_id, operation.user_id, listOf(operation.entity_id))
                            .executeAsOneOrNull()
                        val staleByCacheTimestamp =
                            existing != null && responseReceivedAtEpochMs < existing.cached_at_epoch_ms
                        val staleByPlayedTimestamp =
                            existing?.last_played_epoch_ms != null && lastPlayedEpochMs < existing.last_played_epoch_ms
                        val shouldApply = !hasNewerActiveIntent &&
                            !newerConfirmedAlreadyApplied &&
                            !staleByCacheTimestamp &&
                            !staleByPlayedTimestamp
                        if (shouldApply) {
                            cache.cachedMediaUserStateQueries.insertOrReplace(
                                server_id = operation.server_id,
                                user_id = operation.user_id,
                                media_id = operation.entity_id,
                                watched_status = existing?.watched_status,
                                playback_position_ms = positionMs,
                                playback_duration_ms = durationMs,
                                last_played_epoch_ms = lastPlayedEpochMs,
                                is_favorite = existing?.is_favorite,
                                unplayed_item_count = existing?.unplayed_item_count,
                                cached_at_epoch_ms = responseReceivedAtEpochMs,
                            )
                        }
                    }
                    cache.pendingOperationWatermarkQueries.upsertMaxConfirmedPlaybackOrWatchedId(
                        serverId = operation.server_id,
                        userId = operation.user_id,
                        entityId = operation.entity_id,
                        operationId = operation.id,
                    )
                    cache.pendingOperationQueries.deleteOlderFailedPlaybackOrWatchedByBucket(
                        server_id = operation.server_id,
                        user_id = operation.user_id,
                        entity_id = operation.entity_id,
                        id = operation.id,
                    )
                    prunedOlderFailed = cache.pendingOperationQueries.selectChanges().executeAsOne() > 0
                    cache.pendingOperationQueries.markSucceeded(id)
                    completed = true
                    afterCommit {
                        if (expectedKind == PendingOperationKind.ReportStop) {
                            markTerminatedStopRowInactiveLocked(id)
                        }
                        if (prunedOlderFailed) {
                            reconcileTerminatedStopRowsForBucketLocked(
                                serverId = operation.server_id,
                                userId = operation.user_id,
                                entityId = operation.entity_id,
                                confirmedOperationId = operation.id,
                            )
                        }
                        onCommitted()
                    }
                }
                if (prunedOlderFailed) {
                    stateChangeFlow.tryEmit(Unit)
                }
                completed
            }
        }
    }

    private suspend inline fun <T> withSqlCacheWriteLock(block: suspend () -> T): T {
        val lifecycle = sqlCacheLifecycle
        return if (lifecycle != null) {
            lifecycle.writeMutex.withLock { block() }
        } else {
            block()
        }
    }

    private fun isWriteEpochAllowed(
        serverId: String,
        userId: String,
        expectedWriteEpoch: SqlCacheLifecycle.WriteEpoch?,
    ): Boolean {
        val lifecycle = sqlCacheLifecycle ?: return true
        val epoch = expectedWriteEpoch ?: return true
        return lifecycle.isCurrentWriteEpoch(CacheScope(ServerId(serverId), UserId(userId)), epoch)
    }

    suspend fun deleteSuperseded(id: Long) = writeMutex.withLock {
        withContext(storageContext) {
            cache.pendingOperationQueries.deleteSuperseded(id)
            markTerminatedStopRowInactiveLocked(id)
            stateChangeFlow.tryEmit(Unit)
        }
    }

    /**
     * InFlight → Failed（不可重试失败）。若请求在途期间同键已入队 Pending 后继，本行已被后继取代，
     * 删除本行并返回 null，避免过期失败行滞留队列并在后继成功后被误重试。
     */
    suspend fun markFailed(
        id: Long,
        errorKind: String,
        errorDetail: String?,
        responseReceivedAtEpochMs: Long? = null,
    ): PendingOperationRecord? = writeMutex.withLock {
        withContext(storageContext) {
            val now = clock()
            val queries = cache.pendingOperationQueries
            var record: PendingOperationRecord? = null
            cache.transaction {
                if (deleteIfSuperseded(id) != null) return@transaction
                queries.markFailed(now, responseReceivedAtEpochMs, errorKind, errorDetail, id)
                record = queries.selectById(id).executeAsOneOrNull()?.toRecord()
            }
            stateChangeFlow.tryEmit(Unit)
            record
        }
    }

    sealed interface FailedRetryResult {
        data class Requeued(val record: PendingOperationRecord) : FailedRetryResult
        data object Superseded : FailedRetryResult
        data object NotFound : FailedRetryResult
    }

    /**
     * Requeue one Failed row without violating the partial unique index.
     * If a newer Pending/InFlight intent already owns the coalesce key — or, for the
     * SetWatched/SetProgress/ReportStop family, a newer active or durably confirmed playback/watched
     * operation exists in the same bucket — the Failed row is obsolete and is deleted inside the
     * same transaction. Otherwise the row keeps its id, created_at_epoch_ms, and attempt count in
     * place and is made immediately eligible by clearing next_attempt_at_epoch_ms,
     * response_received_at_epoch_ms, last_error_kind, and last_error_detail.
     */
    suspend fun retryFailed(id: Long): DomainResult<FailedRetryResult> = withQueueStorageBoundary(
        operation = "retryFailed",
        errorCode = DomainErrorCode.SyncQueueActionFailed,
    ) {
        writeMutex.withLock {
            withContext(storageContext) {
                var result: FailedRetryResult = FailedRetryResult.NotFound
                val now = clock()
                cache.transaction {
                    val queries = cache.pendingOperationQueries
                    val failed = queries.selectById(id).executeAsOneOrNull()
                    if (failed == null || failed.state != PendingOperationState.Failed.name) return@transaction
                    val activeSameKind = queries.selectActiveByCoalesceKeyExcept(failed.coalesce_key, id).executeAsOneOrNull()
                    val superseded = if (activeSameKind != null) {
                        true
                    } else if (isPlaybackOrWatchedKindName(failed.op_kind)) {
                        val hasNewerActiveCrossKind = queries.selectNewerActivePlaybackOrWatchedIntentId(
                            failed.server_id,
                            failed.user_id,
                            failed.entity_id,
                            failed.id,
                        ).executeAsOneOrNull() != null
                        val maxConfirmedId = cache.pendingOperationWatermarkQueries
                            .selectMaxConfirmedPlaybackOrWatchedId(
                                failed.server_id,
                                failed.user_id,
                                failed.entity_id,
                            )
                            .executeAsOneOrNull()
                        hasNewerActiveCrossKind || (maxConfirmedId != null && maxConfirmedId > failed.id)
                    } else {
                        false
                    }
                    if (superseded) {
                        queries.deleteFailed(id)
                        afterCommit { markTerminatedStopRowInactiveLocked(id) }
                        result = FailedRetryResult.Superseded
                    } else {
                        queries.retryFailed(now, id)
                        result = queries.selectById(id).executeAsOneOrNull()
                            ?.let { FailedRetryResult.Requeued(it.toRecord()) }
                            ?: FailedRetryResult.NotFound
                    }
                }
                stateChangeFlow.tryEmit(Unit)
                if (result is FailedRetryResult.Requeued) changeChannel.trySend(Unit)
                result
            }
        }
    }

    override suspend fun retryFailedOperation(id: Long): DomainResult<Unit> =
        when (val result = retryFailed(id)) {
            is DomainResult.Success -> DomainResult.Success(Unit)
            is DomainResult.Failure -> result
        }

    override suspend fun discardFailedOperation(id: Long): DomainResult<Unit> =
        when (val result = discardFailed(id)) {
            is DomainResult.Success -> DomainResult.Success(Unit)
            is DomainResult.Failure -> result
        }

    /** Explicitly discard one Failed row; no automatic caller uses this command. */
    suspend fun discardFailed(id: Long): DomainResult<Boolean> = withQueueStorageBoundary(
        operation = "discardFailed",
        errorCode = DomainErrorCode.SyncQueueActionFailed,
    ) {
        writeMutex.withLock {
            withContext(storageContext) {
                val deleted = cache.pendingOperationQueries.selectById(id).executeAsOneOrNull()
                    ?.state == PendingOperationState.Failed.name
                if (deleted) {
                    cache.pendingOperationQueries.deleteFailed(id)
                    markTerminatedStopRowInactiveLocked(id)
                    stateChangeFlow.tryEmit(Unit)
                }
                deleted
            }
        }
    }

    /**
     * ADR-0072 决策 A：取消一条**尚未发出**的意图。
     *
     * 核 state 与删行在**同一条语句**内（`cancelPending` 的 DELETE 自带 `AND state = 'Pending'`），
     * 故不存在「先判定为 Pending、转手已被同步器标成 InFlight」的窗口；返回值直接取该语句的
     * 受影响行数（`selectChanges`，与应用删除语句背靠背、同事务同连接）。
     * 返回 `false` 只有两种含义：行已不存在（已被同步成功删掉），或它已进入 `InFlight`
     * ——请求已在发送中，不可取消（ADR-0072 决策 A）。
     *
     * **本方法不做任何通知。** 删行与服务端同步成功在存储层是同一件事（成功也表现为删行），
     * 本地值的回退由既有 SQL 派生完成：effective 覆盖层不再 JOIN 到该行 ⇒ 派生列表按 effective
     * 过滤 ⇒ 所有存活订阅重发射（ADR-0072 决策 A 明确禁止「手动通知各页面」）。
     */
    suspend fun cancelPending(id: Long): DomainResult<Boolean> = withQueueStorageBoundary(
        operation = "cancelPending",
        errorCode = DomainErrorCode.SyncQueueActionFailed,
    ) {
        writeMutex.withLock {
            withContext(storageContext) {
                var cancelled = false
                cache.transaction {
                    val queries = cache.pendingOperationQueries
                    queries.cancelPending(id)
                    cancelled = queries.selectChanges().executeAsOne() > 0
                    if (cancelled) {
                        afterCommit { markTerminatedStopRowInactiveLocked(id) }
                    }
                }
                if (cancelled) stateChangeFlow.tryEmit(Unit)
                cancelled
            }
        }
    }

    /**
     * ADR-0072 决策 A：清空队列 = **Pending + Failed**，`serverId` 非空时只清该服务器。
     * **不动 `InFlight`**——请求已在发送中，删掉它只会让前驱的 `completeX` 无所依附，
     * 队列也会少掉一条真实在途记录。返回实际删除的行数（供确认框如实报数）。
     */
    suspend fun clearQueue(serverId: String? = null): DomainResult<Int> = withQueueStorageBoundary(
        operation = "clearQueue",
        errorCode = DomainErrorCode.SyncQueueActionFailed,
    ) {
        writeMutex.withLock {
            withContext(storageContext) {
                var cleared = 0
                cache.transaction {
                    val queries = cache.pendingOperationQueries
                    if (serverId == null) queries.clearPendingAndFailed() else queries.clearPendingAndFailedByServer(serverId)
                    cleared = queries.selectChanges().executeAsOne().toInt()
                }
                if (cleared > 0) {
                    terminatedPlaybackSessions.forEach { (session, record) ->
                        if ((serverId == null || session.serverId == serverId) &&
                            record.stopRowActive &&
                            cache.pendingOperationQueries.selectById(record.stopOperationId).executeAsOneOrNull() == null
                        ) {
                            record.stopRowActive = false
                        }
                    }
                    reclaimAllSafeTerminatedSessionsLocked()
                    stateChangeFlow.tryEmit(Unit)
                }
                cleared
            }
        }
    }

    suspend fun recoverInFlight(): Long = writeMutex.withLock {
        withContext(storageContext) {
            val now = clock()
            val deletedIds = mutableListOf<Long>()
            cache.transaction {
                val queries = cache.pendingOperationQueries
                queries.selectInFlight().executeAsList().forEach { inFlight ->
                    // A successor may already be Pending after an interrupted process. Both cannot be
                    // Pending under the coalesce index; the newer set-to-value successor supersedes the
                    // uncertain older request without losing the latest user intent.
                    if (queries.selectPendingByCoalesceKey(inFlight.coalesce_key).executeAsOneOrNull() != null) {
                        queries.deleteSuperseded(inFlight.id)
                        deletedIds += inFlight.id
                    } else {
                        queries.resetInFlightById(now, inFlight.id)
                    }
                }
                if (deletedIds.isNotEmpty()) {
                    afterCommit { deletedIds.forEach(::markTerminatedStopRowInactiveLocked) }
                }
            }
            if (deletedIds.isNotEmpty()) stateChangeFlow.tryEmit(Unit)
            cache.pendingOperationQueries.countPending().executeAsOne()
        }
    }

    suspend fun deleteByServer(serverId: String) = writeMutex.withLock {
        withContext(storageContext) {
            cache.transaction {
                cache.pendingOperationQueries.deleteByServer(serverId)
                cache.pendingOperationWatermarkQueries.deleteByServer(serverId)
            }
            terminatedPlaybackSessions.keys.removeAll { it.serverId == serverId }
            serverDeletionEpochs.update { epochs ->
                epochs + (serverId to ((epochs[serverId] ?: 0L) + 1L))
            }
            stateChangeFlow.tryEmit(Unit)
        }
    }

    internal suspend fun deleteByServerIfEpochMatches(
        serverId: String,
        expectedDeletionEpoch: Long,
    ): Boolean = writeMutex.withLock {
        withContext(storageContext) {
            if (currentDeletionEpoch(serverId) != expectedDeletionEpoch) {
                return@withContext false
            }
            cache.transaction {
                cache.pendingOperationQueries.deleteByServer(serverId)
                cache.pendingOperationWatermarkQueries.deleteByServer(serverId)
            }
            terminatedPlaybackSessions.keys.removeAll { it.serverId == serverId }
            serverDeletionEpochs.update { epochs ->
                epochs + (serverId to (expectedDeletionEpoch + 1L))
            }
            stateChangeFlow.tryEmit(Unit)
            true
        }
    }

    suspend fun countByBucket(serverId: String, userId: String, entityId: String): Long = writeMutex.withLock {
        withContext(storageContext) {
            cache.pendingOperationQueries.countByBucket(serverId, userId, entityId).executeAsOne()
        }
    }

    suspend fun pendingOperations(): List<PendingOperationRecord> = writeMutex.withLock {
        withContext(storageContext) {
            cache.pendingOperationQueries.selectPending().executeAsList().map(PendingOperation::toRecord)
        }
    }

    suspend fun failedByBucket(serverId: String, userId: String, entityId: String): List<PendingOperationRecord> =
        writeMutex.withLock {
            withContext(storageContext) {
                cache.pendingOperationQueries
                    .selectFailedByBucket(serverId, userId, entityId)
                    .executeAsList()
                    .map(PendingOperation::toRecord)
            }
        }

    override suspend fun failedOperations(): DomainResult<List<PendingOperationRecord>> = withQueueStorageBoundary(
        operation = "failedOperations",
        errorCode = DomainErrorCode.SyncQueueReadFailed,
    ) {
        writeMutex.withLock {
            withContext(storageContext) {
                cache.pendingOperationQueries.selectFailed().executeAsList().mapNotNull { row ->
                    row.toRecordOrNull(logger)
                }
            }
        }
    }

    private suspend inline fun <T> withQueueStorageBoundary(
        operation: String,
        errorCode: DomainErrorCode,
        block: suspend () -> T,
    ): DomainResult<T> = mapStorageErrors(
        mapFailure = { error ->
            val errorType = error::class.simpleName ?: "Throwable"
            logStorageFailure(operation = operation, errorType = errorType)
            DomainResult.Failure(
                DomainError.StorageFailure(
                    message = "Sync queue storage operation failed: $operation.",
                    cause = errorType,
                    code = errorCode,
                ),
            )
        },
    ) {
        DomainResult.Success(block())
    }

    private fun logStorageFailure(operation: String, errorType: String) {
        val message = when (AppLanguageSettings.lockedDisplayLanguage) {
            AppDisplayLanguage.SimplifiedChinese ->
                "同步队列存储操作失败：operation=$operation; errorType=$errorType"
            else ->
                "Sync queue storage operation failed: operation=$operation; errorType=$errorType"
        }
        logger?.log(
            level = LogLevel.Error,
            tag = "PendingOperationStore",
            message = message,
            cause = null,
            context = LogContext(),
        )
    }

    suspend fun drainBucket(
        serverId: String,
        userId: String,
        entityId: String,
        process: suspend (PendingOperationRecord) -> PendingOperationDisposition,
    ) = drainBucketClaimed(serverId, userId, entityId) { claimed ->
        process(claimed.record)
    }

    internal suspend fun drainBucketClaimed(
        serverId: String,
        userId: String,
        entityId: String,
        process: suspend (ClaimedPendingOperation) -> PendingOperationDisposition,
    ) {
        bucketMutex(serverId, userId, entityId).withLock {
            while (true) {
                // 「选下一条 + 标 InFlight + 绑定删除代际与缓存写代际」是一段本地语句，整段搬进存储上下文；
                // `process(claimed)`（可能含网络）仍在锁外、也在存储块外。取锁仍然在切线程之前，顺序不变。
                val claimed = writeMutex.withLock {
                    withContext(storageContext) {
                        cache.pendingOperationQueries
                            .selectNextPendingByBucket(serverId, userId, entityId)
                            .executeAsOneOrNull()
                            ?.let { pending ->
                                if (pending.next_attempt_at_epoch_ms != null &&
                                    pending.next_attempt_at_epoch_ms > clock()
                                ) {
                                    return@withContext null
                                }
                                cache.pendingOperationQueries.markInFlight(clock(), pending.id)
                                val record = cache.pendingOperationQueries.selectById(pending.id).executeAsOne().toRecord()
                                ClaimedPendingOperation(
                                    record = record,
                                    deletionEpoch = currentDeletionEpoch(serverId),
                                    writeEpoch = sqlCacheLifecycle?.currentWriteEpoch(
                                        CacheScope(ServerId(serverId), UserId(userId)),
                                    ),
                                )
                            }
                    }
                } ?: return

                // P5p.5a（ADR-0068 v1.13）：单个操作的处理边界。请求已成功但 completeX/markX 落库
                // 抛出时，不得让异常杀死消费协程——包装为 [PendingOperationCommitException] 交给
                // 调用方（同步器记日志、停本桶、继续其它桶）。不写任何 disposition（DB 可能正是
                // 故障源），行保持 InFlight，由下一次 drainIfOnline 开头的 recoverInFlight 重置重发。
                val record = claimed.record
                try {
                    var stopAfterDisposition = false
                    when (val disposition = process(claimed)) {
                        PendingOperationDisposition.Succeeded -> markSucceeded(record.id)
                        PendingOperationDisposition.Completed -> Unit
                        is PendingOperationDisposition.Retry -> {
                            markRetry(
                                id = record.id,
                                nextAttemptAtEpochMs = disposition.nextAttemptAtEpochMs,
                                errorKind = disposition.errorKind,
                                errorDetail = disposition.errorDetail,
                                responseReceivedAtEpochMs = disposition.responseReceivedAtEpochMs,
                            )
                            stopAfterDisposition = !disposition.continueImmediately
                        }
                        is PendingOperationDisposition.Blocked -> {
                            if (!disposition.alreadyCommitted) markBlocked(
                                id = record.id,
                                errorKind = disposition.errorKind,
                                errorDetail = disposition.errorDetail,
                                responseReceivedAtEpochMs = disposition.responseReceivedAtEpochMs,
                            )
                            stopAfterDisposition = true
                        }
                        is PendingOperationDisposition.Failed -> markFailed(
                            id = record.id,
                            errorKind = disposition.errorKind,
                            errorDetail = disposition.errorDetail,
                            responseReceivedAtEpochMs = disposition.responseReceivedAtEpochMs,
                        )
                    }
                    if (stopAfterDisposition) return@withLock
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    throw PendingOperationCommitException(record, e)
                }
            }
        }
    }

    internal suspend fun terminatedPlaybackSessionCountForTest(): Int = writeMutex.withLock {
        terminatedPlaybackSessions.size
    }

    private fun markTerminatedStopRowInactiveLocked(operationId: Long) {
        var changed = false
        terminatedPlaybackSessions.values.forEach { record ->
            if (record.stopOperationId == operationId && record.stopRowActive) {
                record.stopRowActive = false
                changed = true
            }
        }
        if (changed) {
            reclaimAllSafeTerminatedSessionsLocked()
        }
    }

    private fun incrementInFlightProgress(session: TerminatedPlaybackSession) {
        inFlightProgressCounts.update { counts ->
            counts + (session to ((counts[session] ?: 0) + 1))
        }
    }

    private fun decrementInFlightProgress(session: TerminatedPlaybackSession): Int {
        var remaining = 0
        inFlightProgressCounts.update { counts ->
            val next = ((counts[session] ?: 0) - 1).coerceAtLeast(0)
            remaining = next
            if (next == 0) counts - session else counts + (session to next)
        }
        return remaining
    }

    private fun reclaimTerminatedSessionIfSafeLocked(session: TerminatedPlaybackSession) {
        val record = terminatedPlaybackSessions[session] ?: return
        if (!record.stopRowActive && record.producerReleased && (inFlightProgressCounts.value[session] ?: 0) == 0) {
            terminatedPlaybackSessions.remove(session)
        }
    }

    private fun reclaimAllSafeTerminatedSessionsLocked() {
        val inFlight = inFlightProgressCounts.value
        val iterator = terminatedPlaybackSessions.entries.iterator()
        while (iterator.hasNext()) {
            val (session, record) = iterator.next()
            if (!record.stopRowActive && record.producerReleased && (inFlight[session] ?: 0) == 0) {
                iterator.remove()
            }
        }
    }

    private fun reconcileTerminatedStopRowsForBucketLocked(
        serverId: String,
        userId: String,
        entityId: String,
        confirmedOperationId: Long,
    ) {
        var changed = false
        terminatedPlaybackSessions.forEach { (session, record) ->
            if (session.serverId == serverId &&
                session.userId == userId &&
                session.entityId == entityId &&
                record.stopRowActive &&
                record.stopOperationId < confirmedOperationId &&
                cache.pendingOperationQueries.selectById(record.stopOperationId).executeAsOneOrNull() == null
            ) {
                record.stopRowActive = false
                changed = true
            }
        }
        if (changed) {
            reclaimAllSafeTerminatedSessionsLocked()
        }
    }

    private suspend fun bucketMutex(serverId: String, userId: String, entityId: String): Mutex =
        bucketRegistryMutex.withLock {
            bucketMutexes.getOrPut(PendingOperationBucket(serverId, userId, entityId)) { Mutex() }
        }

    private fun logMembershipSkip(kind: PendingOperationKind, reason: LocalMembershipAdmission?) {
        val message = when (AppLanguageSettings.lockedDisplayLanguage) {
            AppDisplayLanguage.SimplifiedChinese -> "本地成员插入跳过：reason=${reason?.name ?: "Unknown"}; kind=${kind.name}"
            else -> "Local membership insertion skipped: reason=${reason?.name ?: "Unknown"}; kind=${kind.name}"
        }
        logger?.log(
            level = LogLevel.Warning,
            tag = "PendingOperationStore",
            message = message,
            context = LogContext(domain = when (kind) {
                PendingOperationKind.SetFavorite -> LogDomain.Favorites
                PendingOperationKind.SetWatched,
                PendingOperationKind.SetProgress,
                PendingOperationKind.ReportStop,
                -> LogDomain.Playback
            }),
        )
    }

    /** P5p.5a（ADR-0068 v1.13）：入队成功留证——kind / entityId / 是否合并到既有行 / 成员准入结果。 */
    private fun logEnqueued(
        record: PendingOperationRecord,
        coalesced: Boolean,
        admission: LocalMembershipAdmission?,
    ) {
        if (logger == null) return
        val message = when (AppLanguageSettings.lockedDisplayLanguage) {
            AppDisplayLanguage.SimplifiedChinese ->
                "本地操作已入队：kind=${record.kind.name}; entityId=${record.entityId}; coalesced=$coalesced; admission=${admission?.name ?: "Unknown"}"
            else ->
                "Local operation enqueued: kind=${record.kind.name}; entityId=${record.entityId}; coalesced=$coalesced; admission=${admission?.name ?: "Unknown"}"
        }
        logger.log(
            level = LogLevel.Debug,
            tag = "PendingOperationStore",
            message = message,
            context = LogContext(
                domain = when (record.kind) {
                    PendingOperationKind.SetFavorite -> LogDomain.Favorites
                    PendingOperationKind.SetWatched,
                    PendingOperationKind.SetProgress,
                    PendingOperationKind.ReportStop,
                    -> LogDomain.Playback
                },
                // operation 是操作节点标题的唯一来源（查看器取组内时间最晚的非空 operation，无则回退 tag）。
                // 写入口包上 trace 后，入队盒子内往往只有这一条日志，缺它标题就退化成类名
                // `PendingOperationStore`——用户看不出这是「收藏」还是「已看」还是「进度」。
                operation = record.kind.enqueueOperationLabel(),
                extras = mapOf(
                    LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS to LogContext.PENDING_OPERATION_STATUS_ENQUEUED,
                    LogContext.EXTRA_PENDING_OPERATION_KIND to record.kind.name,
                    LogContext.EXTRA_PENDING_OPERATION_SERVER_ID to record.serverId,
                    LogContext.EXTRA_PENDING_OPERATION_ENTITY_ID to record.entityId,
                ),
            ),
        )
    }

    /**
     * 入队留证日志的 operation：**执行同一次写操作的数据源层用的同一个字符串**，不另起名。
     *
     * - [PendingOperationKind.SetFavorite] → `EmbyDatasource.setFavorite` 的「设置收藏状态」；
     * - [PendingOperationKind.SetWatched] → `EmbyPlaybackReporter.reportWatchState` 的「上报观看状态」；
     * - [PendingOperationKind.SetProgress] → `EmbyPlaybackReporter.reportProgress` 的「上报播放进度」；
     * - [PendingOperationKind.ReportStop] → `EmbyPlaybackReporter.reportStop` 的「上报播放停止」。
     *
     * 为什么必须同字符串：入队盒子（带页面 chip）与队列补发盒子（带「同步」chip）描述的是同一件事的
     * 两端，换个词会让用户以为它们是两种操作。补发侧自己的编排 operation 是 `PendingOperationSynchronizer`
     * 的「同步收藏队列操作」等——那是**编排层**的业务目的，与本处（数据源层的动作名）分属两层，不冲突。
     *
     * 文案经 [AppLanguageSettings.lockedDisplayLanguage] 分支提供（本文件既有范式）：简中分支逐字取
     * 数据源层既有字符串，其余语言为英文回退（数据源层暂只有简中，故英文侧无对应既有字符串可比对）。
     */
    private fun PendingOperationKind.enqueueOperationLabel(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> when (this) {
            PendingOperationKind.SetFavorite -> "设置收藏状态"
            PendingOperationKind.SetWatched -> "上报观看状态"
            PendingOperationKind.SetProgress -> "上报播放进度"
            PendingOperationKind.ReportStop -> "上报播放停止"
        }
        else -> when (this) {
            PendingOperationKind.SetFavorite -> "Set favorite state"
            PendingOperationKind.SetWatched -> "Report watch state"
            PendingOperationKind.SetProgress -> "Report playback progress"
            PendingOperationKind.ReportStop -> "Report playback stop"
        }
    }
}

/**
 * P5p.5a（ADR-0068 v1.13）：单个操作的处理边界（process 调用 + disposition 落库）抛出了
 * 非取消异常。行保持 InFlight（不写 disposition——DB 可能正是故障源），由下一次
 * `drainIfOnline` 开头的 `recoverInFlight` 重置为 Pending 后重发；同步器捕获本异常以
 * 记 `commit_failed` 日志、停本桶并继续其它桶。
 */
class PendingOperationCommitException(
    val operation: PendingOperationRecord,
    cause: Throwable,
) : Exception(cause)

internal sealed interface SessionProgressEnqueueOutcome {
    data class Enqueued(val record: PendingOperationRecord) : SessionProgressEnqueueOutcome
    data object Suppressed : SessionProgressEnqueueOutcome
    data object ServerDeleted : SessionProgressEnqueueOutcome
}

private data class PendingOperationBucket(
    val serverId: String,
    val userId: String,
    val entityId: String,
)

private data class TerminatedPlaybackSession(
    val serverId: String,
    val userId: String,
    val entityId: String,
    val clientPlaybackSessionId: String,
)

private data class TerminatedSessionRecord(
    var stopOperationId: Long,
    var stopRowActive: Boolean,
    var producerReleased: Boolean = false,
)

private fun PendingOperationKind.isPlaybackOrWatchedFamily(): Boolean = when (this) {
    PendingOperationKind.SetWatched,
    PendingOperationKind.SetProgress,
    PendingOperationKind.ReportStop,
    -> true
    PendingOperationKind.SetFavorite -> false
}

private fun isPlaybackOrWatchedKindName(opKind: String): Boolean =
    opKind == PendingOperationKind.SetWatched.name ||
        opKind == PendingOperationKind.SetProgress.name ||
        opKind == PendingOperationKind.ReportStop.name

private fun coalesceKeyFor(
    serverId: String,
    userId: String,
    entityId: String,
    kind: PendingOperationKind,
): String = listOf(serverId, userId, entityId, kind.name).joinToString("\u001F")

private fun PendingOperationInput.coalesceKey(): String =
    coalesceKeyFor(serverId, userId, entityId, kind)

private fun PendingOperation.toRecordOrNull(logger: AppLogger?): PendingOperationRecord? {
    val parsedKind = PendingOperationKind.entries.firstOrNull { it.name == op_kind }
    val parsedState = PendingOperationState.entries.firstOrNull { it.name == state }
    if (parsedKind == null || parsedState == null) {
        val message = when (AppLanguageSettings.lockedDisplayLanguage) {
            AppDisplayLanguage.SimplifiedChinese ->
                "跳过损坏的同步队列记录：rowId=$id; invalidKind=${parsedKind == null}; invalidState=${parsedState == null}"
            else ->
                "Skipping corrupt sync queue record: rowId=$id; invalidKind=${parsedKind == null}; invalidState=${parsedState == null}"
        }
        logger?.log(
            level = LogLevel.Warning,
            tag = "PendingOperationStore",
            message = message,
            cause = null,
            context = LogContext(),
        )
        return null
    }
    return PendingOperationRecord(
        id = id,
        serverId = server_id,
        userId = user_id,
        entityId = entity_id,
        kind = parsedKind,
        payload = payload,
        coalesceKey = coalesce_key,
        state = parsedState,
        createdAtEpochMs = created_at_epoch_ms,
        updatedAtEpochMs = updated_at_epoch_ms,
        attemptCount = attempt_count,
        nextAttemptAtEpochMs = next_attempt_at_epoch_ms,
        responseReceivedAtEpochMs = response_received_at_epoch_ms,
        lastErrorKind = last_error_kind,
        lastErrorDetail = last_error_detail,
    )
}

private fun PendingOperation.toRecord(): PendingOperationRecord = PendingOperationRecord(
    id = id,
    serverId = server_id,
    userId = user_id,
    entityId = entity_id,
    kind = PendingOperationKind.valueOf(op_kind),
    payload = payload,
    coalesceKey = coalesce_key,
    state = PendingOperationState.valueOf(state),
    createdAtEpochMs = created_at_epoch_ms,
    updatedAtEpochMs = updated_at_epoch_ms,
    attemptCount = attempt_count,
    nextAttemptAtEpochMs = next_attempt_at_epoch_ms,
    responseReceivedAtEpochMs = response_received_at_epoch_ms,
    lastErrorKind = last_error_kind,
    lastErrorDetail = last_error_detail,
)

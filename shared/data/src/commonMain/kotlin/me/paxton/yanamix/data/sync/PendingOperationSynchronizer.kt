package me.paxton.yanamix.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.data.ownedChildScope
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.retry.RetryBackoffSpec
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

/**
 * Replays durable local-first mutations when the network is available.
 *
 * The synchronizer has no polling loop and no attempt/depth/batch/overall-time limit. Network state
 * and enqueue notifications wake it; transient failures schedule the existing exponential backoff
 * curve and then wait for the network gate again. On restart it reschedules backoff wakeups from the
 * persisted `next_attempt_at`, so a backoff window is no longer lost with the process (P5o.5b).
 * `CancellationException` is deliberately rethrown.
 *
 * P5p.5a (ADR-0068 v1.13): a storage failure while committing a single operation's disposition no
 * longer kills the consumer. The per-operation boundary in `PendingOperationStore.drainBucket` wraps
 * such failures in [PendingOperationCommitException]; the bucket stops (same shape as a Retry stop),
 * other buckets continue, the row stays InFlight, and the `recoverInFlight` at the start of every
 * [drainIfOnline] resets it to Pending so the next wakeup resends it (requests are HTTP-idempotent).
 * A loop-level guard logs any remaining drain-path failure (`drain_failed`) and keeps consuming.
 *
 * Authentication failure blocks one (serverId, userId) scope rather than an entity bucket: a 401 or a
 * missing/mismatched stored session pauses every bucket of that user on that server, while other users
 * and servers continue draining. Rows remain Pending and are resumed only by [onSessionUpdated], which is
 * wired to a successful durable login/session restore; there is intentionally no time-based unblock or
 * retry cap. 403 is not an authentication block: re-login cannot grant a permission, so it fails only the
 * operation. Decision and history: docs/adr/fda442c3-d651-4b68-ad56-19b9aa094fe0-queue-user-scope-blocking-and-permission-errors.md
 * (supersedes the server-wide 401/403 block of legacy ADR-0068 §8).
 */
class PendingOperationSynchronizer(
    private val store: PendingOperationStore,
    private val datasource: MediaDatasource,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val networkMonitor: NetworkMonitor,
    scope: CoroutineScope,
    private val clock: () -> Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() },
    private val backoffDelay: suspend (Duration) -> Unit = { duration -> delay(duration) },
    private val logger: AppLogger? = null,
    private val dataChangeBus: DataChangeBus? = null,
    private val maxConcurrentBucketDrains: Int = DEFAULT_MAX_CONCURRENT_BUCKET_DRAINS,
) {
    init {
        require(maxConcurrentBucketDrains > 0) {
            "maxConcurrentBucketDrains must be positive, was $maxConcurrentBucketDrains"
        }
    }

    private val bucketDrainSemaphore = Semaphore(maxConcurrentBucketDrains)
    constructor(
        store: PendingOperationStore,
        datasource: MediaDatasource,
        settingsStore: SettingsStore,
        tokenStore: TokenStore,
        networkMonitor: NetworkMonitor,
        scope: CoroutineScope,
        clock: () -> Long,
        backoffDelay: suspend (Duration) -> Unit,
        logger: AppLogger?,
    ) : this(
        store = store,
        datasource = datasource,
        settingsStore = settingsStore,
        tokenStore = tokenStore,
        networkMonitor = networkMonitor,
        scope = scope,
        clock = clock,
        backoffDelay = backoffDelay,
        logger = logger,
        dataChangeBus = null,
    )

    private val scope = scope.ownedChildScope()
    private val wakeups = Channel<Unit>(Channel.UNLIMITED)
    private var worker: Job? = null
    private val bucketDrainSignals = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val authBlocks: AuthBlockCoordinator = AuthBlockCoordinator(
        store = store,
        settingsStore = settingsStore,
        tokenStore = tokenStore,
        clock = clock,
        onBlockedLogged = { operation, status, errorKind, errorDetail ->
            executor.logBlocked(operation, status, errorKind, errorDetail)
        },
        onRevokeStopConfirmations = { serverId, newIdentity, error ->
            stopConfirmations.revokeStopConfirmationsForAuthChange(serverId, newIdentity, error)
        },
        onFailStopWaitersForServer = { serverId, error ->
            stopConfirmations.failStopWaitersForServer(serverId, error)
        },
        activeAuthIdentity = { serverId ->
            stopConfirmations.activeAuthIdentity(serverId)
        },
    )

    private val stopConfirmations: StopConfirmationCoordinator = StopConfirmationCoordinator(
        store = store,
        settingsStore = settingsStore,
        tokenStore = tokenStore,
        networkMonitor = networkMonitor,
        clock = clock,
        bucketDrainSignals = bucketDrainSignals,
        blockedScopes = authBlocks.blockedScopes,
        isScopeBlocked = authBlocks::isScopeBlocked,
        sessionGenerationFor = authBlocks::currentSessionGeneration,
        logger = logger,
    )

    private val executor: PendingOperationExecutor = PendingOperationExecutor(
        store = store,
        datasource = datasource,
        settingsStore = settingsStore,
        tokenStore = tokenStore,
        networkMonitor = networkMonitor,
        authBlocks = authBlocks,
        stopConfirmations = stopConfirmations,
        clock = clock,
        scheduleRetry = ::scheduleRetry,
        logger = logger,
        dataChangeBus = dataChangeBus,
    )

    /**
     * Servers whose **current** login (or missing login) is blocked by authentication, i.e. a blocked
     * scope whose user is the server's stored session user, or any blocked scope while no session is
     * stored. Residual rows of another user stay blocked in their own scope without blocking the
     * currently logged-in user's actions, badge, or sync-center group.
     */
    val blockedServers: StateFlow<Set<String>> = authBlocks.blockedServers

    companion object {
        /**
         * Default concurrent bucket drain limit, matching OkHttp's standard
         * `Dispatcher.maxRequestsPerHost` baseline while keeping UI/image HTTP
         * dispatcher concurrency unbounded.
         */
        const val DEFAULT_MAX_CONCURRENT_BUCKET_DRAINS: Int = 5
    }

    fun close() {
        scope.cancel()
        wakeups.close()
        stopConfirmations.failAllStopWaiters(
            error = DomainError.ExternalFailure("PendingOperationSynchronizer closed."),
            markClosed = true,
        )
    }

    fun start(): Job {
        worker?.let { return it }
        return scope.launch {
            coroutineScope {
                var deferredRetriesRescheduled = false
                var deferredRetryRecoveryAttempts = 0L
                var deferredRetryRecoveryJob: Job? = null
                val recoveryWakeupScheduled = MutableStateFlow(false)

                fun scheduleDeferredRetryRecovery() {
                    if (!recoveryWakeupScheduled.compareAndSet(expect = false, update = true)) return
                    deferredRetryRecoveryAttempts += 1L
                    val delayDuration = RetryBackoffSpec.delayFor(deferredRetryRecoveryAttempts)
                    executor.logDeferredRetryRecoveryScheduled(delayDuration, deferredRetryRecoveryAttempts)
                    deferredRetryRecoveryJob = launch {
                        try {
                            backoffDelay(delayDuration)
                        } finally {
                            // Clear strictly before wakeups.send(Unit) so an immediate re-failure on
                            // wakeup cannot observe a stale true flag and drop the next recovery timer.
                            recoveryWakeupScheduled.value = false
                        }
                        wakeups.send(Unit)
                    }
                }

                runStartupRecoveryStep("recoverInFlight") { store.recoverInFlight() }
                runStartupRecoveryStep("restoreBlockedServers") { authBlocks.restoreBlockedServers() }
                runStartupRecoveryStep("rescheduleDeferredRetries") {
                    rescheduleDeferredRetries()
                    deferredRetriesRescheduled = true
                }
                launch {
                    store.enqueueEvents.collect { wakeups.send(Unit) }
                }
                launch {
                    store.stateChanges.collect {
                        if (authBlocks.hasBlockedScopes()) {
                            try {
                                authBlocks.refreshBlockedServers()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                executor.logDrainFailed(e)
                            }
                        }
                    }
                }
                launch {
                    var previousOnline: Boolean? = null
                    networkMonitor.state.collect { state ->
                        val isOnline = state.isOnline
                        if (previousOnline == false && isOnline) {
                            try {
                                store.clearPendingRetryBackoff()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                executor.logDrainFailed(e)
                            }
                        }
                        previousOnline = isOnline
                        if (isOnline) {
                            wakeups.send(Unit)
                        }
                    }
                }
                launch {
                    RealServerRepository.serverCleanupFinishedEvents.collect { wakeups.send(Unit) }
                }
                // Recover an already persisted queue as soon as the consumer starts.
                wakeups.send(Unit)
                for (ignored in wakeups) {
                    // P5p.5a（ADR-0068 v1.13）：排空层兜底——单条操作边界之外的一切异常
                    // （restoreBlockedServers、读队列、网络门读取等）不得杀死消费循环。
                    try {
                        drainIfOnline(
                            onBeforeDrain = {
                                if (!deferredRetriesRescheduled) {
                                    rescheduleDeferredRetries()
                                    deferredRetriesRescheduled = true
                                    deferredRetryRecoveryAttempts = 0L
                                    deferredRetryRecoveryJob?.cancel()
                                    deferredRetryRecoveryJob = null
                                }
                            },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        executor.logDrainFailed(e)
                        if (!deferredRetriesRescheduled) {
                            scheduleDeferredRetryRecovery()
                        }
                    }
                }
            }
        }.also { worker = it }
    }

    fun stop() {
        worker?.cancel()
        worker = null
        stopConfirmations.failAllStopWaiters(
            error = DomainError.ExternalFailure("PendingOperationSynchronizer stopped."),
            markClosed = false,
        )
    }

    /**
     * Registers an explicit confirmation-wait intent for a queued [PendingOperationKind.ReportStop]
     * (natural completion under Option A) BEFORE the synchronizer is woken so an early-arrival
     * outcome is retained strictly for this awaited stop until consumed or cancelled.
     */
    fun registerExpectedStopConfirmation(operationId: Long, serverId: String, userId: String) {
        stopConfirmations.registerExpectedStopConfirmation(operationId, serverId, userId)
    }

    /**
     * Releases any pending wait intent and unconsumed early-arrival outcome for [operationId]
     * when the caller decides not to wait (e.g. closed/replaced before [awaitStopConfirmation])
     * or finishes awaiting confirmation.
     */
    fun cancelExpectedStopConfirmation(operationId: Long) {
        stopConfirmations.cancelExpectedStopConfirmation(operationId)
    }

    internal fun completedStopOutcomeCountForTest(): Int =
        stopConfirmations.completedStopOutcomeCountForTest()

    internal fun awaitedStopIntentCountForTest(): Int =
        stopConfirmations.awaitedStopIntentCountForTest()

    internal fun activeStopWaiterCountForTest(): Int =
        stopConfirmations.activeStopWaiterCountForTest()

    /**
     * Waits for the server confirmation outcome of one specific queued [PendingOperationKind.ReportStop],
     * bound to `(operationId, serverId, userId, clientPlaybackSessionId)`.
     *
     * Never waits across retry backoff (of either this row or an earlier row in the same bucket)
     * or offline recovery: returns [DomainResult.Failure] immediately when offline, scope-blocked,
     * failed, cancelled/cleared/superseded/missing, closed, or upon entering retry.
     * Handles the race where the synchronizer finishes the operation before this waiter registers.
     */
    suspend fun awaitStopConfirmation(key: StopConfirmationKey): DomainResult<Unit> =
        stopConfirmations.awaitStopConfirmation(key)

    fun isBlocked(serverId: ServerId): Boolean = authBlocks.isBlocked(serverId)

    /** Called only after login/session restoration has durably committed token and server records. */
    suspend fun onSessionUpdated(serverId: ServerId) {
        if (authBlocks.onSessionUpdated(serverId)) {
            wakeups.trySend(Unit)
        }
    }

    /**
     * Called after ordinary logout has durably cleared local credentials for [serverId].
     * Preserves queued rows in SQLite (unlike [discardServer]), advances session generation,
     * marks the server as logged out, and immediately revokes active stop confirmation waiters
     * and awaited intents so late HTTP responses cannot confirm auto-next or emit reconciliation.
     */
    suspend fun onSessionCleared(serverId: ServerId) {
        authBlocks.onSessionCleared(serverId)
    }

    /**
     * 删除服务器的唯一队列入口：丢弃该服务器所有用户的待同步行，并清除内存阻塞键与对外阻塞集。
     * 先推进会话代际：删除前已发出、删除后才返回的 401 或缺会话判定都会走「代际已变」分支，
     * 只对已不存在的行做无效 Retry，不能把已删除的服务器重新加入阻塞集。
     */
    suspend fun discardServer(serverId: ServerId) {
        authBlocks.discardServer(serverId)
    }

    /** Deterministic entry point for tests and callers that already own a scope. */
    suspend fun drainOnce() {
        if (worker == null) {
            authBlocks.restoreBlockedServers()
        }
        drainIfOnline()
    }

    private suspend fun drainIfOnline(onBeforeDrain: (suspend () -> Unit)? = null) {
        // P5p.5a（ADR-0068 v1.13）：每次排空前重置上一轮遗留的 InFlight 行。单消费者下
        // （只有本循环与 drainOnce 顺序调用），InFlight 行只可能是上一轮 commit 失败或进程
        // 中断留下的，重置为 Pending 后本次排空即重发；不为此加轮询或定时器。
        authBlocks.ensureBlockedServersRestored()
        store.recoverInFlight()
        onBeforeDrain?.invoke()
        authBlocks.refreshBlockedServers()
        val networkState = networkMonitor.currentState
        if (networkState.isOnline) {
            drainReadyBuckets()
            return
        }
        val pending = store.pendingOperations()
        pending.forEach { operation ->
            if (operation.kind == PendingOperationKind.ReportStop) {
                stopConfirmations.publishStopOutcome(
                    operation,
                    StopConfirmationOutcome.NotConfirmed(
                        DomainError.NetworkFailure("NetworkMonitor reported offline before the stop report was sent."),
                    ),
                )
            }
            if (logger != null) {
                executor.logOffline(operation, networkState.isOnline)
            }
        }
    }

    private suspend fun drainReadyBuckets() {
        val operations = store.pendingOperations()
        operations.filter { authBlocks.isScopeBlocked(it.serverId, it.userId) }.forEach { operation ->
            val detail = operation.lastErrorDetail
                ?: "Server authentication is blocked until its session is updated."
            if (operation.kind == PendingOperationKind.ReportStop) {
                stopConfirmations.publishStopOutcome(
                    operation,
                    StopConfirmationOutcome.NotConfirmed(DomainError.Unauthorized(detail)),
                )
            }
            executor.logBlocked(
                operation = operation,
                status = LogContext.PENDING_OPERATION_STATUS_BLOCKED,
                errorKind = operation.lastErrorKind ?: SYNC_BLOCKED_ERROR_KIND,
                errorDetail = detail,
            )
        }
        val buckets = operations
            .asSequence()
            .filterNot { authBlocks.isScopeBlocked(it.serverId, it.userId) }
            .map { Bucket(it.serverId, it.userId, it.entityId) }
            .distinct()
            .toList()
        coroutineScope {
            buckets.forEach { bucket ->
                launch {
                    bucketDrainSemaphore.withPermit {
                        try {
                            store.drainBucketClaimed(bucket.serverId, bucket.userId, bucket.entityId, executor::process)
                        } catch (e: PendingOperationCommitException) {
                            // P5p.5a（ADR-0068 v1.13）：单条操作落库失败——异常已中断该桶的循环
                            // （停桶，与 Retry 停桶同形态，不改 FIFO）；其它桶继续。行保持 InFlight，
                            // 下一次唤醒经 recoverInFlight 重置后重发（HTTP 幂等）。
                            val commitError = DomainError.StorageFailure(
                                e.cause?.message ?: e.message ?: "Queued operation commit failed.",
                            )
                            if (e.operation.kind == PendingOperationKind.ReportStop) {
                                stopConfirmations.publishStopOutcome(
                                    e.operation,
                                    StopConfirmationOutcome.NotConfirmed(commitError),
                                )
                            }
                            // An earlier operation's commit failure also stops this bucket; fail any
                            // queued ReportStop in the same bucket so natural completion does not hang.
                            store.pendingByBucket(bucket.serverId, bucket.userId, bucket.entityId)
                                .filter { it.kind == PendingOperationKind.ReportStop }
                                .forEach { stopOp ->
                                    stopConfirmations.publishStopOutcome(
                                        stopOp,
                                        StopConfirmationOutcome.NotConfirmed(commitError),
                                    )
                                }
                            executor.logCommitFailed(e.operation, e.cause ?: e)
                        } finally {
                            bucketDrainSignals.tryEmit(Unit)
                        }
                    }
                }
            }
        }
    }

    private fun scheduleRetry(delayDuration: Duration) {
        scope.launch {
            backoffDelay(delayDuration)
            wakeups.send(Unit)
        }
    }

    /**
     * 进程重启后恢复被丢弃的内存退避唤醒（P5o.5b，ADR-0069 §4.8.5b）：行里的
     * next_attempt_at 是上次 Retry 持久化的准确时刻，按剩余时长重新排 scheduleRetry。
     * 已到期的行不排（启动那一发 wakeup 会直接排空它们）；同一时刻只排一次（distinct），
     * 避免同桶多行起多个协程。时长完全来自持久化行，不是新阈值。
     */
    private suspend fun rescheduleDeferredRetries() {
        val now = clock()
        store.pendingOperations()
            .mapNotNull { it.nextAttemptAtEpochMs }
            .filter { it > now }
            .distinct()
            .forEach { scheduleRetry((it - now).milliseconds) }
    }

    private suspend inline fun runStartupRecoveryStep(stepName: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            executor.logStartupRecoveryFailed(stepName, e)
        }
    }

    private data class Bucket(
        val serverId: String,
        val userId: String,
        val entityId: String,
    )
}

/** Exact correlation key binding a natural-completion confirmation waiter to one queued ReportStop. */
data class StopConfirmationKey(
    val operationId: Long,
    val serverId: String,
    val userId: String,
    val clientPlaybackSessionId: String?,
)

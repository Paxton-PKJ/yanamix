package me.paxton.yanamix.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.data.ownedChildScope
import me.paxton.yanamix.data.media.readStoredSession
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.server.ServerRecordStore
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.SyncErrorKind
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.retry.RetryBackoffSpec
import me.paxton.yanamix.domain.retry.isTransientHttpStatus
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.logging.withPageScope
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

    fun close() {
        scope.cancel()
        wakeups.close()
        failAllStopWaiters(
            error = DomainError.ExternalFailure("PendingOperationSynchronizer closed."),
            markClosed = true,
        )
    }

    private val wakeups = Channel<Unit>(Channel.UNLIMITED)
    private var worker: Job? = null
    private var blockedServersRestored = false
    // Lock-free atomic state for stop confirmation waiters, early-arrival outcomes, and
    // unawaited manual stop operation IDs. Using MutableStateFlow avoids tryLock() failure
    // branches in non-suspending stop()/close() and lets store.completeStop's onCommitted hook
    // publish Confirmed before store.writeMutex is released.
    private val stopConfirmationState = MutableStateFlow(StopConfirmationState())
    private val bucketDrainSignals = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * 阻塞状态的唯一临界区：会话代际判定 + 阻塞键写入（[block]）与代际推进 + 清除（[onSessionUpdated]、
     * [discardServer]）必须互斥，否则「判定代际未变 → 对方推进并清除 → 写入旧阻塞」的交错会让旧会话的
     * 迟到 401 重新阻塞新会话。锁内同时提交 SQL 标记，避免登录清除后排空循环又补写旧标记。
     * 只做内存与本地存储操作，按 blockStateMutex → store.writeMutex 获取，store 不反向取锁。
     */
    private val blockStateMutex = Mutex()
    private val blockedScopes = MutableStateFlow<Set<BlockedScope>>(emptySet())
    private val _blockedServers = MutableStateFlow<Set<String>>(emptySet())
    private val sessionGenerations = MutableStateFlow<Map<String, Long>>(emptyMap())

    /**
     * Servers whose **current** login (or missing login) is blocked by authentication, i.e. a blocked
     * scope whose user is the server's stored session user, or any blocked scope while no session is
     * stored. Residual rows of another user stay blocked in their own scope without blocking the
     * currently logged-in user's actions, badge, or sync-center group.
     */
    val blockedServers: StateFlow<Set<String>> = _blockedServers.asStateFlow()

    companion object {
        /**
         * Default concurrent bucket drain limit, matching OkHttp's standard
         * `Dispatcher.maxRequestsPerHost` baseline while keeping UI/image HTTP
         * dispatcher concurrency unbounded.
         */
        const val DEFAULT_MAX_CONCURRENT_BUCKET_DRAINS: Int = 5

        private const val blockedErrorKind = "Blocked"
        private const val logTag = "PendingOperationSynchronizer"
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
                    logDeferredRetryRecoveryScheduled(delayDuration, deferredRetryRecoveryAttempts)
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
                runStartupRecoveryStep("restoreBlockedServers") { restoreBlockedServers() }
                runStartupRecoveryStep("rescheduleDeferredRetries") {
                    rescheduleDeferredRetries()
                    deferredRetriesRescheduled = true
                }
                launch {
                    store.enqueueEvents.collect { wakeups.send(Unit) }
                }
                launch {
                    store.stateChanges.collect {
                        if (blockedScopes.value.isNotEmpty()) {
                            try {
                                refreshBlockedServers()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                logDrainFailed(e)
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
                                logDrainFailed(e)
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
                        logDrainFailed(e)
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
        failAllStopWaiters(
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
        stopConfirmationState.update { state ->
            if (state.closed) {
                state
            } else {
                val activeAuth = state.activeAuthByServer[serverId]
                val authMismatch = when (activeAuth) {
                    null -> false
                    is ServerAuthIdentity.Authenticated -> activeAuth.userId != userId
                    ServerAuthIdentity.LoggedOut -> true
                }
                if (authMismatch) {
                    state.copy(
                        revokedOperationIds = state.revokedOperationIds + (operationId to BlockedScope(serverId, userId)),
                    )
                } else {
                    state.copy(
                        awaitedOperations = state.awaitedOperations + (operationId to AwaitedStopScope(serverId, userId)),
                    )
                }
            }
        }
    }

    /**
     * Releases any pending wait intent and unconsumed early-arrival outcome for [operationId]
     * when the caller decides not to wait (e.g. closed/replaced before [awaitStopConfirmation])
     * or finishes awaiting confirmation.
     */
    fun cancelExpectedStopConfirmation(operationId: Long) {
        stopConfirmationState.update { state ->
            if (operationId !in state.awaitedOperations && operationId !in state.completedOutcomes) {
                state
            } else {
                state.copy(
                    awaitedOperations = state.awaitedOperations - operationId,
                    completedOutcomes = state.completedOutcomes - operationId,
                )
            }
        }
    }

    internal fun completedStopOutcomeCountForTest(): Int =
        stopConfirmationState.value.completedOutcomes.size

    internal fun awaitedStopIntentCountForTest(): Int =
        stopConfirmationState.value.awaitedOperations.size

    internal fun activeStopWaiterCountForTest(): Int =
        stopConfirmationState.value.waiters.values.sumOf { it.size }

    /**
     * Waits for the server confirmation outcome of one specific queued [PendingOperationKind.ReportStop],
     * bound to `(operationId, serverId, userId, clientPlaybackSessionId)`.
     *
     * Never waits across retry backoff (of either this row or an earlier row in the same bucket)
     * or offline recovery: returns [DomainResult.Failure] immediately when offline, scope-blocked,
     * failed, cancelled/cleared/superseded/missing, closed, or upon entering retry.
     * Handles the race where the synchronizer finishes the operation before this waiter registers.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun awaitStopConfirmation(key: StopConfirmationKey): DomainResult<Unit> {
        val deferred = CompletableDeferred<StopConfirmationOutcome>()
        val waiter = StopConfirmationWaiter(key, deferred)
        var immediateOutcome: StopConfirmationOutcome? = null
        stopConfirmationState.update { state ->
            if (state.closed) {
                immediateOutcome = StopConfirmationOutcome.NotConfirmed(
                    DomainError.ExternalFailure("PendingOperationSynchronizer closed."),
                )
                state
            } else {
                val isRevoked = key.operationId in state.revokedOperationIds
                val activeAuth = state.activeAuthByServer[key.serverId]
                val activeAuthMismatch = when (activeAuth) {
                    null -> false
                    is ServerAuthIdentity.Authenticated -> activeAuth.userId != key.userId
                    ServerAuthIdentity.LoggedOut -> true
                }
                if (isRevoked || activeAuthMismatch) {
                    immediateOutcome = StopConfirmationOutcome.NotConfirmed(
                        DomainError.Unauthorized(
                            if (activeAuth == ServerAuthIdentity.LoggedOut) {
                                "Server session was logged out; old stop confirmation cannot be awaited."
                            } else {
                                "Server session switched away from this account; old stop confirmation cannot be awaited."
                            },
                        ),
                    )
                    state.copy(
                        completedOutcomes = state.completedOutcomes - key.operationId,
                        awaitedOperations = state.awaitedOperations - key.operationId,
                    )
                } else {
                    val recorded = state.completedOutcomes[key.operationId]
                    if (recorded != null && recorded.matches(key)) {
                        immediateOutcome = recorded.outcome
                        // Explicit release on consumption: early-arrival outcome and wait intent are consumed once.
                        state.copy(
                            completedOutcomes = state.completedOutcomes - key.operationId,
                            awaitedOperations = state.awaitedOperations - key.operationId,
                        )
                    } else {
                        immediateOutcome = null
                        val updatedList = (state.waiters[key.operationId] ?: emptyList()) + waiter
                        state.copy(waiters = state.waiters + (key.operationId to updatedList))
                    }
                }
            }
        }
        immediateOutcome?.let { return it.toDomainResult() }

        try {
            return coroutineScope {
                val evaluationMutex = Mutex()
                suspend fun evaluateCurrentState(): StopConfirmationOutcome? = evaluationMutex.withLock {
                    if (deferred.isCompleted) return@withLock deferred.getCompleted()
                    if (stopConfirmationState.value.closed) {
                        return@withLock StopConfirmationOutcome.NotConfirmed(
                            DomainError.ExternalFailure("PendingOperationSynchronizer closed."),
                        )
                    }
                    if (!networkMonitor.currentState.isOnline) {
                        return@withLock StopConfirmationOutcome.NotConfirmed(
                            DomainError.NetworkFailure("Network is offline; stop report cannot be confirmed now."),
                        )
                    }
                    if (isScopeBlocked(key.serverId, key.userId)) {
                        return@withLock StopConfirmationOutcome.NotConfirmed(
                            DomainError.Unauthorized(
                                "Server authentication is blocked until its session is updated.",
                            ),
                        )
                    }
                    val row = store.operationById(key.operationId)
                    if (row == null) {
                        if (deferred.isCompleted) return@withLock deferred.getCompleted()
                        val recordedAfterCheck = consumeRecordedOutcome(key)
                        return@withLock recordedAfterCheck ?: StopConfirmationOutcome.NotConfirmed(
                            DomainError.ExternalFailure("Queued stop operation is no longer active."),
                        )
                    }
                    when (row.state) {
                        PendingOperationState.Failed -> {
                            return@withLock StopConfirmationOutcome.NotConfirmed(
                                DomainError.ExternalFailure(
                                    row.lastErrorDetail ?: "Queued stop operation failed.",
                                ),
                            )
                        }
                        PendingOperationState.Pending -> {
                            if (row.lastErrorKind == blockedErrorKind) {
                                return@withLock StopConfirmationOutcome.NotConfirmed(
                                    DomainError.Unauthorized(
                                        row.lastErrorDetail
                                            ?: "Server authentication is blocked until its session is updated.",
                                    ),
                                )
                            }
                            val now = clock()
                            val nextAttemptAtEpochMs = row.nextAttemptAtEpochMs
                            if (nextAttemptAtEpochMs != null && nextAttemptAtEpochMs > now) {
                                return@withLock StopConfirmationOutcome.NotConfirmed(
                                    DomainError.NetworkFailure(
                                        row.lastErrorDetail ?: "Queued stop operation entered retry backoff.",
                                    ),
                                )
                            }
                            // FIFO bucket head check: if an earlier Pending operation in the same
                            // bucket is in retry backoff or blocked, drainBucket will exit early
                            // without reaching this ReportStop, so fail immediately instead of hanging.
                            val bucketPending = store.pendingByBucket(row.serverId, row.userId, row.entityId)
                            val blockingPredecessor = bucketPending.firstOrNull { op ->
                                val opNextAttemptAtEpochMs = op.nextAttemptAtEpochMs
                                op.id < row.id && (
                                    op.lastErrorKind == blockedErrorKind ||
                                        (opNextAttemptAtEpochMs != null && opNextAttemptAtEpochMs > now)
                                    )
                            }
                            if (blockingPredecessor != null) {
                                return@withLock if (blockingPredecessor.lastErrorKind == blockedErrorKind) {
                                    StopConfirmationOutcome.NotConfirmed(
                                        DomainError.Unauthorized(
                                            blockingPredecessor.lastErrorDetail
                                                ?: "Earlier queued operation in bucket is blocked on authentication.",
                                        ),
                                    )
                                } else {
                                    StopConfirmationOutcome.NotConfirmed(
                                        DomainError.NetworkFailure(
                                            blockingPredecessor.lastErrorDetail
                                                ?: "Earlier queued operation in bucket is in retry backoff.",
                                        ),
                                    )
                                }
                            }
                        }
                        PendingOperationState.InFlight -> Unit
                    }
                    null
                }

                // Subscribe synchronously (UNDISPATCHED) before the initial check so no store,
                // network, block, or bucket-drain transition between check and await can be missed.
                val observerJobs = listOf(
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        store.stateChanges.collect {
                            evaluateCurrentState()?.let { deferred.complete(it) }
                        }
                    },
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        networkMonitor.state.collect { state ->
                            if (!state.isOnline) {
                                evaluateCurrentState()?.let { deferred.complete(it) }
                            }
                        }
                    },
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        blockedScopes.collect { scopes ->
                            if (BlockedScope(key.serverId, key.userId) in scopes) {
                                evaluateCurrentState()?.let { deferred.complete(it) }
                            }
                        }
                    },
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        bucketDrainSignals.collect {
                            evaluateCurrentState()?.let { deferred.complete(it) }
                        }
                    },
                )
                try {
                    evaluateCurrentState()?.let { deferred.complete(it) }
                    deferred.await().toDomainResult()
                } finally {
                    observerJobs.forEach { it.cancel() }
                }
            }
        } finally {
            stopConfirmationState.update { state ->
                val list = state.waiters[key.operationId]
                val updatedWaiters = if (list == null) {
                    state.waiters
                } else {
                    val remaining = list.filterNot { it === waiter }
                    if (remaining.isEmpty()) {
                        state.waiters - key.operationId
                    } else {
                        state.waiters + (key.operationId to remaining)
                    }
                }
                // Once this waiter exits (confirmed, offline, backoff, switched, cancelled, etc.),
                // release the wait intent and any unconsumed early outcome so a later background
                // replay never re-caches an orphan outcome in completedOutcomes.
                val stillHasWaiters = updatedWaiters.containsKey(key.operationId)
                state.copy(
                    waiters = updatedWaiters,
                    completedOutcomes = if (stillHasWaiters) state.completedOutcomes else state.completedOutcomes - key.operationId,
                    awaitedOperations = if (stillHasWaiters) state.awaitedOperations else state.awaitedOperations - key.operationId,
                )
            }
        }
    }

    fun isBlocked(serverId: ServerId): Boolean = serverId.value in _blockedServers.value

    private fun isScopeBlocked(serverId: String, userId: String): Boolean =
        BlockedScope(serverId, userId) in blockedScopes.value

    /** Called only after login/session restoration has durably committed token and server records. */
    suspend fun onSessionUpdated(serverId: ServerId) {
        var retried = false
        var shouldWake = false
        while (true) {
            val observedGeneration = sessionGenerations.value[serverId.value] ?: 0L
            val activeUserId = readStoredSession(serverId, settingsStore, tokenStore)?.user?.id?.value
            val identity = activeUserId?.let { ServerAuthIdentity.Authenticated(it) }
                ?: ServerAuthIdentity.LoggedOut
            val committed = blockStateMutex.withLock {
                val currentGeneration = sessionGenerations.value[serverId.value] ?: 0L
                if (currentGeneration != observedGeneration) {
                    false
                } else if (retried && stopConfirmationState.value.activeAuthByServer[serverId.value] == identity) {
                    // A newer auth transition already published this exact current storage identity;
                    // do not spuriously advance generation or overwrite/revoke the newer account.
                    shouldWake = false
                    true
                } else {
                    // Advance inside the block critical section so an old-session 401 already in flight cannot
                    // re-block a newly authenticated server after this callback returns. Every user scope of the
                    // server is cleared: another user's residual rows re-block only their own scope on next drain.
                    advanceSessionGeneration(serverId.value)
                    // Revoke old-account stop confirmation waiters & awaited intents BEFORE acquiring
                    // store.writeMutex in clearBlockedByServer so an in-flight completeStop commit sees
                    // the auth switch immediately and never publishes a stale Confirmed outcome.
                    revokeStopConfirmationsForAuthChange(
                        serverId = serverId.value,
                        newIdentity = identity,
                        error = DomainError.Unauthorized(
                            if (activeUserId == null) {
                                "Server session was cleared; old stop cannot confirm auto-next."
                            } else {
                                "Server session switched to a different account; old account stop cannot confirm auto-next."
                            },
                        ),
                    )
                    if (activeUserId != null) {
                        store.clearBlockedByServer(serverId.value)
                        blockedScopes.update { scopes -> scopes.filterNot { it.serverId == serverId.value }.toSet() }
                        _blockedServers.update { it - serverId.value }
                        shouldWake = true
                    } else {
                        shouldWake = false
                    }
                    true
                }
            }
            if (committed) break
            retried = true
        }
        if (shouldWake) {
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
        var retried = false
        while (true) {
            val observedGeneration = sessionGenerations.value[serverId.value] ?: 0L
            val activeUserId = readStoredSession(serverId, settingsStore, tokenStore)?.user?.id?.value
            val identity = activeUserId?.let { ServerAuthIdentity.Authenticated(it) }
                ?: ServerAuthIdentity.LoggedOut
            val committed = blockStateMutex.withLock {
                val currentGeneration = sessionGenerations.value[serverId.value] ?: 0L
                if (currentGeneration != observedGeneration) {
                    false
                } else if (retried && stopConfirmationState.value.activeAuthByServer[serverId.value] == identity) {
                    true
                } else {
                    advanceSessionGeneration(serverId.value)
                    revokeStopConfirmationsForAuthChange(
                        serverId = serverId.value,
                        newIdentity = identity,
                        error = DomainError.Unauthorized(
                            if (activeUserId == null) {
                                "Server session was logged out; old stop cannot confirm auto-next."
                            } else {
                                "Server session switched to a different account; old account stop cannot confirm auto-next."
                            },
                        ),
                    )
                    true
                }
            }
            if (committed) break
            retried = true
        }
    }

    /**
     * 删除服务器的唯一队列入口：丢弃该服务器所有用户的待同步行，并清除内存阻塞键与对外阻塞集。
     * 先推进会话代际：删除前已发出、删除后才返回的 401 或缺会话判定都会走「代际已变」分支，
     * 只对已不存在的行做无效 Retry，不能把已删除的服务器重新加入阻塞集。
     */
    suspend fun discardServer(serverId: ServerId) {
        blockStateMutex.withLock {
            advanceSessionGeneration(serverId.value)
            store.deleteByServer(serverId.value)
            blockedScopes.update { scopes -> scopes.filterNot { it.serverId == serverId.value }.toSet() }
            _blockedServers.update { it - serverId.value }
        }
        failStopWaitersForServer(
            serverId = serverId.value,
            error = DomainError.ExternalFailure("Server ${serverId.value} was discarded."),
        )
    }

    private fun advanceSessionGeneration(serverId: String) {
        sessionGenerations.update { generations ->
            generations + (serverId to ((generations[serverId] ?: 0L) + 1L))
        }
    }

    /** Deterministic entry point for tests and callers that already own a scope. */
    suspend fun drainOnce() {
        if (worker == null) {
            restoreBlockedServers()
        }
        drainIfOnline()
    }

    private suspend fun drainIfOnline(onBeforeDrain: (suspend () -> Unit)? = null) {
        // P5p.5a（ADR-0068 v1.13）：每次排空前重置上一轮遗留的 InFlight 行。单消费者下
        // （只有本循环与 drainOnce 顺序调用），InFlight 行只可能是上一轮 commit 失败或进程
        // 中断留下的，重置为 Pending 后本次排空即重发；不为此加轮询或定时器。
        if (!blockedServersRestored) {
            restoreBlockedServers()
        }
        store.recoverInFlight()
        onBeforeDrain?.invoke()
        refreshBlockedServers()
        val networkState = networkMonitor.currentState
        if (networkState.isOnline) {
            drainReadyBuckets()
            return
        }
        val pending = store.pendingOperations()
        pending.forEach { operation ->
            if (operation.kind == PendingOperationKind.ReportStop) {
                publishStopOutcome(
                    operation,
                    StopConfirmationOutcome.NotConfirmed(
                        DomainError.NetworkFailure("NetworkMonitor reported offline before the stop report was sent."),
                    ),
                )
            }
            if (logger != null) {
                logOffline(operation, networkState.isOnline)
            }
        }
    }

    private suspend fun drainReadyBuckets() {
        val operations = store.pendingOperations()
        operations.filter { isScopeBlocked(it.serverId, it.userId) }.forEach { operation ->
            val detail = operation.lastErrorDetail
                ?: "Server authentication is blocked until its session is updated."
            if (operation.kind == PendingOperationKind.ReportStop) {
                publishStopOutcome(
                    operation,
                    StopConfirmationOutcome.NotConfirmed(DomainError.Unauthorized(detail)),
                )
            }
            logBlocked(
                operation = operation,
                status = LogContext.PENDING_OPERATION_STATUS_BLOCKED,
                errorKind = operation.lastErrorKind ?: blockedErrorKind,
                errorDetail = detail,
            )
        }
        val buckets = operations
            .asSequence()
            .filterNot { isScopeBlocked(it.serverId, it.userId) }
            .map { Bucket(it.serverId, it.userId, it.entityId) }
            .distinct()
            .toList()
        coroutineScope {
            buckets.forEach { bucket ->
                launch {
                    bucketDrainSemaphore.withPermit {
                        try {
                            store.drainBucketClaimed(bucket.serverId, bucket.userId, bucket.entityId, ::process)
                        } catch (e: PendingOperationCommitException) {
                            // P5p.5a（ADR-0068 v1.13）：单条操作落库失败——异常已中断该桶的循环
                            // （停桶，与 Retry 停桶同形态，不改 FIFO）；其它桶继续。行保持 InFlight，
                            // 下一次唤醒经 recoverInFlight 重置后重发（HTTP 幂等）。
                            val commitError = DomainError.StorageFailure(
                                e.cause?.message ?: e.message ?: "Queued operation commit failed.",
                            )
                            if (e.operation.kind == PendingOperationKind.ReportStop) {
                                publishStopOutcome(
                                    e.operation,
                                    StopConfirmationOutcome.NotConfirmed(commitError),
                                )
                            }
                            // An earlier operation's commit failure also stops this bucket; fail any
                            // queued ReportStop in the same bucket so natural completion does not hang.
                            store.pendingByBucket(bucket.serverId, bucket.userId, bucket.entityId)
                                .filter { it.kind == PendingOperationKind.ReportStop }
                                .forEach { stopOp ->
                                    publishStopOutcome(
                                        stopOp,
                                        StopConfirmationOutcome.NotConfirmed(commitError),
                                    )
                                }
                            logCommitFailed(e.operation, e.cause ?: e)
                        } finally {
                            bucketDrainSignals.tryEmit(Unit)
                        }
                    }
                }
            }
        }
    }

    private suspend fun process(
        claimed: PendingOperationStore.ClaimedPendingOperation,
    ): PendingOperationDisposition {
        val operation = claimed.record
        if (!store.isDeletionEpochCurrent(operation.serverId, claimed.deletionEpoch)) {
            return abandonDiscardedOperation(operation)
        }
        val existingBlock = blockStateMutex.withLock {
            if (!store.isDeletionEpochCurrent(operation.serverId, claimed.deletionEpoch)) {
                return@withLock null
            }
            if (!isScopeBlocked(operation.serverId, operation.userId)) return@withLock null
            persistBlock(
                operation,
                "Server authentication is blocked until its session is updated.",
                operation.responseReceivedAtEpochMs,
            )
        }
        if (!store.isDeletionEpochCurrent(operation.serverId, claimed.deletionEpoch)) {
            return abandonDiscardedOperation(operation)
        }
        if (existingBlock != null) {
            if (operation.kind == PendingOperationKind.ReportStop) {
                publishStopOutcome(
                    operation,
                    StopConfirmationOutcome.NotConfirmed(
                        DomainError.Unauthorized(
                            existingBlock.errorDetail
                                ?: "Server authentication is blocked until its session is updated.",
                        ),
                    ),
                )
            }
            logBlocked(operation, LogContext.PENDING_OPERATION_STATUS_BLOCKED, existingBlock.errorKind, existingBlock.errorDetail)
            return existingBlock
        }
        if (!networkMonitor.currentState.isOnline) {
            if (operation.kind == PendingOperationKind.ReportStop) {
                publishStopOutcome(
                    operation,
                    StopConfirmationOutcome.NotConfirmed(
                        DomainError.NetworkFailure("NetworkMonitor reported offline before the request was sent."),
                    ),
                )
            }
            logOffline(operation, networkMonitor.currentState.isOnline)
            return PendingOperationDisposition.Retry(
                nextAttemptAtEpochMs = clock(),
                errorKind = SyncErrorKind.Offline.wireName,
                errorDetail = "NetworkMonitor reported offline before the request was sent.",
            )
        }

        val cleanupEpochBefore = RealServerRepository.serverCleanupActivityEpoch(operation.serverId)
        if (RealServerRepository.isServerCleanupActive(operation.serverId)) {
            return deferDuringActiveServerCleanup()
        }

        // 先于读会话捕获代际：读会话期间发生的登录 / 删除服务器会推进代际，使下方缺会话 / 用户不符的判定
        // 失效为一次立即重读，而不是用过时的读取结果写入阻塞键。
        val sessionGeneration = sessionGenerations.value[operation.serverId] ?: 0L
        val session = readStoredSession(operation.serverId.toServerId(), settingsStore, tokenStore)
        // 复核取行时的删除代际：若取行后到读会话前或读会话中发生了服务器删除（即使同 URL/同用户重建），
        // 该内存操作已丧失发送资格，不得借用新凭据发出。
        if (!store.isDeletionEpochCurrent(operation.serverId, claimed.deletionEpoch)) {
            return abandonDiscardedOperation(operation)
        }
        if (session == null) {
            if (RealServerRepository.isServerCleanupActive(operation.serverId) ||
                RealServerRepository.serverCleanupActivityEpoch(operation.serverId) != cleanupEpochBefore
            ) {
                return deferDuringActiveServerCleanup()
            }
            val disposition = block(
                operation,
                "No authenticated session is available for the queued operation.",
                storedSessionUserId = null,
                expectedSessionGeneration = sessionGeneration,
                status = LogContext.PENDING_OPERATION_STATUS_SESSION_MISSING,
            )
            if (operation.kind == PendingOperationKind.ReportStop && disposition is PendingOperationDisposition.Blocked) {
                publishStopOutcome(
                    operation,
                    StopConfirmationOutcome.NotConfirmed(
                        DomainError.Unauthorized(disposition.errorDetail ?: "No authenticated session available."),
                    ),
                )
            }
            return disposition
        }
        if (session.user.id.value != operation.userId) {
            val disposition = block(
                operation,
                "Queued operation user does not match the restored session.",
                storedSessionUserId = session.user.id.value,
                expectedSessionGeneration = sessionGeneration,
                status = LogContext.PENDING_OPERATION_STATUS_SESSION_USER_MISMATCH,
            )
            if (operation.kind == PendingOperationKind.ReportStop && disposition is PendingOperationDisposition.Blocked) {
                publishStopOutcome(
                    operation,
                    StopConfirmationOutcome.NotConfirmed(
                        DomainError.Unauthorized(
                            disposition.errorDetail ?: "Queued operation user does not match the restored session.",
                        ),
                    ),
                )
            }
            return disposition
        }

        // 上方的四条提前返回（blocked / offline / session_missing / session_user_mismatch）刻意留在下方
        // 作用域之外：它们各自只产生一条日志、不发起任何 HTTP 请求，包 trace 只会生成一个仅含单条子项的
        // 可展开节点——散日志素行才是「一条独立日志」的正确形态（ADR-0048 决策 27d）。同理，桶层的
        // logCommitFailed 与循环层的 logDrainFailed 也不在此作用域内：它们是桶级 / 循环级事件，不属单次发送。
        //
        // 下方发送这一段必须聚为一个操作节点并标出来源：
        // - withNewTrace：开始发送 → 数据源业务日志 → HTTP 收发 → 发送结果同 trace。此前整条补发路径没有
        //   trace 作用域，实测一次收藏补发在查看器里裂成 4 个互不相干的顶层条目（入队素行 / 开始发送素行 /
        //   数据源+HTTP 另成一个节点 / 发送结果素行）。它是「有则复用、无则新建」，故外层若已有 trace
        //   （上层编排或测试）不会被切断，下游 TracingMediaDatasource 也复用本 trace 而非另开节点。
        // - withPageScope：归属标为后台同步。此前该字段为 null，标签退回业务域——与「从收藏页发起」
        //   显示完全一样，用户无从区分「我刚点的」与「它自己在跑」（见 [LogEntry.PAGE_SCOPE_SYNC]）。
        // 嵌套顺序为「来源在外、trace 在内」：来源是整段发送的属性，trace 是段内单次发送的追踪单元。
        return withPageScope(LogEntry.PAGE_SCOPE_SYNC) {
            withNewTrace {
                when (operation.kind) {
                    PendingOperationKind.SetFavorite -> processFavorite(claimed, session, sessionGeneration)
                    PendingOperationKind.SetWatched -> processWatched(claimed, session, sessionGeneration)
                    PendingOperationKind.SetProgress -> processProgress(claimed, session, sessionGeneration)
                    PendingOperationKind.ReportStop -> processStop(claimed, session, sessionGeneration)
                }
            }
        }
    }

    private fun abandonDiscardedOperation(operation: PendingOperationRecord): PendingOperationDisposition {
        if (operation.kind == PendingOperationKind.ReportStop) {
            publishStopOutcome(
                operation = operation,
                outcome = StopConfirmationOutcome.NotConfirmed(
                    DomainError.ExternalFailure("Server ${operation.serverId} was discarded."),
                ),
                terminalForOperation = true,
            )
        }
        return PendingOperationDisposition.Completed
    }

    private fun deferDuringActiveServerCleanup(): PendingOperationDisposition =
        PendingOperationDisposition.Retry(
            nextAttemptAtEpochMs = clock(),
            errorKind = "ServerCleanupInProgress",
            errorDetail = "Server deletion cleanup is in progress; deferring drain without blocking.",
            continueImmediately = false,
        )

    private suspend fun processProgress(
        claimed: PendingOperationStore.ClaimedPendingOperation,
        session: DatasourceAuthSession,
        sessionGeneration: Long,
    ): PendingOperationDisposition {
        val operation = claimed.record
        val payload = try {
            decodePendingProgressPayload(operation.payload)
        } catch (error: SerializationException) {
            return PendingOperationDisposition.Failed(
                errorKind = SyncErrorKind.Validation.wireName,
                errorDetail = "SetProgress payload is not valid JSON: ${error.message}",
                responseReceivedAtEpochMs = clock(),
            )
        }
        if (payload.positionMs == null && payload.durationMs == null && payload.lastPlayedEpochMs == null) {
            return PendingOperationDisposition.Failed(
                errorKind = SyncErrorKind.Validation.wireName,
                errorDetail = "SetProgress payload must contain at least one playback value.",
                responseReceivedAtEpochMs = clock(),
            )
        }
        val reporter = datasource.playbackReporter(session)
            ?: return PendingOperationDisposition.Failed(
                errorKind = SyncErrorKind.Unsupported.wireName,
                errorDetail = "Datasource does not support playback progress writes.",
                responseReceivedAtEpochMs = clock(),
            )
        val positionMs = payload.positionMs
            ?: return PendingOperationDisposition.Failed(
                errorKind = SyncErrorKind.Validation.wireName,
                errorDetail = "SetProgress payload is missing positionMs.",
                responseReceivedAtEpochMs = clock(),
            )
        val lastPlayedEpochMs = payload.lastPlayedEpochMs
            ?: return PendingOperationDisposition.Failed(
                errorKind = SyncErrorKind.Validation.wireName,
                errorDetail = "SetProgress payload is missing lastPlayedEpochMs.",
                responseReceivedAtEpochMs = clock(),
            )
        if (!store.isDeletionEpochCurrent(operation.serverId, claimed.deletionEpoch)) {
            return PendingOperationDisposition.Completed
        }
        logRequestStarted(operation)
        val result = try {
            reporter.reportProgress(
                PlaybackProgressReport(
                    serverId = session.serverId,
                    userId = session.user.id,
                    mediaId = me.paxton.yanamix.domain.id.MediaId(operation.entityId),
                    position = positionMs.milliseconds,
                    duration = payload.durationMs?.milliseconds,
                    isPaused = payload.isPaused,
                    playSessionId = payload.playSessionId,
                    mediaSourceId = payload.mediaSourceId,
                ),
            )
        } catch (error: CancellationException) {
            logRequestCancelled(operation, error)
            throw error
        } catch (error: Throwable) {
            val disposition = PendingOperationDisposition.Failed(
                errorKind = SyncErrorKind.StorageFailure.wireName,
                errorDetail = error.message,
                responseReceivedAtEpochMs = clock(),
            )
            logRequestFinished(operation, disposition, error.toString())
            return disposition
        }
        val responseReceivedAtEpochMs = clock()
        val disposition = when (result) {
            is DatasourceResult.Success -> {
                store.completeProgressFenced(
                    id = operation.id,
                    positionMs = positionMs,
                    durationMs = payload.durationMs,
                    lastPlayedEpochMs = lastPlayedEpochMs,
                    responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    expectedWriteEpoch = claimed.writeEpoch,
                )
                PendingOperationDisposition.Completed
            }
            is DatasourceResult.Failure -> {
                val error = result.error.toDomainError()
                if (error.isTransientSyncFailure()) {
                    val delayDuration = RetryBackoffSpec.delayFor(operation.attemptCount)
                    scheduleRetry(delayDuration)
                    PendingOperationDisposition.Retry(
                        nextAttemptAtEpochMs = responseReceivedAtEpochMs + delayDuration.inWholeMilliseconds,
                        errorKind = error.kindName(),
                        errorDetail = error.message,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                } else if (error is DomainError.Unauthorized) {
                    block(
                        operation,
                        error.message,
                        storedSessionUserId = session.user.id.value,
                        expectedSessionGeneration = sessionGeneration,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                } else {
                    PendingOperationDisposition.Failed(
                        errorKind = error.kindName(),
                        errorDetail = error.message,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                }
            }
        }
        logRequestFinished(
            operation = operation,
            disposition = disposition,
            originalErrorDetail = (result as? DatasourceResult.Failure)?.error?.toString(),
        )
        return disposition
    }

    private suspend fun processStop(
        claimed: PendingOperationStore.ClaimedPendingOperation,
        session: DatasourceAuthSession,
        sessionGeneration: Long,
    ): PendingOperationDisposition {
        val operation = claimed.record
        val payload = try {
            decodePendingStopPayload(operation.payload)
        } catch (error: SerializationException) {
            val detail = "ReportStop payload is not valid JSON: ${error.message}"
            publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(DomainError.Validation(detail)))
            return PendingOperationDisposition.Failed(
                errorKind = "Validation",
                errorDetail = detail,
                responseReceivedAtEpochMs = clock(),
            )
        }
        if (payload.positionMs == null && payload.durationMs == null && payload.lastPlayedEpochMs == null) {
            val detail = "ReportStop payload must contain at least one playback value."
            publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(DomainError.Validation(detail)))
            return PendingOperationDisposition.Failed(
                errorKind = "Validation",
                errorDetail = detail,
                responseReceivedAtEpochMs = clock(),
            )
        }
        val reporter = datasource.playbackReporter(session)
            ?: run {
                val detail = "Datasource does not support playback stop writes."
                publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(DomainError.Unsupported(detail)))
                return PendingOperationDisposition.Failed(
                    errorKind = "Unsupported",
                    errorDetail = detail,
                    responseReceivedAtEpochMs = clock(),
                )
            }
        val positionMs = payload.positionMs
            ?: run {
                val detail = "ReportStop payload is missing positionMs."
                publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(DomainError.Validation(detail)))
                return PendingOperationDisposition.Failed(
                    errorKind = "Validation",
                    errorDetail = detail,
                    responseReceivedAtEpochMs = clock(),
                )
            }
        val lastPlayedEpochMs = payload.lastPlayedEpochMs
            ?: run {
                val detail = "ReportStop payload is missing lastPlayedEpochMs."
                publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(DomainError.Validation(detail)))
                return PendingOperationDisposition.Failed(
                    errorKind = "Validation",
                    errorDetail = detail,
                    responseReceivedAtEpochMs = clock(),
                )
            }
        if (!store.isDeletionEpochCurrent(operation.serverId, claimed.deletionEpoch)) {
            return abandonDiscardedOperation(operation)
        }
        logRequestStarted(operation)
        val result = try {
            reporter.reportStop(
                PlaybackStopReport(
                    serverId = session.serverId,
                    userId = session.user.id,
                    mediaId = MediaId(operation.entityId),
                    position = positionMs.milliseconds,
                    duration = payload.durationMs?.milliseconds,
                    playSessionId = payload.playSessionId,
                    mediaSourceId = payload.mediaSourceId,
                ),
            )
        } catch (error: CancellationException) {
            logRequestCancelled(operation, error)
            throw error
        } catch (error: Throwable) {
            val disposition = PendingOperationDisposition.Failed(
                errorKind = "StorageFailure",
                errorDetail = error.message,
                responseReceivedAtEpochMs = clock(),
            )
            publishStopOutcome(
                operation,
                StopConfirmationOutcome.NotConfirmed(
                    DomainError.StorageFailure(error.message ?: "Playback stop report failed."),
                ),
            )
            logRequestFinished(operation, disposition, error.toString())
            return disposition
        }
        val responseReceivedAtEpochMs = clock()
        val disposition = when (result) {
            is DatasourceResult.Success -> {
                val postHttpSessionUser = readStoredSession(session.serverId, settingsStore, tokenStore)?.user?.id?.value
                val storedSessionStillMatches = postHttpSessionUser == operation.userId
                var published = false
                var commitDisposition = StopCommitDisposition(
                    confirmedForNavigation = false,
                    eligibleForReconciliation = false,
                )
                val completed = store.completeStopFenced(
                    id = operation.id,
                    positionMs = positionMs,
                    durationMs = payload.durationMs,
                    lastPlayedEpochMs = lastPlayedEpochMs,
                    responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    expectedWriteEpoch = claimed.writeEpoch,
                    onCommitted = {
                        published = true
                        commitDisposition = publishStopCommitOutcome(
                            operation = operation,
                            expectedSessionGeneration = sessionGeneration,
                            storedSessionStillMatches = storedSessionStillMatches,
                        )
                    },
                )
                if (completed) {
                    if (!published) {
                        commitDisposition = publishStopCommitOutcome(
                            operation = operation,
                            expectedSessionGeneration = sessionGeneration,
                            storedSessionStillMatches = storedSessionStillMatches,
                        )
                    }
                    if (commitDisposition.eligibleForReconciliation &&
                        isEligibleForCurrentAccountReconciliation(operation.serverId, operation.userId)
                    ) {
                        emitStopReconciliationEvent(session.serverId, MediaId(operation.entityId))
                    }
                } else {
                    publishStopOutcome(
                        operation = operation,
                        outcome = StopConfirmationOutcome.NotConfirmed(
                            DomainError.ExternalFailure(
                                "Queued stop operation could not be committed as confirmed.",
                            ),
                        ),
                        terminalForOperation = true,
                    )
                }
                PendingOperationDisposition.Completed
            }
            is DatasourceResult.Failure -> {
                val error = result.error.toDomainError()
                if (error.isTransientSyncFailure()) {
                    val delayDuration = RetryBackoffSpec.delayFor(operation.attemptCount)
                    scheduleRetry(delayDuration)
                    publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(error))
                    PendingOperationDisposition.Retry(
                        nextAttemptAtEpochMs = responseReceivedAtEpochMs + delayDuration.inWholeMilliseconds,
                        errorKind = error.kindName(),
                        errorDetail = error.message,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                } else if (error is DomainError.Unauthorized) {
                    val blockedDisposition = block(
                        operation,
                        error.message,
                        storedSessionUserId = session.user.id.value,
                        expectedSessionGeneration = sessionGeneration,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                    if (blockedDisposition is PendingOperationDisposition.Blocked) {
                        publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(error))
                    }
                    blockedDisposition
                } else {
                    publishStopOutcome(
                        operation = operation,
                        outcome = StopConfirmationOutcome.NotConfirmed(error),
                        terminalForOperation = true,
                    )
                    PendingOperationDisposition.Failed(
                        errorKind = error.kindName(),
                        errorDetail = error.message,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                }
            }
        }
        logRequestFinished(
            operation = operation,
            disposition = disposition,
            originalErrorDetail = (result as? DatasourceResult.Failure)?.error?.toString(),
        )
        return disposition
    }

    private suspend fun processFavorite(
        claimed: PendingOperationStore.ClaimedPendingOperation,
        session: DatasourceAuthSession,
        sessionGeneration: Long,
    ): PendingOperationDisposition {
        val operation = claimed.record
        val favorite = when (operation.payload) {
            "true" -> true
            "false" -> false
            else -> {
                return PendingOperationDisposition.Failed(
                    errorKind = SyncErrorKind.Validation.wireName,
                    errorDetail = "SetFavorite payload is not a Boolean literal.",
                    responseReceivedAtEpochMs = clock(),
                )
            }
        }
        if (!store.isDeletionEpochCurrent(operation.serverId, claimed.deletionEpoch)) {
            return PendingOperationDisposition.Completed
        }
        logRequestStarted(operation)
        val result = try {
            datasource.setFavorite(
                session = session,
                ref = me.paxton.yanamix.domain.id.MediaRef(
                    session.serverId,
                    me.paxton.yanamix.domain.id.MediaId(operation.entityId),
                ),
                favorite = favorite,
            )
        } catch (error: CancellationException) {
            logRequestCancelled(operation, error)
            throw error
        } catch (error: Throwable) {
            val disposition = PendingOperationDisposition.Failed(
                errorKind = SyncErrorKind.StorageFailure.wireName,
                errorDetail = error.message,
                responseReceivedAtEpochMs = clock(),
            )
            logRequestFinished(operation, disposition, error.toString())
            return disposition
        }
        val responseReceivedAtEpochMs = clock()
        val disposition = when (result) {
            is DatasourceResult.Success -> {
                store.completeFavoriteFenced(
                    id = operation.id,
                    favorite = favorite,
                    responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    expectedWriteEpoch = claimed.writeEpoch,
                )
                PendingOperationDisposition.Completed
            }
            is DatasourceResult.Failure -> {
                val error = result.error.toDomainError()
                if (error.isTransientSyncFailure()) {
                    val delayDuration = RetryBackoffSpec.delayFor(operation.attemptCount)
                    scheduleRetry(delayDuration)
                    PendingOperationDisposition.Retry(
                        nextAttemptAtEpochMs = responseReceivedAtEpochMs + delayDuration.inWholeMilliseconds,
                        errorKind = error.kindName(),
                        errorDetail = error.message,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                } else {
                    if (error is DomainError.Unauthorized) {
                        block(
                            operation,
                            error.message,
                            storedSessionUserId = session.user.id.value,
                            expectedSessionGeneration = sessionGeneration,
                            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        )
                    } else {
                        PendingOperationDisposition.Failed(
                            errorKind = error.kindName(),
                            errorDetail = error.message,
                            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        )
                    }
                }
            }
        }
        logRequestFinished(
            operation = operation,
            disposition = disposition,
            originalErrorDetail = (result as? DatasourceResult.Failure)?.error?.toString(),
        )
        return disposition
    }

    private suspend fun processWatched(
        claimed: PendingOperationStore.ClaimedPendingOperation,
        session: DatasourceAuthSession,
        sessionGeneration: Long,
    ): PendingOperationDisposition {
        val operation = claimed.record
        val status = when (operation.payload) {
            WatchStatus.Watched.name -> WatchStatus.Watched
            WatchStatus.Unwatched.name -> WatchStatus.Unwatched
            else -> {
                return PendingOperationDisposition.Failed(
                    errorKind = SyncErrorKind.Validation.wireName,
                    errorDetail = "SetWatched payload is not a supported WatchStatus.",
                    responseReceivedAtEpochMs = clock(),
                )
            }
        }
        val reporter = datasource.playbackReporter(session)
            ?: return PendingOperationDisposition.Failed(
                errorKind = SyncErrorKind.Unsupported.wireName,
                errorDetail = "Datasource does not support manual watched state writes.",
                responseReceivedAtEpochMs = clock(),
            )
        if (!store.isDeletionEpochCurrent(operation.serverId, claimed.deletionEpoch)) {
            return PendingOperationDisposition.Completed
        }
        logRequestStarted(operation)
        val result = try {
            reporter.reportWatchState(
                WatchStateReport(
                    serverId = session.serverId,
                    userId = session.user.id,
                    mediaId = me.paxton.yanamix.domain.id.MediaId(operation.entityId),
                    status = status,
                ),
            )
        } catch (error: CancellationException) {
            logRequestCancelled(operation, error)
            throw error
        } catch (error: Throwable) {
            val disposition = PendingOperationDisposition.Failed(
                errorKind = SyncErrorKind.StorageFailure.wireName,
                errorDetail = error.message,
                responseReceivedAtEpochMs = clock(),
            )
            logRequestFinished(operation, disposition, error.toString())
            return disposition
        }
        val responseReceivedAtEpochMs = clock()
        val disposition = when (result) {
            is DatasourceResult.Success -> {
                store.completeWatchedFenced(
                    id = operation.id,
                    status = status,
                    responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    expectedWriteEpoch = claimed.writeEpoch,
                )
                PendingOperationDisposition.Completed
            }
            is DatasourceResult.Failure -> {
                val error = result.error.toDomainError()
                if (error.isTransientSyncFailure()) {
                    val delayDuration = RetryBackoffSpec.delayFor(operation.attemptCount)
                    scheduleRetry(delayDuration)
                    PendingOperationDisposition.Retry(
                        nextAttemptAtEpochMs = responseReceivedAtEpochMs + delayDuration.inWholeMilliseconds,
                        errorKind = error.kindName(),
                        errorDetail = error.message,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                } else {
                    if (error is DomainError.Unauthorized) {
                        block(
                            operation,
                            error.message,
                            storedSessionUserId = session.user.id.value,
                            expectedSessionGeneration = sessionGeneration,
                            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        )
                    } else {
                        PendingOperationDisposition.Failed(
                            errorKind = error.kindName(),
                            errorDetail = error.message,
                            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        )
                    }
                }
            }
        }
        logRequestFinished(
            operation = operation,
            disposition = disposition,
            originalErrorDetail = (result as? DatasourceResult.Failure)?.error?.toString(),
        )
        return disposition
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

    /**
     * 阻塞本操作所属的 (serverId, userId)。[storedSessionUserId] 是本次判定读到的会话用户（缺会话为 null）：
     * 缺会话或用户相同即「当前登录受阻」，计入对外 [blockedServers]；用户不符说明受阻的是旧用户残留，
     * 只阻塞它自己的键，不让当前登录用户的操作、角标与同步中心分组受影响。
     */
    private suspend fun block(
        operation: PendingOperationRecord,
        detail: String,
        storedSessionUserId: String?,
        expectedSessionGeneration: Long,
        responseReceivedAtEpochMs: Long? = clock(),
        status: String = LogContext.PENDING_OPERATION_STATUS_BLOCKED,
    ): PendingOperationDisposition {
        val blocked = blockStateMutex.withLock {
            if ((sessionGenerations.value[operation.serverId] ?: 0L) != expectedSessionGeneration) {
                return@withLock null
            }
            val disposition = persistBlock(operation, detail, responseReceivedAtEpochMs)
            blockedScopes.update { it + BlockedScope(operation.serverId, operation.userId) }
            if (storedSessionUserId == null || storedSessionUserId == operation.userId) {
                _blockedServers.update { it + operation.serverId }
            }
            disposition
        }
        if (blocked == null) {
            // A successful session update (or server deletion) won the race with this old judgement. The
            // queue store commits the Pending transition before continuing this bucket, so the next pass
            // reads the new stored credentials without relying on a wakeup that could arrive too early.
            return PendingOperationDisposition.Retry(
                nextAttemptAtEpochMs = clock(),
                errorKind = SyncErrorKind.SupersededAuthenticationFailure.wireName,
                errorDetail = detail,
                responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                continueImmediately = true,
            )
        }
        if (storedSessionUserId != null) {
            tokenStore.invalidate(RealServerRepository.tokenKey(ServerId(operation.serverId)))
        }
        logBlocked(operation, status, blockedErrorKind, detail)
        return blocked
    }

    /** 调用方持有 blockStateMutex。写入失败时由 drainBucket 保留 InFlight 并报告提交失败。 */
    private suspend fun persistBlock(
        operation: PendingOperationRecord,
        detail: String,
        responseReceivedAtEpochMs: Long?,
    ): PendingOperationDisposition.Blocked {
        store.markBlocked(operation.id, blockedErrorKind, detail, responseReceivedAtEpochMs)
        return PendingOperationDisposition.Blocked(
            errorKind = blockedErrorKind,
            errorDetail = detail,
            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
            alreadyCommitted = true,
        )
    }

    /**
     * 按当前队列与持久会话重算阻塞键与对外 [blockedServers]：取消或清空队列后不再有 Pending 行的阻塞键
     * 会被即时剪除；登出、换用户登录或重启恢复后，阻塞键是否属于「当前登录」也可能已变。每次排空开头
     * 及队列状态变化时执行；读失败与其它排空层异常同样由消费循环记 `drain_failed`。
     */
    private suspend fun refreshBlockedServers() {
        val snapshot = blockedScopes.value
        if (snapshot.isEmpty() && _blockedServers.value.isEmpty()) return
        val snapshotByServer = snapshot.groupBy { it.serverId }.mapValues { (_, scopes) -> scopes.toSet() }
        val sessionUsers = snapshotByServer.keys.associateWith { serverId ->
            readStoredSession(serverId.toServerId(), settingsStore, tokenStore)?.user?.id?.value
        }
        blockStateMutex.withLock {
            // 锁外读会话期间，其它协程可能已为某服务器写入新阻塞键（block 已按它读到的会话正确投影）
            // 或清除了它（onSessionUpdated / discardServer）。先记录剪枝前的锁内快照以区分并发修改，
            // 再按当前 Pending 行剪除已清空的阻塞键（保持 blockStateMutex → store.writeMutex 锁序）。
            val prePruneByServer = blockedScopes.value.groupBy { it.serverId }.mapValues { (_, scopes) -> scopes.toSet() }
            val remainingScopes = if (blockedScopes.value.isEmpty()) {
                emptySet()
            } else {
                val activePendingScopes = store.pendingOperations()
                    .mapTo(mutableSetOf()) { BlockedScope(it.serverId, it.userId) }
                blockedScopes.value.filterTo(mutableSetOf()) { it in activePendingScopes }
            }
            blockedScopes.value = remainingScopes
            val currentByServer = remainingScopes.groupBy { it.serverId }.mapValues { (_, scopes) -> scopes.toSet() }
            _blockedServers.value = currentByServer.keys.filterTo(mutableSetOf()) { serverId ->
                val scopes = currentByServer.getValue(serverId)
                if (prePruneByServer[serverId] != snapshotByServer[serverId] || RealServerRepository.isServerCleanupActive(serverId)) {
                    serverId in _blockedServers.value
                } else {
                    val sessionUser = sessionUsers[serverId]
                    sessionUser == null || scopes.any { it.userId == sessionUser }
                }
            }
        }
    }

    private fun logOffline(operation: PendingOperationRecord, isOnline: Boolean) {
        val message = localized(
            simplifiedChinese = "待同步操作未发送：网络判定为离线；kind=${operation.kind.name}; online=$isOnline",
            fallback = "Queued operation was not sent: network was reported offline; kind=${operation.kind.name}; online=$isOnline",
        )
        logger?.log(
            level = LogLevel.Debug,
            tag = logTag,
            message = message,
            context = operationLogContext(
                operation = operation,
                status = LogContext.PENDING_OPERATION_STATUS_SKIPPED_OFFLINE,
                additionalExtras = mapOf(LogContext.EXTRA_PENDING_OPERATION_NETWORK_ONLINE to isOnline.toString()),
            ),
        )
    }

    private fun logBlocked(operation: PendingOperationRecord, status: String, errorKind: String, errorDetail: String?) {
        val message = localized(
            simplifiedChinese = "待同步操作被阻塞：serverId=${operation.serverId}; kind=${operation.kind.name}; reason=$errorDetail",
            fallback = "Queued operation was blocked: serverId=${operation.serverId}; kind=${operation.kind.name}; reason=$errorDetail",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = logTag,
            message = message,
            context = operationLogContext(operation, status, errorExtras(errorKind, errorDetail)),
        )
    }

    private fun logRequestStarted(operation: PendingOperationRecord) {
        val message = localized(
            simplifiedChinese = "开始发送待同步操作：kind=${operation.kind.name}",
            fallback = "Sending queued operation: kind=${operation.kind.name}",
        )
        logger?.log(LogLevel.Debug, logTag, message, context = operationLogContext(operation, LogContext.PENDING_OPERATION_STATUS_REQUEST_STARTED))
    }

    private fun logRequestFinished(operation: PendingOperationRecord, disposition: PendingOperationDisposition, originalErrorDetail: String?) {
        val result = disposition.resultName()
        val (errorKind, mappedErrorDetail) = disposition.error()
        val errorDetail = originalErrorDetail ?: mappedErrorDetail
        val detailSuffix = if (errorKind == null && errorDetail == null) "" else "; errorKind=$errorKind; errorDetail=$errorDetail"
        val message = localized(
            simplifiedChinese = "待同步操作发送结果：kind=${operation.kind.name}; result=$result$detailSuffix",
            fallback = "Queued operation result: kind=${operation.kind.name}; result=$result$detailSuffix",
        )
        logger?.log(
            level = disposition.logLevel(),
            tag = logTag,
            message = message,
            context = operationLogContext(
                operation,
                LogContext.PENDING_OPERATION_STATUS_REQUEST_FINISHED,
                buildMap {
                    put(LogContext.EXTRA_PENDING_OPERATION_SYNC_RESULT, result)
                    putAll(errorExtras(errorKind, errorDetail))
                },
            ),
        )
    }

    private fun logRequestCancelled(operation: PendingOperationRecord, error: CancellationException) {
        val detail = error.toString()
        val message = localized(
            simplifiedChinese = "待同步操作发送已取消：kind=${operation.kind.name}; errorDetail=$detail",
            fallback = "Queued operation request was cancelled: kind=${operation.kind.name}; errorDetail=$detail",
        )
        logger?.log(
            level = LogLevel.Verbose,
            tag = logTag,
            message = message,
            cause = error,
            context = operationLogContext(
                operation,
                LogContext.PENDING_OPERATION_STATUS_REQUEST_CANCELLED,
                mapOf(
                    LogContext.EXTRA_PENDING_OPERATION_SYNC_RESULT to "Cancelled",
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_KIND to "CancellationException",
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_DETAIL to detail,
                ),
            ),
        )
    }

    /** P5p.5a（ADR-0068 v1.13）：单条操作落库失败——留 Warning 日志（含异常原文，不截断），行保持 InFlight。 */
    private fun logCommitFailed(operation: PendingOperationRecord, cause: Throwable) {
        val detail = cause.toString()
        val message = localized(
            simplifiedChinese = "待同步操作落库失败：kind=${operation.kind.name}; errorDetail=$detail；行保持 InFlight，下次唤醒重试",
            fallback = "Queued operation failed to commit: kind=${operation.kind.name}; errorDetail=$detail; row stays InFlight and retries on next wakeup",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = logTag,
            message = message,
            context = operationLogContext(
                operation,
                LogContext.PENDING_OPERATION_STATUS_COMMIT_FAILED,
                mapOf(
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_KIND to (cause::class.simpleName ?: "Unknown"),
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_DETAIL to detail,
                ),
            ),
        )
    }

    private suspend inline fun runStartupRecoveryStep(stepName: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logStartupRecoveryFailed(stepName, e)
        }
    }

    private fun logStartupRecoveryFailed(stepName: String, error: Throwable) {
        val detail = error.toString()
        val message = localized(
            simplifiedChinese = "待同步队列启动恢复失败：step=$stepName; errorDetail=$detail；继续启动消费循环",
            fallback = "Pending queue startup recovery failed: step=$stepName; errorDetail=$detail; continuing to start consume loop",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = logTag,
            message = message,
            cause = error,
            context = LogContext(
                extras = mapOf(
                    LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS to LogContext.PENDING_OPERATION_STATUS_DRAIN_FAILED,
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_KIND to (error::class.simpleName ?: "Unknown"),
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_DETAIL to detail,
                ),
            ),
        )
    }

    private fun logDeferredRetryRecoveryScheduled(delayDuration: Duration, attempt: Long) {
        val delayMs = delayDuration.inWholeMilliseconds
        val message = localized(
            simplifiedChinese = "待同步队列延迟重试恢复失败，已按退避曲线排定下次恢复唤醒：attempt=$attempt; delayMs=$delayMs",
            fallback = "Deferred retry recovery failed; scheduled next recovery wakeup via backoff: attempt=$attempt; delayMs=$delayMs",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = logTag,
            message = message,
            context = LogContext(
                extras = mapOf(
                    LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS to LogContext.PENDING_OPERATION_STATUS_DRAIN_FAILED,
                ),
            ),
        )
    }

    /**
     * P5p.5a（ADR-0068 v1.13）：排空层异常（单条操作边界之外——恢复阻塞服务器、读队列、
     * 网络门读取等）兜底日志。队列横跨收藏与播放两个域，无单一业务归属，domain 留空
     * （与传输层同口径），状态经 extras 表达。
     */
    private fun logDrainFailed(error: Throwable) {
        val detail = error.toString()
        val message = localized(
            simplifiedChinese = "待同步队列排空失败：errorDetail=$detail；消费循环继续",
            fallback = "Pending queue drain failed: errorDetail=$detail; consume loop continues",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = logTag,
            message = message,
            context = LogContext(
                extras = mapOf(
                    LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS to LogContext.PENDING_OPERATION_STATUS_DRAIN_FAILED,
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_KIND to (error::class.simpleName ?: "Unknown"),
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_DETAIL to detail,
                ),
            ),
        )
    }

    private fun operationLogContext(operation: PendingOperationRecord, status: String, additionalExtras: Map<String, String> = emptyMap()) =
        LogContext(
            domain = operation.kind.logDomain(),
            operation = operation.kind.operationLabel(),
            extras = buildMap {
                put(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS, status)
                put(LogContext.EXTRA_PENDING_OPERATION_KIND, operation.kind.name)
                put(LogContext.EXTRA_PENDING_OPERATION_SERVER_ID, operation.serverId)
                putAll(additionalExtras)
            },
        )

    private fun errorExtras(errorKind: String?, errorDetail: String?): Map<String, String> = buildMap {
        errorKind?.let { put(LogContext.EXTRA_PENDING_OPERATION_ERROR_KIND, it) }
        errorDetail?.let { put(LogContext.EXTRA_PENDING_OPERATION_ERROR_DETAIL, it) }
    }

    private fun PendingOperationKind.logDomain(): LogDomain = when (this) {
        PendingOperationKind.SetFavorite -> LogDomain.Favorites
        PendingOperationKind.SetWatched,
        PendingOperationKind.SetProgress,
        PendingOperationKind.ReportStop,
        -> LogDomain.Playback
    }

    private fun PendingOperationKind.operationLabel(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> when (this) {
            PendingOperationKind.SetFavorite -> "同步收藏队列操作"
            PendingOperationKind.SetWatched -> "同步已看队列操作"
            PendingOperationKind.SetProgress -> "同步播放进度队列操作"
            PendingOperationKind.ReportStop -> "同步播放停止队列操作"
        }
        else -> when (this) {
            PendingOperationKind.SetFavorite -> "Sync queued favorite operation"
            PendingOperationKind.SetWatched -> "Sync queued watched operation"
            PendingOperationKind.SetProgress -> "Sync queued playback progress"
            PendingOperationKind.ReportStop -> "Sync queued playback stop"
        }
    }

    private fun localized(simplifiedChinese: String, fallback: String) = when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> simplifiedChinese
        else -> fallback
    }

    private suspend fun restoreBlockedServers() {
        // Capture per-server session generation and store deletion epoch BEFORE reading persisted
        // cleanup markers and server records so any concurrent login/delete/discard is detected.
        val generationSnapshot = sessionGenerations.value
        val deletionEpochSnapshot = store.deletionEpochsSnapshot()
        val pendingCleanups = RealServerRepository.readPendingDeletedServerCleanupTokens(settingsStore)
        val candidates = if (pendingCleanups.isEmpty()) {
            emptyList()
        } else {
            val existingServerIds = ServerRecordStore(settingsStore).read().mapTo(mutableSetOf()) { it.id }
            pendingCleanups.entries.mapNotNull { (serverId, cleanupToken) ->
                if (serverId in existingServerIds) {
                    null
                } else {
                    OrphanCleanupCandidate(
                        serverId = serverId,
                        cleanupToken = cleanupToken,
                        expectedSessionGeneration = generationSnapshot[serverId] ?: 0L,
                        expectedDeletionEpoch = deletionEpochSnapshot[serverId] ?: 0L,
                    )
                }
            }
        }
        // 从读取到发布必须与登录、删除互斥，避免把已清除的持久快照重新放回内存，
        // 并在实际删除点核对同一次清理的所有权与代际，避免误删重新登录后的新行或可回滚中间态。
        blockStateMutex.withLock {
            if (blockedServersRestored) return
            var deferredActiveCleanup = false
            if (candidates.isNotEmpty()) {
                val eligible = mutableListOf<OrphanCleanupCandidate>()
                candidates.forEach { candidate ->
                    val currentGeneration = sessionGenerations.value[candidate.serverId] ?: 0L
                    val currentDeletionEpoch = store.currentDeletionEpoch(candidate.serverId)
                    if (currentGeneration != candidate.expectedSessionGeneration ||
                        currentDeletionEpoch != candidate.expectedDeletionEpoch
                    ) {
                        return@forEach
                    }
                    if (RealServerRepository.isCleanupTokenActive(candidate.cleanupToken)) {
                        deferredActiveCleanup = true
                        return@forEach
                    }
                    eligible += candidate
                }
                if (eligible.isNotEmpty()) {
                    val currentCleanups = RealServerRepository.readPendingDeletedServerCleanupTokens(settingsStore)
                    val currentServerIds = ServerRecordStore(settingsStore).read().mapTo(mutableSetOf()) { it.id }
                    val cleanedServerIds = mutableSetOf<String>()
                    eligible.forEach { candidate ->
                        if (RealServerRepository.isCleanupTokenActive(candidate.cleanupToken)) {
                            deferredActiveCleanup = true
                            return@forEach
                        }
                        if (currentCleanups[candidate.serverId] != candidate.cleanupToken ||
                            candidate.serverId in currentServerIds
                        ) {
                            return@forEach
                        }
                        val deleted = store.deleteByServerIfEpochMatches(
                            serverId = candidate.serverId,
                            expectedDeletionEpoch = candidate.expectedDeletionEpoch,
                        )
                        if (deleted) {
                            advanceSessionGeneration(candidate.serverId)
                            cleanedServerIds += candidate.serverId
                        }
                    }
                    if (cleanedServerIds.isNotEmpty()) {
                        blockedScopes.update { scopes -> scopes.filterNot { it.serverId in cleanedServerIds }.toSet() }
                        _blockedServers.update { it - cleanedServerIds }
                        cleanedServerIds.forEach { serverId ->
                            failStopWaitersForServer(
                                serverId = serverId,
                                error = DomainError.ExternalFailure("Server $serverId was discarded."),
                            )
                        }
                    }
                }
            }
            val persisted = store.pendingOperations()
                .asSequence()
                .filter { it.lastErrorKind == blockedErrorKind }
                .map { BlockedScope(it.serverId, it.userId) }
                .toSet()
            if (persisted.isNotEmpty()) {
                blockedScopes.update { it + persisted }
                // 持久行不记录受阻时是否为当前登录用户，首次排空时再按实际会话收窄。
                _blockedServers.update { it + persisted.map { scope -> scope.serverId } }
            }
            if (!deferredActiveCleanup) {
                blockedServersRestored = true
            }
        }
    }

    private fun publishStopOutcome(
        operation: PendingOperationRecord,
        outcome: StopConfirmationOutcome,
        terminalForOperation: Boolean = false,
    ) {
        val clientPlaybackSessionId = try {
            decodePendingStopPayload(operation.payload).clientPlaybackSessionId
        } catch (_: Throwable) {
            null
        }
        val recorded = RecordedStopOutcome(
            serverId = operation.serverId,
            userId = operation.userId,
            entityId = operation.entityId,
            clientPlaybackSessionId = clientPlaybackSessionId,
            outcome = outcome,
        )
        var waitersToNotify: List<StopConfirmationWaiter> = emptyList()
        stopConfirmationState.update { state ->
            val list = state.waiters[operation.id].orEmpty()
            val (matched, remaining) = list.partition { recorded.matches(it.key) }
            waitersToNotify = matched
            val updatedWaiters = if (remaining.isEmpty()) {
                state.waiters - operation.id
            } else {
                state.waiters + (operation.id to remaining)
            }
            val isAwaited = operation.id in state.awaitedOperations
            val updatedAwaited = if (matched.isNotEmpty() || (isAwaited && !terminalForOperation)) {
                // If delivered directly to an active waiter, or if a non-terminal failure occurred
                // while awaiting, the waiter or outcome no longer needs early-arrival retention.
                if (matched.isNotEmpty()) state.awaitedOperations - operation.id else state.awaitedOperations
            } else {
                state.awaitedOperations
            }
            // Evict older unconsumed outcomes for the same (serverId, userId, entityId) bucket.
            val prunedOutcomes = state.completedOutcomes.filterNot { (existingId, existing) ->
                existingId < operation.id &&
                    existing.serverId == operation.serverId &&
                    existing.userId == operation.userId &&
                    existing.entityId == operation.entityId
            }
            // Explicit allowlist release rules for completedOutcomes:
            // - Retain ONLY when a caller explicitly registered a pending wait intent
            //   (awaitedOperations) and has not yet claimed it via awaitStopConfirmation.
            // - Never store for manual stops, restarted/recovered stops, or late replays after
            //   the caller already exited awaitStopConfirmation (offline / episode switch / cancel).
            // - Never store when already delivered directly to a registered waiter.
            val updatedOutcomes = if (state.closed || !isAwaited || matched.isNotEmpty()) {
                prunedOutcomes - operation.id
            } else {
                prunedOutcomes + (operation.id to recorded)
            }
            state.copy(
                waiters = updatedWaiters,
                completedOutcomes = updatedOutcomes,
                awaitedOperations = updatedAwaited,
            )
        }
        waitersToNotify.forEach { it.deferred.complete(outcome) }
    }

    private fun consumeRecordedOutcome(key: StopConfirmationKey): StopConfirmationOutcome? {
        var matchedOutcome: StopConfirmationOutcome? = null
        stopConfirmationState.update { state ->
            val recorded = state.completedOutcomes[key.operationId]
            if (recorded != null && recorded.matches(key)) {
                matchedOutcome = recorded.outcome
                state.copy(
                    completedOutcomes = state.completedOutcomes - key.operationId,
                    awaitedOperations = state.awaitedOperations - key.operationId,
                )
            } else {
                matchedOutcome = null
                state
            }
        }
        return matchedOutcome
    }

    private suspend fun isEligibleForCurrentAccountReconciliation(
        serverId: String,
        userId: String,
    ): Boolean {
        val activeAuth = stopConfirmationState.value.activeAuthByServer[serverId]
        val inMemoryMatches = when (activeAuth) {
            null -> true
            is ServerAuthIdentity.Authenticated -> activeAuth.userId == userId
            ServerAuthIdentity.LoggedOut -> false
        }
        if (!inMemoryMatches) return false
        return readStoredSession(serverId.toServerId(), settingsStore, tokenStore)?.user?.id?.value == userId
    }

    /**
     * Evaluates stop confirmation eligibility at the exact commit moment (inside `completeStop`'s
     * `onCommitted` callback) rather than using a pre-commit snapshot, so an auth switch or logout
     * between HTTP success and SQLite commit cannot publish a stale `Confirmed` outcome or
     * reconciliation event while still allowing the old operation to durably complete.
     *
     * Separates old-player auto-next navigation eligibility ([StopCommitDisposition.confirmedForNavigation])
     * from current-account remote truth reconciliation ([StopCommitDisposition.eligibleForReconciliation]):
     * revoking one natural-completion stop's navigation intent does not suppress reconciliation for
     * operations that succeed under the currently authenticated account.
     */
    private fun publishStopCommitOutcome(
        operation: PendingOperationRecord,
        expectedSessionGeneration: Long,
        storedSessionStillMatches: Boolean,
    ): StopCommitDisposition {
        val clientPlaybackSessionId = try {
            decodePendingStopPayload(operation.payload).clientPlaybackSessionId
        } catch (_: Throwable) {
            null
        }
        var waitersToNotify: List<StopConfirmationWaiter> = emptyList()
        var effectiveOutcome: StopConfirmationOutcome = StopConfirmationOutcome.Confirmed
        var disposition = StopCommitDisposition(
            confirmedForNavigation = false,
            eligibleForReconciliation = false,
        )
        stopConfirmationState.update { state ->
            val isNavigationRevoked = operation.id in state.revokedOperationIds
            val sessionChanged = (sessionGenerations.value[operation.serverId] ?: 0L) != expectedSessionGeneration
            val activeAuth = state.activeAuthByServer[operation.serverId]
            val activeUserMatches = when (activeAuth) {
                null -> storedSessionStillMatches && !sessionChanged
                is ServerAuthIdentity.Authenticated -> activeAuth.userId == operation.userId && storedSessionStillMatches
                ServerAuthIdentity.LoggedOut -> false
            }
            val eligibleForReconciliation = activeUserMatches
            val confirmedForNavigation = activeUserMatches && !isNavigationRevoked
            val outcome = if (confirmedForNavigation) {
                StopConfirmationOutcome.Confirmed
            } else {
                StopConfirmationOutcome.NotConfirmed(
                    DomainError.Unauthorized(
                        if (activeAuth == ServerAuthIdentity.LoggedOut || !storedSessionStillMatches) {
                            "Server session was logged out or switched before stop confirmation completed."
                        } else {
                            "Server session switched before stop confirmation completed."
                        },
                    ),
                )
            }
            effectiveOutcome = outcome
            disposition = StopCommitDisposition(
                confirmedForNavigation = confirmedForNavigation,
                eligibleForReconciliation = eligibleForReconciliation,
            )
            val recorded = RecordedStopOutcome(
                serverId = operation.serverId,
                userId = operation.userId,
                entityId = operation.entityId,
                clientPlaybackSessionId = clientPlaybackSessionId,
                outcome = outcome,
            )
            val list = state.waiters[operation.id].orEmpty()
            val (matched, remaining) = list.partition { recorded.matches(it.key) }
            waitersToNotify = matched
            val updatedWaiters = if (remaining.isEmpty()) {
                state.waiters - operation.id
            } else {
                state.waiters + (operation.id to remaining)
            }
            val isAwaited = confirmedForNavigation && operation.id in state.awaitedOperations
            val updatedAwaited = if (matched.isNotEmpty() || !confirmedForNavigation) {
                state.awaitedOperations - operation.id
            } else {
                state.awaitedOperations
            }
            val prunedOutcomes = state.completedOutcomes.filterNot { (existingId, existing) ->
                existingId < operation.id &&
                    existing.serverId == operation.serverId &&
                    existing.userId == operation.userId &&
                    existing.entityId == operation.entityId
            }
            val updatedOutcomes = if (state.closed || !isAwaited || matched.isNotEmpty()) {
                prunedOutcomes - operation.id
            } else {
                prunedOutcomes + (operation.id to recorded)
            }
            state.copy(
                waiters = updatedWaiters,
                completedOutcomes = updatedOutcomes,
                awaitedOperations = updatedAwaited,
                revokedOperationIds = state.revokedOperationIds - operation.id,
            )
        }
        waitersToNotify.forEach { it.deferred.complete(effectiveOutcome) }
        return disposition
    }

    private fun failAllStopWaiters(
        error: DomainError,
        markClosed: Boolean = false,
    ) {
        val previous = stopConfirmationState.getAndUpdate { state ->
            state.copy(
                closed = state.closed || markClosed,
                waiters = emptyMap(),
                completedOutcomes = emptyMap(),
                awaitedOperations = emptyMap(),
                revokedOperationIds = if (markClosed) emptyMap() else state.revokedOperationIds,
                activeAuthByServer = if (markClosed) emptyMap() else state.activeAuthByServer,
            )
        }
        val outcome = StopConfirmationOutcome.NotConfirmed(error)
        previous.waiters.values.flatten().forEach { it.deferred.complete(outcome) }
    }

    private fun failStopWaitersForServer(serverId: String, error: DomainError) {
        var matchedWaiters: List<StopConfirmationWaiter> = emptyList()
        stopConfirmationState.update { state ->
            val matched = mutableListOf<StopConfirmationWaiter>()
            val remainingWaiters = buildMap<Long, List<StopConfirmationWaiter>> {
                state.waiters.forEach { (opId, list) ->
                    val (toFail, toKeep) = list.partition { it.key.serverId == serverId }
                    matched += toFail
                    if (toKeep.isNotEmpty()) put(opId, toKeep)
                }
            }
            matchedWaiters = matched
            state.copy(
                waiters = remainingWaiters,
                completedOutcomes = state.completedOutcomes.filterValues { it.serverId != serverId },
                awaitedOperations = state.awaitedOperations.filterValues { it.serverId != serverId },
                revokedOperationIds = state.revokedOperationIds.filterValues { it.serverId != serverId },
                activeAuthByServer = state.activeAuthByServer - serverId,
            )
        }
        val outcome = StopConfirmationOutcome.NotConfirmed(error)
        matchedWaiters.forEach { it.deferred.complete(outcome) }
    }

    private fun revokeStopConfirmationsForAuthChange(
        serverId: String,
        newIdentity: ServerAuthIdentity,
        error: DomainError,
    ) {
        val activeUserId = (newIdentity as? ServerAuthIdentity.Authenticated)?.userId
        var matchedWaiters: List<StopConfirmationWaiter> = emptyList()
        stopConfirmationState.update { state ->
            val matched = mutableListOf<StopConfirmationWaiter>()
            val revokedOps = state.revokedOperationIds.toMutableMap()
            fun recordRevoked(userId: String, opId: Long) {
                revokedOps[opId] = BlockedScope(serverId, userId)
            }
            val remainingWaiters = buildMap<Long, List<StopConfirmationWaiter>> {
                state.waiters.forEach { (opId, list) ->
                    val (toFail, toKeep) = list.partition {
                        it.key.serverId == serverId && it.key.userId != activeUserId
                    }
                    toFail.forEach { recordRevoked(it.key.userId, opId) }
                    matched += toFail
                    if (toKeep.isNotEmpty()) put(opId, toKeep)
                }
            }
            state.completedOutcomes.forEach { (opId, recorded) ->
                if (recorded.serverId == serverId && recorded.userId != activeUserId) {
                    recordRevoked(recorded.userId, opId)
                }
            }
            state.awaitedOperations.forEach { (opId, awaitedScope) ->
                if (awaitedScope.serverId == serverId && awaitedScope.userId != activeUserId) {
                    recordRevoked(awaitedScope.userId, opId)
                }
            }
            matchedWaiters = matched
            state.copy(
                waiters = remainingWaiters,
                completedOutcomes = state.completedOutcomes.filterValues {
                    !(it.serverId == serverId && it.userId != activeUserId)
                },
                awaitedOperations = state.awaitedOperations.filterValues {
                    !(it.serverId == serverId && it.userId != activeUserId)
                },
                revokedOperationIds = revokedOps,
                activeAuthByServer = state.activeAuthByServer + (serverId to newIdentity),
            )
        }
        val outcome = StopConfirmationOutcome.NotConfirmed(error)
        matchedWaiters.forEach { it.deferred.complete(outcome) }
    }

    /**
     * Post-stop watched-status reconciliation trigger. Emitting [DataChangeEvent.PlaybackProgressChanged]
     * asks active repositories/holders to re-read authoritative server watched status and counts
     * without forging watched_status locally. Failures here are logged and never retroactively fail
     * the already-confirmed stop.
     */
    private suspend fun emitStopReconciliationEvent(serverId: ServerId, mediaId: MediaId) {
        val bus = dataChangeBus ?: return
        try {
            bus.emit(DataChangeEvent.PlaybackProgressChanged(MediaRef(serverId, mediaId)))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val message = localized(
                simplifiedChinese = "播放停止确认后发送刷新事件失败：mediaId=${mediaId.value}; error=$error",
                fallback = "Failed to emit post-stop reconciliation event: mediaId=${mediaId.value}; error=$error",
            )
            logger?.log(
                level = LogLevel.Warning,
                tag = logTag,
                message = message,
                cause = error,
                context = LogContext(domain = LogDomain.Playback),
            )
        }
    }

    private data class OrphanCleanupCandidate(
        val serverId: String,
        val cleanupToken: String,
        val expectedSessionGeneration: Long,
        val expectedDeletionEpoch: Long,
    )

    private data class Bucket(
        val serverId: String,
        val userId: String,
        val entityId: String,
    )

    private data class BlockedScope(
        val serverId: String,
        val userId: String,
    )

    private data class AwaitedStopScope(
        val serverId: String,
        val userId: String,
    )

    private sealed interface ServerAuthIdentity {
        data class Authenticated(val userId: String) : ServerAuthIdentity
        data object LoggedOut : ServerAuthIdentity
    }

    private data class StopCommitDisposition(
        val confirmedForNavigation: Boolean,
        val eligibleForReconciliation: Boolean,
    )

    private data class StopConfirmationState(
        val closed: Boolean = false,
        val waiters: Map<Long, List<StopConfirmationWaiter>> = emptyMap(),
        val completedOutcomes: Map<Long, RecordedStopOutcome> = emptyMap(),
        val awaitedOperations: Map<Long, AwaitedStopScope> = emptyMap(),
        val revokedOperationIds: Map<Long, BlockedScope> = emptyMap(),
        val activeAuthByServer: Map<String, ServerAuthIdentity> = emptyMap(),
    )

    private data class StopConfirmationWaiter(
        val key: StopConfirmationKey,
        val deferred: CompletableDeferred<StopConfirmationOutcome>,
    )

    private data class RecordedStopOutcome(
        val serverId: String,
        val userId: String,
        val entityId: String,
        val clientPlaybackSessionId: String?,
        val outcome: StopConfirmationOutcome,
    ) {
        fun matches(key: StopConfirmationKey): Boolean =
            serverId == key.serverId &&
                userId == key.userId &&
                clientPlaybackSessionId == key.clientPlaybackSessionId
    }

    private sealed interface StopConfirmationOutcome {
        data object Confirmed : StopConfirmationOutcome
        data class NotConfirmed(val error: DomainError) : StopConfirmationOutcome

        fun toDomainResult(): DomainResult<Unit> = when (this) {
            Confirmed -> DomainResult.Success(Unit)
            is NotConfirmed -> DomainResult.Failure(error)
        }
    }
}

/** Exact correlation key binding a natural-completion confirmation waiter to one queued ReportStop. */
data class StopConfirmationKey(
    val operationId: Long,
    val serverId: String,
    val userId: String,
    val clientPlaybackSessionId: String?,
)

private fun String.toServerId() = me.paxton.yanamix.domain.id.ServerId(this)

private fun PendingOperationDisposition.resultName(): String = when (this) {
    PendingOperationDisposition.Succeeded -> "Succeeded"
    PendingOperationDisposition.Completed -> "Completed"
    is PendingOperationDisposition.Retry -> "Retry"
    is PendingOperationDisposition.Blocked -> "Blocked"
    is PendingOperationDisposition.Failed -> "Failed"
}

private fun PendingOperationDisposition.error(): Pair<String?, String?> = when (this) {
    PendingOperationDisposition.Succeeded, PendingOperationDisposition.Completed -> null to null
    is PendingOperationDisposition.Retry -> errorKind to errorDetail
    is PendingOperationDisposition.Blocked -> errorKind to errorDetail
    is PendingOperationDisposition.Failed -> errorKind to errorDetail
}

private fun PendingOperationDisposition.logLevel(): LogLevel = when (this) {
    PendingOperationDisposition.Succeeded, PendingOperationDisposition.Completed -> LogLevel.Info
    is PendingOperationDisposition.Retry, is PendingOperationDisposition.Blocked -> LogLevel.Warning
    is PendingOperationDisposition.Failed -> LogLevel.Error
}

private fun DomainError.isTransientSyncFailure(): Boolean = when (this) {
    is DomainError.NetworkFailure -> true
    is DomainError.ResponseFailure -> statusCode?.isTransientHttpStatus() == true
    else -> false
}

private fun DomainError.kindName(): String = when (this) {
    is DomainError.NetworkFailure -> SyncErrorKind.NetworkFailure.wireName
    is DomainError.ResponseFailure -> SyncErrorKind.ResponseFailure.wireName
    is DomainError.Unauthorized -> SyncErrorKind.Unauthorized.wireName
    is DomainError.PermissionDenied -> SyncErrorKind.PermissionDenied.wireName
    is DomainError.Validation -> SyncErrorKind.Validation.wireName
    is DomainError.StorageFailure -> SyncErrorKind.StorageFailure.wireName
    is DomainError.NotFound -> SyncErrorKind.NotFound.wireName
    is DomainError.Unsupported -> SyncErrorKind.Unsupported.wireName
    is DomainError.ExternalFailure -> SyncErrorKind.ExternalFailure.wireName
    else -> this::class.simpleName ?: "DomainError"
}

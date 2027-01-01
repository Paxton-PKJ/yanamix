package me.paxton.yanamix.data.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.media.readStoredSession
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

internal const val SYNC_BLOCKED_ERROR_KIND = "Blocked"
internal const val SYNC_LOG_TAG = "PendingOperationSynchronizer"

internal data class BlockedScope(
    val serverId: String,
    val userId: String,
)

internal sealed interface ServerAuthIdentity {
    data class Authenticated(val userId: String) : ServerAuthIdentity
    data object LoggedOut : ServerAuthIdentity
}

internal data class StopCommitDisposition(
    val confirmedForNavigation: Boolean,
    val eligibleForReconciliation: Boolean,
)

internal sealed interface StopConfirmationOutcome {
    data object Confirmed : StopConfirmationOutcome
    data class NotConfirmed(val error: DomainError) : StopConfirmationOutcome

    fun toDomainResult(): DomainResult<Unit> = when (this) {
        Confirmed -> DomainResult.Success(Unit)
        is NotConfirmed -> DomainResult.Failure(error)
    }
}

internal class StopConfirmationCoordinator(
    private val store: PendingOperationStore,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val networkMonitor: NetworkMonitor,
    private val clock: () -> Long,
    private val bucketDrainSignals: MutableSharedFlow<Unit>,
    private val blockedScopes: StateFlow<Set<BlockedScope>>,
    private val isScopeBlocked: (serverId: String, userId: String) -> Boolean,
    private val sessionGenerationFor: (serverId: String) -> Long,
    private val logger: AppLogger? = null,
) {
    // Lock-free atomic state for stop confirmation waiters, early-arrival outcomes, and
    // unawaited manual stop operation IDs. Using MutableStateFlow avoids tryLock() failure
    // branches in non-suspending stop()/close() and lets store.completeStop's onCommitted hook
    // publish Confirmed before store.writeMutex is released.
    private val stopConfirmationState = MutableStateFlow(StopConfirmationState())

    internal fun activeAuthIdentity(serverId: String): ServerAuthIdentity? =
        stopConfirmationState.value.activeAuthByServer[serverId]

    private fun decodeClientPlaybackSessionIdOrNull(
        operation: PendingOperationRecord,
        stage: String,
    ): String? = try {
        decodePendingStopPayload(operation.payload).clientPlaybackSessionId
    } catch (error: SerializationException) {
        logCorruptStopPayload(operation, stage, error)
        null
    } catch (error: IllegalArgumentException) {
        logCorruptStopPayload(operation, stage, error)
        null
    }

    private fun logCorruptStopPayload(
        operation: PendingOperationRecord,
        stage: String,
        error: Throwable,
    ) {
        logger?.log(
            level = LogLevel.Warning,
            tag = SYNC_LOG_TAG,
            message = "Corrupt pending stop payload during $stage (operationId=${operation.id}, exceptionType=${error::class.simpleName ?: "Throwable"})",
            cause = null,
            context = LogContext(domain = LogDomain.Playback),
        )
    }

    /**
     * Registers an explicit confirmation-wait intent for a queued [PendingOperationKind.ReportStop]
     * (natural completion under Option A) BEFORE the synchronizer is woken so an early-arrival
     * outcome is retained strictly for this awaited stop until consumed or cancelled.
     */
    internal fun registerExpectedStopConfirmation(operationId: Long, serverId: String, userId: String) {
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
    internal fun cancelExpectedStopConfirmation(operationId: Long) {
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
    @OptIn(ExperimentalCoroutinesApi::class)
    internal suspend fun awaitStopConfirmation(key: StopConfirmationKey): DomainResult<Unit> {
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
                            if (row.lastErrorKind == SYNC_BLOCKED_ERROR_KIND) {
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
                                    op.lastErrorKind == SYNC_BLOCKED_ERROR_KIND ||
                                        (opNextAttemptAtEpochMs != null && opNextAttemptAtEpochMs > now)
                                    )
                            }
                            if (blockingPredecessor != null) {
                                return@withLock if (blockingPredecessor.lastErrorKind == SYNC_BLOCKED_ERROR_KIND) {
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

    internal fun publishStopOutcome(
        operation: PendingOperationRecord,
        outcome: StopConfirmationOutcome,
        terminalForOperation: Boolean = false,
    ) {
        val clientPlaybackSessionId = decodeClientPlaybackSessionIdOrNull(operation, "publishStopOutcome")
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

    internal suspend fun isEligibleForCurrentAccountReconciliation(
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
        return readStoredSession(ServerId(serverId), settingsStore, tokenStore)?.user?.id?.value == userId
    }

    /**
     * Evaluates stop confirmation eligibility at the exact commit moment (inside `completeStop`'s
     * `onCommitted` callback) rather than using a pre-commit snapshot, so an auth switch or logout
     * between HTTP success and SQLite commit cannot publish a stale `Confirmed` outcome or
     * reconciliation event while still allowing the old operation to durably complete.
     */
    internal fun publishStopCommitOutcome(
        operation: PendingOperationRecord,
        expectedSessionGeneration: Long,
        storedSessionStillMatches: Boolean,
    ): StopCommitDisposition {
        val clientPlaybackSessionId = decodeClientPlaybackSessionIdOrNull(operation, "publishStopCommitOutcome")
        var waitersToNotify: List<StopConfirmationWaiter> = emptyList()
        var effectiveOutcome: StopConfirmationOutcome = StopConfirmationOutcome.Confirmed
        var disposition = StopCommitDisposition(
            confirmedForNavigation = false,
            eligibleForReconciliation = false,
        )
        stopConfirmationState.update { state ->
            val isNavigationRevoked = operation.id in state.revokedOperationIds
            val sessionChanged = sessionGenerationFor(operation.serverId) != expectedSessionGeneration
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

    internal fun failAllStopWaiters(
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

    internal fun failStopWaitersForServer(serverId: String, error: DomainError) {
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

    internal fun revokeStopConfirmationsForAuthChange(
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

    private data class AwaitedStopScope(
        val serverId: String,
        val userId: String,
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
}

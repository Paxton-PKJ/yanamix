package me.paxton.yanamix.data.sync

import kotlinx.coroutines.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.media.readStoredSession
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.domain.error.DomainError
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

internal class PendingOperationExecutor(
    private val store: PendingOperationStore,
    private val datasource: MediaDatasource,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val networkMonitor: NetworkMonitor,
    private val authBlocks: AuthBlockCoordinator,
    private val stopConfirmations: StopConfirmationCoordinator,
    private val clock: () -> Long,
    private val scheduleRetry: (Duration) -> Unit,
    private val logger: AppLogger?,
    private val dataChangeBus: DataChangeBus?,
) {
    internal suspend fun process(
        claimed: PendingOperationStore.ClaimedPendingOperation,
    ): PendingOperationDisposition {
        val operation = claimed.record
        if (!store.isDeletionEpochCurrent(operation.serverId, claimed.deletionEpoch)) {
            return abandonDiscardedOperation(operation)
        }
        val existingBlock = authBlocks.checkAndPersistExistingBlock(operation, claimed.deletionEpoch)
        if (!store.isDeletionEpochCurrent(operation.serverId, claimed.deletionEpoch)) {
            return abandonDiscardedOperation(operation)
        }
        if (existingBlock != null) {
            if (operation.kind == PendingOperationKind.ReportStop) {
                stopConfirmations.publishStopOutcome(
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
                stopConfirmations.publishStopOutcome(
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
        val sessionGeneration = authBlocks.currentSessionGeneration(operation.serverId)
        val session = readStoredSession(ServerId(operation.serverId), settingsStore, tokenStore)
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
            val disposition = authBlocks.block(
                operation,
                "No authenticated session is available for the queued operation.",
                storedSessionUserId = null,
                expectedSessionGeneration = sessionGeneration,
                status = LogContext.PENDING_OPERATION_STATUS_SESSION_MISSING,
            )
            if (operation.kind == PendingOperationKind.ReportStop && disposition is PendingOperationDisposition.Blocked) {
                stopConfirmations.publishStopOutcome(
                    operation,
                    StopConfirmationOutcome.NotConfirmed(
                        DomainError.Unauthorized(disposition.errorDetail ?: "No authenticated session available."),
                    ),
                )
            }
            return disposition
        }
        if (session.user.id.value != operation.userId) {
            val disposition = authBlocks.block(
                operation,
                "Queued operation user does not match the restored session.",
                storedSessionUserId = session.user.id.value,
                expectedSessionGeneration = sessionGeneration,
                status = LogContext.PENDING_OPERATION_STATUS_SESSION_USER_MISMATCH,
            )
            if (operation.kind == PendingOperationKind.ReportStop && disposition is PendingOperationDisposition.Blocked) {
                stopConfirmations.publishStopOutcome(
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
            stopConfirmations.publishStopOutcome(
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
                    mediaId = MediaId(operation.entityId),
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
                    authBlocks.block(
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
            stopConfirmations.publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(DomainError.Validation(detail)))
            return PendingOperationDisposition.Failed(
                errorKind = "Validation",
                errorDetail = detail,
                responseReceivedAtEpochMs = clock(),
            )
        }
        if (payload.positionMs == null && payload.durationMs == null && payload.lastPlayedEpochMs == null) {
            val detail = "ReportStop payload must contain at least one playback value."
            stopConfirmations.publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(DomainError.Validation(detail)))
            return PendingOperationDisposition.Failed(
                errorKind = "Validation",
                errorDetail = detail,
                responseReceivedAtEpochMs = clock(),
            )
        }
        val reporter = datasource.playbackReporter(session)
            ?: run {
                val detail = "Datasource does not support playback stop writes."
                stopConfirmations.publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(DomainError.Unsupported(detail)))
                return PendingOperationDisposition.Failed(
                    errorKind = "Unsupported",
                    errorDetail = detail,
                    responseReceivedAtEpochMs = clock(),
                )
            }
        val positionMs = payload.positionMs
            ?: run {
                val detail = "ReportStop payload is missing positionMs."
                stopConfirmations.publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(DomainError.Validation(detail)))
                return PendingOperationDisposition.Failed(
                    errorKind = "Validation",
                    errorDetail = detail,
                    responseReceivedAtEpochMs = clock(),
                )
            }
        val lastPlayedEpochMs = payload.lastPlayedEpochMs
            ?: run {
                val detail = "ReportStop payload is missing lastPlayedEpochMs."
                stopConfirmations.publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(DomainError.Validation(detail)))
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
            stopConfirmations.publishStopOutcome(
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
                        commitDisposition = stopConfirmations.publishStopCommitOutcome(
                            operation = operation,
                            expectedSessionGeneration = sessionGeneration,
                            storedSessionStillMatches = storedSessionStillMatches,
                        )
                    },
                )
                if (completed) {
                    if (!published) {
                        commitDisposition = stopConfirmations.publishStopCommitOutcome(
                            operation = operation,
                            expectedSessionGeneration = sessionGeneration,
                            storedSessionStillMatches = storedSessionStillMatches,
                        )
                    }
                    if (commitDisposition.eligibleForReconciliation &&
                        stopConfirmations.isEligibleForCurrentAccountReconciliation(operation.serverId, operation.userId)
                    ) {
                        emitStopReconciliationEvent(session.serverId, MediaId(operation.entityId))
                    }
                } else {
                    stopConfirmations.publishStopOutcome(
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
                    stopConfirmations.publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(error))
                    PendingOperationDisposition.Retry(
                        nextAttemptAtEpochMs = responseReceivedAtEpochMs + delayDuration.inWholeMilliseconds,
                        errorKind = error.kindName(),
                        errorDetail = error.message,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                } else if (error is DomainError.Unauthorized) {
                    val blockedDisposition = authBlocks.block(
                        operation,
                        error.message,
                        storedSessionUserId = session.user.id.value,
                        expectedSessionGeneration = sessionGeneration,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                    if (blockedDisposition is PendingOperationDisposition.Blocked) {
                        stopConfirmations.publishStopOutcome(operation, StopConfirmationOutcome.NotConfirmed(error))
                    }
                    blockedDisposition
                } else {
                    stopConfirmations.publishStopOutcome(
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
                ref = MediaRef(
                    session.serverId,
                    MediaId(operation.entityId),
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
                } else if (error is DomainError.Unauthorized) {
                    authBlocks.block(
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
                    mediaId = MediaId(operation.entityId),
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
                } else if (error is DomainError.Unauthorized) {
                    authBlocks.block(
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
                tag = SYNC_LOG_TAG,
                message = message,
                cause = error,
                context = LogContext(domain = LogDomain.Playback),
            )
        }
    }

    internal fun logOffline(operation: PendingOperationRecord, isOnline: Boolean) {
        val message = localized(
            simplifiedChinese = "待同步操作未发送：网络判定为离线；kind=${operation.kind.name}; online=$isOnline",
            fallback = "Queued operation was not sent: network was reported offline; kind=${operation.kind.name}; online=$isOnline",
        )
        logger?.log(
            level = LogLevel.Debug,
            tag = SYNC_LOG_TAG,
            message = message,
            context = operationLogContext(
                operation = operation,
                status = LogContext.PENDING_OPERATION_STATUS_SKIPPED_OFFLINE,
                additionalExtras = mapOf(LogContext.EXTRA_PENDING_OPERATION_NETWORK_ONLINE to isOnline.toString()),
            ),
        )
    }

    internal fun logBlocked(operation: PendingOperationRecord, status: String, errorKind: String, errorDetail: String?) {
        val message = localized(
            simplifiedChinese = "待同步操作被阻塞：serverId=${operation.serverId}; kind=${operation.kind.name}; reason=$errorDetail",
            fallback = "Queued operation was blocked: serverId=${operation.serverId}; kind=${operation.kind.name}; reason=$errorDetail",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = SYNC_LOG_TAG,
            message = message,
            context = operationLogContext(operation, status, errorExtras(errorKind, errorDetail)),
        )
    }

    internal fun logCommitFailed(operation: PendingOperationRecord, cause: Throwable) {
        val detail = cause.toString()
        val message = localized(
            simplifiedChinese = "待同步操作落库失败：kind=${operation.kind.name}; errorDetail=$detail；行保持 InFlight，下次唤醒重试",
            fallback = "Queued operation failed to commit: kind=${operation.kind.name}; errorDetail=$detail; row stays InFlight and retries on next wakeup",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = SYNC_LOG_TAG,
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

    internal fun logStartupRecoveryFailed(stepName: String, error: Throwable) {
        val detail = error.toString()
        val message = localized(
            simplifiedChinese = "待同步队列启动恢复失败：step=$stepName; errorDetail=$detail；继续启动消费循环",
            fallback = "Pending queue startup recovery failed: step=$stepName; errorDetail=$detail; continuing to start consume loop",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = SYNC_LOG_TAG,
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

    internal fun logDeferredRetryRecoveryScheduled(delayDuration: Duration, attempt: Long) {
        val delayMs = delayDuration.inWholeMilliseconds
        val message = localized(
            simplifiedChinese = "待同步队列延迟重试恢复失败，已按退避曲线排定下次恢复唤醒：attempt=$attempt; delayMs=$delayMs",
            fallback = "Deferred retry recovery failed; scheduled next recovery wakeup via backoff: attempt=$attempt; delayMs=$delayMs",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = SYNC_LOG_TAG,
            message = message,
            context = LogContext(
                extras = mapOf(
                    LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS to LogContext.PENDING_OPERATION_STATUS_DRAIN_FAILED,
                ),
            ),
        )
    }

    internal fun logDrainFailed(error: Throwable) {
        val detail = error.toString()
        val message = localized(
            simplifiedChinese = "待同步队列排空失败：errorDetail=$detail；消费循环继续",
            fallback = "Pending queue drain failed: errorDetail=$detail; consume loop continues",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = SYNC_LOG_TAG,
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

    private fun logRequestStarted(operation: PendingOperationRecord) {
        val message = localized(
            simplifiedChinese = "开始发送待同步操作：kind=${operation.kind.name}",
            fallback = "Sending queued operation: kind=${operation.kind.name}",
        )
        logger?.log(LogLevel.Debug, SYNC_LOG_TAG, message, context = operationLogContext(operation, LogContext.PENDING_OPERATION_STATUS_REQUEST_STARTED))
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
            tag = SYNC_LOG_TAG,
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
            tag = SYNC_LOG_TAG,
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
}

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

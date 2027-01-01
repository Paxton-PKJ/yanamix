package me.paxton.yanamix.playback.session

import kotlin.time.Duration
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStartReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia

class DefaultPlaybackSessionManager(
    private val sessionIdFactory: (() -> PlaybackSessionId)? = null,
    private val reportingPolicy: PlaybackReportingPolicy = PlaybackReportingPolicy(),
    private val reportClock: PlaybackReportClock = PlaybackReportClock.monotonic(),
    private val progressSink: PlaybackProgressSink? = null,
    private val stopSink: PlaybackStopSink? = null,
    // Notifies off-screen pages (library continue-watching, details) after a playback-end report
    // succeeds so they re-read on next visible. Optional so existing tests can construct without it;
    // null means no notification (pure session bookkeeping, unchanged behavior). See ADR-0041.
    private val dataChangeBus: DataChangeBus? = null,
    // Cross-process unique client playback session ID generator for local queue correlation only.
    // Never masquerades as Emby's server-issued playSessionId.
    private val clientSessionIdFactory: () -> String = ::randomClientPlaybackSessionId,
) : PlaybackSessionManager {
    private val installMutex = Mutex()
    private var prepareGeneration: Long = 0
    private var activeSession: PlaybackSessionState? = null
    private var lastClosedSessionRef: PlaybackSessionRef? = null
    // Serializes local-only session lifecycle transitions (prepare / reportStopped / close /
    // reportCompleted's local enqueue) so concurrent terminal calls cannot duplicate stop
    // enqueues or overwrite the final position with an older lastKnownPosition. Remote
    // stopSink.awaitConfirmation NEVER runs under this mutex.
    private val localTerminalMutex = Mutex()
    // Lock-free per-session confirmation control binding both an in-flight reportCompleted local
    // enqueue and an active awaitConfirmation job to their target PlaybackSessionRef.
    // close(session) invalidates ONLY matching session so a late close(A) never interrupts B.
    private val confirmationControl = MutableStateFlow(ConfirmationControlState())
    // Tracks in-flight reportProgress calls per clientPlaybackSessionId so stopSink.releaseSession
    // is invoked only after both activeSession has been terminated AND all in-flight progress
    // writes for that session have exited.
    private val progressProducers = MutableStateFlow<Map<String, ProgressProducerLifecycle>>(emptyMap())

    override suspend fun prepare(request: PlaybackSessionPrepareRequest): DomainResult<PreparedPlaybackSession> {
        val (myGeneration, previous) = installMutex.withLock {
            val preValidationError = request.validateBeforeInstall?.invoke()
            if (preValidationError != null) {
                return DomainResult.Failure(preValidationError)
            }
            // Switching/replacing sessions immediately invalidates any in-flight or active
            // natural-completion confirmation wait so the old session stops waiting without affecting
            // its persisted stop.
            invalidateAllConfirmations()
            val generation = ++prepareGeneration
            val current = activeSession
            activeSession = null
            generation to current
        }

        // 替换旧会话：stop 失败也丢弃旧会话，不阻断新会话。旧行为（失败即返回、旧会话保留）会让此后每次 prepare
        // 重试同一个必败的 stop（例如 token 已撤销），本单例在进程内永远无法再播放。失败原因经
        // replacedSessionStopFailure 交给调用方记录，不静默吞掉。在 installMutex 外执行挂起的
        // closeForReplacement，避免持锁跨远端等待；已提前摘除 activeSession，防止并发新请求重复 stop。
        // 见 docs/architecture/playback.md 与
        // docs/adr/d3cb0e70-606e-4deb-a370-1a83b60f53c8-playback-action-failure-and-session-replacement.md。
        val replacedSessionStopFailure = previous
            ?.let { prev -> closeForReplacement(prev) as? DomainResult.Failure }
            ?.error

        return installMutex.withLock {
            val postValidationError = request.validateBeforeInstall?.invoke()
            if (postValidationError != null) {
                return@withLock DomainResult.Failure(postValidationError)
            }
            if (myGeneration != prepareGeneration) {
                return@withLock DomainResult.Failure(
                    PlaybackError.MissingSession("Playback prepare was superseded while closing previous session."),
                )
            }
            val sessionRef = PlaybackSessionRef(nextSessionId())
            val clientPlaybackSessionId = clientSessionIdFactory()
            activeSession = PlaybackSessionState(
                ref = sessionRef,
                clientPlaybackSessionId = clientPlaybackSessionId,
                mediaRef = request.ref,
                userId = request.userId,
                media = request.media,
                reporter = request.reporter,
                playSessionId = request.playSessionId,
                mediaSourceId = request.mediaSourceId,
                resumePosition = request.resumePosition,
                serverDeletionEpoch = request.serverDeletionEpoch,
                lastKnownPosition = request.resumePosition?.position,
                lastProgressReportedAt = null,
                lastProgressReport = null,
                progressed = false,
                started = false,
                startFailure = null,
            )
            DomainResult.Success(
                PreparedPlaybackSession(
                    ref = sessionRef,
                    media = request.media,
                    resumePosition = request.resumePosition,
                    replacedSessionStopFailure = replacedSessionStopFailure,
                ),
            )
        }
    }

    override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
        val state = installMutex.withLock {
            val current = activeSessionFor(session) ?: return missingSession(session)
            if (current.started) {
                return DomainResult.Success(Unit)
            }
            current
        }
        val reporter = state.reporter ?: return recordStartFailure(
            state,
            position,
            PlaybackError.ReporterUnsupported("Playback reporter is not available for this session."),
        )
        return when (val result = reporter.reportStart(
            PlaybackStartReport(
                serverId = state.mediaRef.serverId,
                userId = state.userId,
                mediaId = state.mediaRef.mediaId,
                position = position,
                playSessionId = state.playSessionId,
                mediaSourceId = state.mediaSourceId,
            )
        )) {
            is DatasourceResult.Success -> {
                installMutex.withLock {
                    val current = activeSession
                    if (current?.ref == state.ref) {
                        activeSession = current.copy(
                            started = true,
                            startFailure = null,
                            lastKnownPosition = if (current.progressed) current.lastKnownPosition else position,
                            lastProgressReportedAt = current.lastProgressReportedAt ?: reportClock.now(),
                        )
                    }
                }
                DomainResult.Success(Unit)
            }
            is DatasourceResult.Failure -> recordStartFailure(state, position, result.error.toPlaybackError())
        }
    }

    override suspend fun reportProgress(
        session: PlaybackSessionRef,
        position: Duration,
        reason: PlaybackProgressReportReason,
        isPaused: Boolean,
    ): DomainResult<Unit> {
        val progressReport = PlaybackProgressReportState(position, reason, isPaused)
        val sink = progressSink
        var now: Duration = Duration.ZERO
        val state = installMutex.withLock {
            val current = activeSessionFor(session) ?: return missingSession(session)
            now = reportClock.now()
            if (reason == PlaybackProgressReportReason.Periodic && !shouldReportPeriodicProgress(current, now)) {
                activeSession = current.copy(lastKnownPosition = position, progressed = true)
                return DomainResult.Success(Unit)
            }
            if (reason == PlaybackProgressReportReason.Checkpoint && progressReport == current.lastProgressReport) {
                activeSession = current.copy(lastKnownPosition = position, progressed = true)
                return DomainResult.Success(Unit)
            }
            if (sink != null) {
                beginInFlightProgress(current)
            }
            current
        }
        if (sink != null) {
            val sessionId = state.clientPlaybackSessionId
            return try {
                val report = PlaybackProgressReport(
                    serverId = state.mediaRef.serverId,
                    userId = state.userId,
                    mediaId = state.mediaRef.mediaId,
                    position = position,
                    duration = state.media.duration,
                    isPaused = isPaused,
                    playSessionId = state.playSessionId,
                    mediaSourceId = state.mediaSourceId,
                    serverDeletionEpoch = state.serverDeletionEpoch,
                )
                when (val domainResult = sink.enqueue(report, sessionId)) {
                    is DomainResult.Success -> {
                        installMutex.withLock {
                            val current = activeSession
                            if (current?.ref == state.ref) {
                                activeSession = current.copy(
                                    lastKnownPosition = position,
                                    lastProgressReportedAt = now,
                                    lastProgressReport = progressReport,
                                    progressed = true,
                                )
                            }
                        }
                        domainResult
                    }
                    is DomainResult.Failure -> domainResult
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                DomainResult.Failure(
                    PlaybackError.StorageFailure(
                        message = "Playback progress storage failure." + (error.message?.let { ": $it" } ?: ""),
                        cause = error.message,
                    ),
                )
            } finally {
                finishInFlightProgress(sessionId)
            }
        }
        val report = PlaybackProgressReport(
            serverId = state.mediaRef.serverId,
            userId = state.userId,
            mediaId = state.mediaRef.mediaId,
            position = position,
            duration = state.media.duration,
            isPaused = isPaused,
            playSessionId = state.playSessionId,
            mediaSourceId = state.mediaSourceId,
            serverDeletionEpoch = state.serverDeletionEpoch,
        )
        val result = try {
            val reporter = state.reporter ?: return reporterUnsupported()
            reporter.reportProgress(report)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            return DomainResult.Failure(
                PlaybackError.StorageFailure(
                    message = "Playback progress storage failure." + (error.message?.let { ": $it" } ?: ""),
                    cause = error.message,
                ),
            )
        }
        return result.mapReporterResult {
            installMutex.withLock {
                val current = activeSession
                if (current?.ref == state.ref) {
                    activeSession = current.copy(
                        lastKnownPosition = position,
                        lastProgressReportedAt = now,
                        lastProgressReport = progressReport,
                        progressed = true,
                    )
                }
            }
        }
    }

    override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        stopStartedSession(
            session = session,
            position = position,
            removeWhenStopped = true,
            awaitServerConfirmation = true,
        )

    override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        stopStartedSession(
            session = session,
            position = position,
            removeWhenStopped = true,
            awaitServerConfirmation = false,
        )

    override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> {
        invalidateConfirmationFor(session)
        return withOptionalLocalTerminalLock {
            val (state, claimGeneration) = installMutex.withLock {
                val current = activeSessionFor(session) ?: run {
                    invalidateConfirmationFor(session)
                    return@withOptionalLocalTerminalLock closedOrMissingSession(session)
                }
                if (!shouldReportStop(current)) {
                    activeSession = null
                    lastClosedSessionRef = current.ref
                    return@withOptionalLocalTerminalLock DomainResult.Success(Unit)
                }
                activeSession = null
                current to prepareGeneration
            }
            val position = state.lastKnownPosition ?: state.resumePosition?.position ?: Duration.ZERO
            val result = stopStartedState(
                state = state,
                position = position,
                removeWhenStopped = true,
                expectConfirmation = false,
                updateLastClosedOnSuccess = false,
            ).toUnitResult()
            installMutex.withLock {
                if (result is DomainResult.Success) {
                    if (prepareGeneration == claimGeneration || lastClosedSessionRef == null) {
                        lastClosedSessionRef = state.ref
                    }
                } else if (activeSession == null && prepareGeneration == claimGeneration) {
                    // Restore only if no newer prepare arrived while close() was in flight, preserving
                    // single-retry on subsequent replacement without double-stopping a concurrent prepare.
                    activeSession = state
                }
            }
            result
        }
    }

    private fun nextSessionId(): PlaybackSessionId {
        sessionIdFactory?.let { return it() }
        return PlaybackSessionId(randomClientPlaybackSessionId())
    }

    private suspend fun closeForReplacement(state: PlaybackSessionState): DomainResult<Unit> {
        if (!shouldReportStop(state)) {
            installMutex.withLock {
                if (activeSession?.ref == state.ref) {
                    activeSession = null
                }
            }
            return DomainResult.Success(Unit)
        }
        val position = state.lastKnownPosition ?: state.resumePosition?.position ?: Duration.ZERO
        return stopStartedState(
            state = state,
            position = position,
            removeWhenStopped = true,
            expectConfirmation = false,
            updateLastClosedOnSuccess = false,
        ).toUnitResult()
    }

    private suspend fun stopStartedSession(
        session: PlaybackSessionRef,
        position: Duration,
        removeWhenStopped: Boolean,
        awaitServerConfirmation: Boolean,
    ): DomainResult<Unit> {
        var pendingConfirmation: Pair<PlaybackStopReceipt, Job>? = null
        var stoppedSessionRef: PlaybackSessionRef? = null
        val localResult: DomainResult<Unit>? = withOptionalLocalTerminalLock {
            val (state, claimGeneration) = installMutex.withLock {
                val current = activeSessionFor(session)
                    ?: return@withOptionalLocalTerminalLock closedOrMissingSession(session)
                if (!shouldReportStop(current)) {
                    activeSession = null
                    lastClosedSessionRef = current.ref
                    return@withOptionalLocalTerminalLock current.startFailure?.let { DomainResult.Failure(it) }
                        ?: DomainResult.Success(Unit)
                }
                if (removeWhenStopped) {
                    // Claim terminal stop ownership synchronously before suspending so a concurrent
                    // prepare() neither stalls on this stop nor sends a duplicate closeForReplacement()
                    // stop at an older position.
                    activeSession = null
                }
                current to prepareGeneration
            }
            stoppedSessionRef = state.ref
            if (awaitServerConfirmation) {
                confirmationControl.update { current ->
                    current.copy(
                        inFlightEnqueueSession = state.ref,
                        inFlightEnqueueInvalidated = false,
                    )
                }
            }
            val phase1 = try {
                stopStartedState(
                    state = state,
                    position = position,
                    removeWhenStopped = removeWhenStopped,
                    expectConfirmation = awaitServerConfirmation,
                    updateLastClosedOnSuccess = false,
                )
            } catch (error: Throwable) {
                if (awaitServerConfirmation) {
                    clearInFlightEnqueue(state.ref)
                }
                if (removeWhenStopped) {
                    installMutex.withLock {
                        if (activeSession == null && prepareGeneration == claimGeneration) {
                            activeSession = state
                        }
                    }
                }
                throw error
            }
            val localSucceeded = phase1 is LocalStopOutcome.Enqueued ||
                (phase1 is LocalStopOutcome.Completed && phase1.result is DomainResult.Success)
            if (removeWhenStopped) {
                installMutex.withLock {
                    if (localSucceeded) {
                        if (prepareGeneration == claimGeneration || lastClosedSessionRef == null) {
                            lastClosedSessionRef = state.ref
                        }
                    } else if (activeSession == null && prepareGeneration == claimGeneration) {
                        activeSession = state
                    }
                }
            }
            when (phase1) {
                is LocalStopOutcome.Completed -> {
                    if (awaitServerConfirmation) {
                        clearInFlightEnqueue(state.ref)
                    }
                    phase1.result
                }
                is LocalStopOutcome.Enqueued -> {
                    if (!awaitServerConfirmation) {
                        DomainResult.Success(Unit)
                    } else {
                        val confirmationJob = Job(currentCoroutineContext()[Job])
                        var invalidatedDuringEnqueue = false
                        var previousJobToCancel: Job? = null
                        confirmationControl.update { current ->
                            if (current.inFlightEnqueueSession == state.ref && current.inFlightEnqueueInvalidated) {
                                invalidatedDuringEnqueue = true
                                previousJobToCancel = null
                                current.copy(
                                    inFlightEnqueueSession = null,
                                    inFlightEnqueueInvalidated = false,
                                )
                            } else {
                                invalidatedDuringEnqueue = false
                                previousJobToCancel = current.activeConfirmationJob
                                current.copy(
                                    inFlightEnqueueSession = null,
                                    inFlightEnqueueInvalidated = false,
                                    activeConfirmationSession = state.ref,
                                    activeConfirmationJob = confirmationJob,
                                )
                            }
                        }
                        previousJobToCancel?.cancel()
                        if (invalidatedDuringEnqueue) {
                            confirmationJob.cancel()
                            // close(state.ref) or prepare() arrived while local stopSink.enqueue
                            // was in flight: local final stop is already committed, so release
                            // confirmation tracking and fail immediately without entering awaitConfirmation.
                            stopSink?.cancelConfirmation(phase1.receipt)
                            DomainResult.Failure(
                                PlaybackError.MissingSession(
                                    "Playback session ${state.ref.id.value} was closed or replaced while persisting stop.",
                                ),
                            )
                        } else {
                            pendingConfirmation = phase1.receipt to confirmationJob
                            null
                        }
                    }
                }
            }
        }
        if (localResult != null) {
            return localResult
        }
        val (receipt, confirmationJob) = pendingConfirmation ?: return DomainResult.Success(Unit)
        val sink = stopSink ?: return DomainResult.Success(Unit)
        return try {
            withContext(confirmationJob) {
                sink.awaitConfirmation(receipt)
            }
        } catch (cancellation: CancellationException) {
            // Distinguish outer coroutine cancellation (rethrow) from session
            // replacement/close cancelling only this confirmation wait.
            currentCoroutineContext().ensureActive()
            DomainResult.Failure(
                PlaybackError.MissingSession(
                    "Playback session ${stoppedSessionRef?.id?.value} was closed or replaced while awaiting stop confirmation.",
                ),
            )
        } catch (error: Throwable) {
            DomainResult.Failure(
                PlaybackError.NetworkFailure(
                    message = "Playback stop confirmation failed." + (error.message?.let { ": $it" } ?: ""),
                    cause = error.message,
                ),
            )
        } finally {
            confirmationControl.update { current ->
                if (current.activeConfirmationJob === confirmationJob) {
                    current.copy(
                        activeConfirmationSession = null,
                        activeConfirmationJob = null,
                    )
                } else {
                    current
                }
            }
            confirmationJob.cancel()
            sink.cancelConfirmation(receipt)
        }
    }

    /**
     * `hasLocalPlaybackActivity` boundary:
     * - Start succeeded (`state.started`) -> normal `ReportStop`.
     * - Actual playback progress occurred in the current session (`state.progressed`) -> independent
     *   `ReportStop` even when `reportStarted` failed offline.
     * - Prepared only, or `reportStarted` failed with no actual playback evidence -> NO `ReportStop`
     *   (never count `startFailure != null`, calling `reportStarted()`, or initial resume position
     *   as sole playback evidence).
     */
    private fun shouldReportStop(state: PlaybackSessionState): Boolean =
        if (stopSink != null) state.started || state.progressed else state.started

    private sealed interface LocalStopOutcome {
        data class Enqueued(val receipt: PlaybackStopReceipt) : LocalStopOutcome
        data class Completed(val result: DomainResult<Unit>) : LocalStopOutcome

        fun toUnitResult(): DomainResult<Unit> = when (this) {
            is Enqueued -> DomainResult.Success(Unit)
            is Completed -> result
        }
    }

    private suspend inline fun <T> withOptionalLocalTerminalLock(block: () -> T): T =
        if (stopSink != null) localTerminalMutex.withLock { block() } else block()

    private suspend fun stopStartedState(
        state: PlaybackSessionState,
        position: Duration,
        removeWhenStopped: Boolean,
        expectConfirmation: Boolean,
        updateLastClosedOnSuccess: Boolean = true,
    ): LocalStopOutcome {
        val report = PlaybackStopReport(
            serverId = state.mediaRef.serverId,
            userId = state.userId,
            mediaId = state.mediaRef.mediaId,
            position = position,
            duration = state.media.duration,
            playSessionId = state.playSessionId,
            mediaSourceId = state.mediaSourceId,
            serverDeletionEpoch = state.serverDeletionEpoch,
        )
        val updateSessionStateAfterStop: suspend () -> Unit = {
            installMutex.withLock {
                val current = activeSession
                if (removeWhenStopped) {
                    if (current?.ref == state.ref) {
                        activeSession = null
                    }
                    if (updateLastClosedOnSuccess) {
                        lastClosedSessionRef = state.ref
                    }
                } else if (current?.ref == state.ref) {
                    activeSession = current.copy(lastKnownPosition = position)
                }
            }
        }
        if (stopSink != null) {
            return try {
                when (
                    val enqueueResult = stopSink.enqueue(
                        report = report,
                        clientPlaybackSessionId = state.clientPlaybackSessionId,
                        expectConfirmation = expectConfirmation,
                    )
                ) {
                    is DomainResult.Success -> {
                        // Queue mode: local enqueue drives local effective projection only; remote
                        // reconciliation (DataChangeEvent.PlaybackProgressChanged) is emitted by
                        // PendingOperationSynchronizer after completeStop commits.
                        updateSessionStateAfterStop()
                        if (removeWhenStopped) {
                            markStopCommittedForProducer(state)
                        }
                        LocalStopOutcome.Enqueued(enqueueResult.value)
                    }
                    is DomainResult.Failure -> LocalStopOutcome.Completed(enqueueResult)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                LocalStopOutcome.Completed(
                    DomainResult.Failure(
                        PlaybackError.StorageFailure(
                            message = "Playback stop storage failure." + (error.message?.let { ": $it" } ?: ""),
                            cause = error.message,
                        ),
                    ),
                )
            }
        }
        val reporter = state.reporter ?: return LocalStopOutcome.Completed(reporterUnsupported())
        return LocalStopOutcome.Completed(
            reporter.reportStop(report).mapReporterResult {
                updateSessionStateAfterStop()
                // 无队列直接上报路径：远端 stop 已成功，广播刷新事件由订阅方重读远端状态（见 ADR-0041）。
                dataChangeBus?.emit(DataChangeEvent.PlaybackProgressChanged(state.mediaRef))
            },
        )
    }

    private fun activeSessionFor(session: PlaybackSessionRef): PlaybackSessionState? =
        activeSession?.takeIf { it.ref == session }

    private fun shouldReportPeriodicProgress(state: PlaybackSessionState, now: Duration): Boolean {
        val lastProgressReportedAt = state.lastProgressReportedAt ?: return true
        return now - lastProgressReportedAt >= reportingPolicy.minimumProgressInterval
    }

    private fun missingSession(session: PlaybackSessionRef): DomainResult.Failure =
        DomainResult.Failure(PlaybackError.MissingSession("Playback session ${session.id.value} was not found."))

    private fun closedOrMissingSession(session: PlaybackSessionRef): DomainResult<Unit> =
        if (lastClosedSessionRef == session) DomainResult.Success(Unit) else missingSession(session)

    private fun reporterUnsupported(): DomainResult.Failure =
        DomainResult.Failure(PlaybackError.ReporterUnsupported("Playback reporter is not available for this session."))

    private suspend fun recordStartFailure(
        state: PlaybackSessionState,
        position: Duration,
        error: PlaybackError,
    ): DomainResult.Failure {
        installMutex.withLock {
            val current = activeSession
            if (current?.ref == state.ref) {
                activeSession = current.copy(
                    lastKnownPosition = if (current.progressed) current.lastKnownPosition else position,
                    startFailure = if (current.started) current.startFailure else error,
                )
            }
        }
        return DomainResult.Failure(error)
    }

    private fun invalidateConfirmationFor(session: PlaybackSessionRef) {
        var jobToCancel: Job? = null
        confirmationControl.update { current ->
            val invalidateEnqueue = current.inFlightEnqueueSession == session
            val cancelActive = current.activeConfirmationSession == session
            if (!invalidateEnqueue && !cancelActive) {
                jobToCancel = null
                current
            } else {
                jobToCancel = if (cancelActive) current.activeConfirmationJob else null
                current.copy(
                    inFlightEnqueueInvalidated = if (invalidateEnqueue) true else current.inFlightEnqueueInvalidated,
                    activeConfirmationSession = if (cancelActive) null else current.activeConfirmationSession,
                    activeConfirmationJob = if (cancelActive) null else current.activeConfirmationJob,
                )
            }
        }
        jobToCancel?.cancel()
    }

    private fun invalidateAllConfirmations() {
        var jobToCancel: Job? = null
        confirmationControl.update { current ->
            val invalidateEnqueue = current.inFlightEnqueueSession != null
            val cancelActive = current.activeConfirmationJob != null
            if (!invalidateEnqueue && !cancelActive) {
                jobToCancel = null
                current
            } else {
                jobToCancel = current.activeConfirmationJob
                current.copy(
                    inFlightEnqueueInvalidated = if (invalidateEnqueue) true else current.inFlightEnqueueInvalidated,
                    activeConfirmationSession = null,
                    activeConfirmationJob = null,
                )
            }
        }
        jobToCancel?.cancel()
    }

    private fun clearInFlightEnqueue(session: PlaybackSessionRef) {
        confirmationControl.update { current ->
            if (current.inFlightEnqueueSession == session) {
                current.copy(
                    inFlightEnqueueSession = null,
                    inFlightEnqueueInvalidated = false,
                )
            } else {
                current
            }
        }
    }

    private fun beginInFlightProgress(state: PlaybackSessionState) {
        progressProducers.update { map ->
            val existing = map[state.clientPlaybackSessionId]
            val updated = existing?.copy(inFlightProgressCount = existing.inFlightProgressCount + 1)
                ?: ProgressProducerLifecycle(
                    serverId = state.mediaRef.serverId,
                    userId = state.userId,
                    mediaId = state.mediaRef.mediaId,
                    inFlightProgressCount = 1,
                    stopCommitted = false,
                )
            map + (state.clientPlaybackSessionId to updated)
        }
    }

    private suspend fun finishInFlightProgress(clientPlaybackSessionId: String) {
        var toRelease: ProgressProducerLifecycle? = null
        progressProducers.update { map ->
            val existing = map[clientPlaybackSessionId] ?: run {
                toRelease = null
                return@update map
            }
            val remaining = (existing.inFlightProgressCount - 1).coerceAtLeast(0)
            if (remaining == 0) {
                toRelease = if (existing.stopCommitted) existing else null
                map - clientPlaybackSessionId
            } else {
                toRelease = null
                map + (clientPlaybackSessionId to existing.copy(inFlightProgressCount = remaining))
            }
        }
        toRelease?.let { lifecycle ->
            withContext(NonCancellable) {
                stopSink?.releaseSession(
                    serverId = lifecycle.serverId,
                    userId = lifecycle.userId,
                    mediaId = lifecycle.mediaId,
                    clientPlaybackSessionId = clientPlaybackSessionId,
                )
            }
        }
    }

    private suspend fun markStopCommittedForProducer(state: PlaybackSessionState) {
        var releaseImmediately = false
        progressProducers.update { map ->
            val existing = map[state.clientPlaybackSessionId]
            if (existing == null || existing.inFlightProgressCount == 0) {
                releaseImmediately = true
                if (existing == null) map else map - state.clientPlaybackSessionId
            } else {
                releaseImmediately = false
                map + (state.clientPlaybackSessionId to existing.copy(stopCommitted = true))
            }
        }
        if (releaseImmediately) {
            withContext(NonCancellable) {
                stopSink?.releaseSession(
                    serverId = state.mediaRef.serverId,
                    userId = state.userId,
                    mediaId = state.mediaRef.mediaId,
                    clientPlaybackSessionId = state.clientPlaybackSessionId,
                )
            }
        }
    }

    private data class ConfirmationControlState(
        val inFlightEnqueueSession: PlaybackSessionRef? = null,
        val inFlightEnqueueInvalidated: Boolean = false,
        val activeConfirmationSession: PlaybackSessionRef? = null,
        val activeConfirmationJob: Job? = null,
    )

    private data class ProgressProducerLifecycle(
        val serverId: ServerId,
        val userId: UserId,
        val mediaId: MediaId,
        val inFlightProgressCount: Int = 0,
        val stopCommitted: Boolean = false,
    )

    private inline fun DatasourceResult<Unit>.mapReporterResult(onSuccess: () -> Unit): DomainResult<Unit> = when (this) {
        is DatasourceResult.Success -> {
            onSuccess()
            DomainResult.Success(Unit)
        }
        is DatasourceResult.Failure -> DomainResult.Failure(error.toPlaybackError())
    }

    private data class PlaybackSessionState(
        val ref: PlaybackSessionRef,
        val clientPlaybackSessionId: String,
        val mediaRef: MediaRef,
        val userId: UserId,
        val media: PlayerMedia,
        val reporter: DatasourcePlaybackReporter?,
        val playSessionId: String?,
        val mediaSourceId: String?,
        val resumePosition: PlaybackPosition?,
        val serverDeletionEpoch: Long?,
        val lastKnownPosition: Duration?,
        val lastProgressReportedAt: Duration?,
        val lastProgressReport: PlaybackProgressReportState?,
        val progressed: Boolean,
        val started: Boolean,
        val startFailure: PlaybackError?,
    )

    private data class PlaybackProgressReportState(
        val position: Duration,
        val reason: PlaybackProgressReportReason,
        val isPaused: Boolean,
    )
}

@OptIn(ExperimentalUuidApi::class)
private fun randomClientPlaybackSessionId(): String = Uuid.random().toString()

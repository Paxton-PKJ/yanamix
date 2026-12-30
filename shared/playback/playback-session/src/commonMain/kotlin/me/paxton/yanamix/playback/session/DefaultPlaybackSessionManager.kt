package me.paxton.yanamix.playback.session

import kotlin.time.Duration
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStartReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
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
    private var activeSession: PlaybackSessionState? = null
    private var lastClosedSessionRef: PlaybackSessionRef? = null
    private var activeConfirmationJob: Job? = null

    override suspend fun prepare(request: PlaybackSessionPrepareRequest): DomainResult<PreparedPlaybackSession> {
        // Switching/replacing sessions immediately cancels any previous natural-completion
        // confirmation wait so the old session stops waiting without affecting its persisted stop.
        activeConfirmationJob?.cancel()
        // 替换旧会话：stop 失败也丢弃旧会话，不阻断新会话。旧行为（失败即返回、旧会话保留）会让此后每次 prepare
        // 重试同一个必败的 stop（例如 token 已撤销），本单例在进程内永远无法再播放。失败原因经
        // replacedSessionStopFailure 交给调用方记录，不静默吞掉。见 docs/architecture/playback.md 与
        // docs/adr/d3cb0e70-606e-4deb-a370-1a83b60f53c8-playback-action-failure-and-session-replacement.md。
        val replacedSessionStopFailure = activeSession
            ?.let { previous -> closeForReplacement(previous) as? DomainResult.Failure }
            ?.error
        activeSession = null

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
            lastKnownPosition = request.resumePosition?.position,
            lastProgressReportedAt = null,
            lastProgressReport = null,
            progressed = false,
            started = false,
            startFailure = null,
        )
        return DomainResult.Success(
            PreparedPlaybackSession(
                ref = sessionRef,
                media = request.media,
                resumePosition = request.resumePosition,
                replacedSessionStopFailure = replacedSessionStopFailure,
            )
        )
    }

    override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
        val state = activeSessionFor(session) ?: return missingSession(session)
        if (state.started) {
            return DomainResult.Success(Unit)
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
                if (activeSession?.ref == state.ref) {
                    activeSession = state.copy(
                        started = true,
                        startFailure = null,
                        lastKnownPosition = position,
                        lastProgressReportedAt = reportClock.now(),
                    )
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
        val state = activeSessionFor(session) ?: return missingSession(session)
        val now = reportClock.now()
        if (reason == PlaybackProgressReportReason.Periodic && !shouldReportPeriodicProgress(state, now)) {
            activeSession = state.copy(lastKnownPosition = position, progressed = true)
            return DomainResult.Success(Unit)
        }
        val progressReport = PlaybackProgressReportState(position, reason, isPaused)
        if (reason == PlaybackProgressReportReason.Checkpoint && progressReport == state.lastProgressReport) {
            activeSession = state.copy(lastKnownPosition = position, progressed = true)
            return DomainResult.Success(Unit)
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
        )
        val result = try {
            progressSink?.enqueue(report, state.clientPlaybackSessionId)?.let { domainResult ->
                return when (domainResult) {
                    is DomainResult.Success -> {
                        if (activeSession?.ref == state.ref) {
                            activeSession = state.copy(
                                lastKnownPosition = position,
                                lastProgressReportedAt = now,
                                lastProgressReport = progressReport,
                                progressed = true,
                            )
                        }
                        domainResult
                    }
                    is DomainResult.Failure -> domainResult
                }
            }
            val reporter = state.reporter ?: return reporterUnsupported()
            reporter.reportProgress(report)
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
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
            if (activeSession?.ref == state.ref) {
                activeSession = state.copy(
                    lastKnownPosition = position,
                    lastProgressReportedAt = now,
                    lastProgressReport = progressReport,
                    progressed = true,
                )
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
        val state = activeSessionFor(session) ?: run {
            if (lastClosedSessionRef == session) {
                activeConfirmationJob?.cancel()
            }
            return closedOrMissingSession(session)
        }
        if (!shouldReportStop(state)) {
            if (activeSession?.ref == state.ref) {
                activeSession = null
            }
            lastClosedSessionRef = state.ref
            return DomainResult.Success(Unit)
        }
        val position = state.lastKnownPosition ?: state.resumePosition?.position ?: Duration.ZERO
        return stopStartedState(
            state = state,
            position = position,
            removeWhenStopped = true,
            awaitServerConfirmation = false,
        )
    }

    private fun nextSessionId(): PlaybackSessionId {
        sessionIdFactory?.let { return it() }
        return PlaybackSessionId(randomClientPlaybackSessionId())
    }

    private suspend fun closeForReplacement(state: PlaybackSessionState): DomainResult<Unit> {
        if (!shouldReportStop(state)) {
            activeSession = null
            return DomainResult.Success(Unit)
        }
        val position = state.lastKnownPosition ?: state.resumePosition?.position ?: Duration.ZERO
        return stopStartedState(
            state = state,
            position = position,
            removeWhenStopped = true,
            awaitServerConfirmation = false,
        )
    }

    private suspend fun stopStartedSession(
        session: PlaybackSessionRef,
        position: Duration,
        removeWhenStopped: Boolean,
        awaitServerConfirmation: Boolean,
    ): DomainResult<Unit> {
        val state = activeSessionFor(session) ?: return closedOrMissingSession(session)
        if (!shouldReportStop(state)) {
            activeSession = null
            lastClosedSessionRef = state.ref
            return state.startFailure?.let { DomainResult.Failure(it) } ?: DomainResult.Success(Unit)
        }
        return stopStartedState(
            state = state,
            position = position,
            removeWhenStopped = removeWhenStopped,
            awaitServerConfirmation = awaitServerConfirmation,
        )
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

    private suspend fun stopStartedState(
        state: PlaybackSessionState,
        position: Duration,
        removeWhenStopped: Boolean,
        awaitServerConfirmation: Boolean,
    ): DomainResult<Unit> {
        val report = PlaybackStopReport(
            serverId = state.mediaRef.serverId,
            userId = state.userId,
            mediaId = state.mediaRef.mediaId,
            position = position,
            duration = state.media.duration,
            playSessionId = state.playSessionId,
            mediaSourceId = state.mediaSourceId,
        )
        val updateSessionStateAfterStop: () -> Unit = {
            if (removeWhenStopped) {
                if (activeSession?.ref == state.ref) {
                    activeSession = null
                }
                lastClosedSessionRef = state.ref
            } else if (activeSession?.ref == state.ref) {
                activeSession = state.copy(lastKnownPosition = position)
            }
        }
        if (stopSink != null) {
            val receipt = try {
                when (
                    val enqueueResult = stopSink.enqueue(
                        report = report,
                        clientPlaybackSessionId = state.clientPlaybackSessionId,
                        expectConfirmation = awaitServerConfirmation,
                    )
                ) {
                    is DomainResult.Success -> {
                        // Queue mode: local enqueue drives local effective projection only; remote
                        // reconciliation (DataChangeEvent.PlaybackProgressChanged) is emitted by
                        // PendingOperationSynchronizer after completeStop commits.
                        updateSessionStateAfterStop()
                        enqueueResult.value
                    }
                    is DomainResult.Failure -> return enqueueResult
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                return DomainResult.Failure(
                    PlaybackError.StorageFailure(
                        message = "Playback stop storage failure." + (error.message?.let { ": $it" } ?: ""),
                        cause = error.message,
                    ),
                )
            }
            if (!awaitServerConfirmation) {
                return DomainResult.Success(Unit)
            }
            return try {
                coroutineScope {
                    val confirmationDeferred = async { stopSink.awaitConfirmation(receipt) }
                    activeConfirmationJob = confirmationDeferred
                    try {
                        confirmationDeferred.await()
                    } catch (cancellation: CancellationException) {
                        // Distinguish outer coroutine cancellation (rethrow) from session
                        // replacement/close cancelling only this confirmation wait.
                        currentCoroutineContext().ensureActive()
                        DomainResult.Failure(
                            PlaybackError.MissingSession(
                                "Playback session ${state.ref.id.value} was closed or replaced while awaiting stop confirmation.",
                            ),
                        )
                    } finally {
                        if (activeConfirmationJob === confirmationDeferred) {
                            activeConfirmationJob = null
                        }
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                DomainResult.Failure(
                    PlaybackError.NetworkFailure(
                        message = "Playback stop confirmation failed." + (error.message?.let { ": $it" } ?: ""),
                        cause = error.message,
                    ),
                )
            }
        }
        val reporter = state.reporter ?: return reporterUnsupported()
        return reporter.reportStop(report).mapReporterResult {
            updateSessionStateAfterStop()
            // 无队列直接上报路径：远端 stop 已成功，广播刷新事件由订阅方重读远端状态（见 ADR-0041）。
            dataChangeBus?.emit(DataChangeEvent.PlaybackProgressChanged(state.mediaRef))
        }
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

    private fun recordStartFailure(
        state: PlaybackSessionState,
        position: Duration,
        error: PlaybackError,
    ): DomainResult.Failure {
        activeSession = state.copy(
            lastKnownPosition = position,
            startFailure = error,
        )
        return DomainResult.Failure(error)
    }

    private fun DatasourceResult<Unit>.mapReporterResult(onSuccess: () -> Unit): DomainResult<Unit> = when (this) {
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

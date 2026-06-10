package me.paxton.yanamix.playback.session

import kotlin.time.Duration
import me.paxton.yanamix.datasource.api.DatasourceError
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
import me.paxton.yanamix.videoplayer.api.PlayerMedia

class DefaultPlaybackSessionManager(
    private val sessionIdFactory: (() -> PlaybackSessionId)? = null,
    private val reportingPolicy: PlaybackReportingPolicy = PlaybackReportingPolicy(),
    private val reportClock: PlaybackReportClock = PlaybackReportClock.monotonic(),
) : PlaybackSessionManager {
    private var activeSession: PlaybackSessionState? = null
    private var nextSessionNumber: Long = 0

    override suspend fun prepare(request: PlaybackSessionPrepareRequest): DomainResult<PreparedPlaybackSession> {
        val previous = activeSession
        if (previous != null) {
            val closeResult = closeForReplacement(previous)
            if (closeResult is DomainResult.Failure) return closeResult
        }

        val sessionRef = PlaybackSessionRef(nextSessionId())
        activeSession = PlaybackSessionState(
            ref = sessionRef,
            mediaRef = request.ref,
            userId = request.userId,
            media = request.media,
            reporter = request.reporter,
            playSessionId = request.playSessionId,
            mediaSourceId = request.mediaSourceId,
            resumePosition = request.resumePosition,
            lastKnownPosition = request.resumePosition?.position,
            lastProgressReportedAt = null,
            started = false,
        )
        return DomainResult.Success(
            PreparedPlaybackSession(
                ref = sessionRef,
                media = request.media,
                resumePosition = request.resumePosition,
            )
        )
    }

    override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
        val state = activeSessionFor(session) ?: return missingSession(session)
        val reporter = state.reporter ?: return reporterUnsupported()
        return reporter.reportStart(
            PlaybackStartReport(
                serverId = state.mediaRef.serverId,
                userId = state.userId,
                mediaId = state.mediaRef.mediaId,
                position = position,
                playSessionId = state.playSessionId,
                mediaSourceId = state.mediaSourceId,
            )
        ).mapReporterResult {
            activeSession = state.copy(
                started = true,
                lastKnownPosition = position,
                lastProgressReportedAt = reportClock.now(),
            )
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
            activeSession = state.copy(lastKnownPosition = position)
            return DomainResult.Success(Unit)
        }
        val reporter = state.reporter ?: return reporterUnsupported()
        return reporter.reportProgress(
            PlaybackProgressReport(
                serverId = state.mediaRef.serverId,
                userId = state.userId,
                mediaId = state.mediaRef.mediaId,
                position = position,
                duration = state.media.duration,
                isPaused = isPaused,
                playSessionId = state.playSessionId,
                mediaSourceId = state.mediaSourceId,
            )
        ).mapReporterResult {
            activeSession = state.copy(lastKnownPosition = position, lastProgressReportedAt = now)
        }
    }

    override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        stopStartedSession(session, position, removeWhenStopped = true)

    override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        stopStartedSession(session, position, removeWhenStopped = true)

    override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> {
        val state = activeSessionFor(session) ?: return missingSession(session)
        if (!state.started) {
            activeSession = null
            return DomainResult.Success(Unit)
        }
        val position = state.lastKnownPosition ?: state.resumePosition?.position ?: Duration.ZERO
        return stopStartedState(state, position, removeWhenStopped = true)
    }

    private fun nextSessionId(): PlaybackSessionId {
        sessionIdFactory?.let { return it() }
        nextSessionNumber += 1
        return PlaybackSessionId("playback-session-$nextSessionNumber")
    }

    private suspend fun closeForReplacement(state: PlaybackSessionState): DomainResult<Unit> {
        if (!state.started) {
            activeSession = null
            return DomainResult.Success(Unit)
        }
        val position = state.lastKnownPosition ?: state.resumePosition?.position ?: Duration.ZERO
        return stopStartedState(state, position, removeWhenStopped = true)
    }

    private suspend fun stopStartedSession(
        session: PlaybackSessionRef,
        position: Duration,
        removeWhenStopped: Boolean,
    ): DomainResult<Unit> {
        val state = activeSessionFor(session) ?: return missingSession(session)
        if (!state.started) {
            activeSession = null
            return DomainResult.Success(Unit)
        }
        return stopStartedState(state, position, removeWhenStopped)
    }

    private suspend fun stopStartedState(
        state: PlaybackSessionState,
        position: Duration,
        removeWhenStopped: Boolean,
    ): DomainResult<Unit> {
        val reporter = state.reporter ?: return reporterUnsupported()
        return reporter.reportStop(
            PlaybackStopReport(
                serverId = state.mediaRef.serverId,
                userId = state.userId,
                mediaId = state.mediaRef.mediaId,
                position = position,
                duration = state.media.duration,
                playSessionId = state.playSessionId,
                mediaSourceId = state.mediaSourceId,
            )
        ).mapReporterResult {
            activeSession = if (removeWhenStopped) null else state.copy(lastKnownPosition = position)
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

    private fun reporterUnsupported(): DomainResult.Failure =
        DomainResult.Failure(PlaybackError.ReporterUnsupported("Playback reporter is not available for this session."))

    private fun DatasourceResult<Unit>.mapReporterResult(onSuccess: () -> Unit): DomainResult<Unit> = when (this) {
        is DatasourceResult.Success -> {
            onSuccess()
            DomainResult.Success(Unit)
        }
        is DatasourceResult.Failure -> DomainResult.Failure(error.toPlaybackError())
    }

    private fun DatasourceError.toPlaybackError(): PlaybackError = when (this) {
        is DatasourceError.AuthenticationFailed,
        is DatasourceError.InvalidSession,
        is DatasourceError.PermissionDenied,
        -> PlaybackError.AuthenticationExpired(message)
        is DatasourceError.NetworkFailure -> PlaybackError.NetworkFailure(message, cause)
        is DatasourceError.ResponseFailure -> PlaybackError.ResponseFailure(message)
        is DatasourceError.Unsupported -> PlaybackError.ReporterUnsupported(message)
    }

    private data class PlaybackSessionState(
        val ref: PlaybackSessionRef,
        val mediaRef: MediaRef,
        val userId: UserId,
        val media: PlayerMedia,
        val reporter: DatasourcePlaybackReporter?,
        val playSessionId: String?,
        val mediaSourceId: String?,
        val resumePosition: PlaybackPosition?,
        val lastKnownPosition: Duration?,
        val lastProgressReportedAt: Duration?,
        val started: Boolean,
    )
}

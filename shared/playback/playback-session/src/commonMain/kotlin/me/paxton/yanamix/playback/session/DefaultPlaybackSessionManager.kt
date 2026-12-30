package me.paxton.yanamix.playback.session

import kotlin.time.Duration
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
) : PlaybackSessionManager {
    private val installMutex = Mutex()
    private var prepareGeneration: Long = 0
    private var activeSession: PlaybackSessionState? = null
    private var lastClosedSessionRef: PlaybackSessionRef? = null
    private var nextSessionNumber: Long = 0

    override suspend fun prepare(request: PlaybackSessionPrepareRequest): DomainResult<PreparedPlaybackSession> {
        val (myGeneration, previous) = installMutex.withLock {
            val preValidationError = request.validateBeforeInstall?.invoke()
            if (preValidationError != null) {
                return DomainResult.Failure(preValidationError)
            }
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
            activeSession = PlaybackSessionState(
                ref = sessionRef,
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
                started = false,
                startFailure = null,
            )
            DomainResult.Success(
                PreparedPlaybackSession(
                    ref = sessionRef,
                    media = request.media,
                    resumePosition = request.resumePosition,
                    replacedSessionStopFailure = replacedSessionStopFailure,
                )
            )
        }
    }

    override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
        val state = activeSessionFor(session) ?: return missingSession(session)
        if (state.started) {
            return DomainResult.Success(Unit)
        }
        val reporter = state.reporter ?: return recordStartFailure(
            state,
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
            is DatasourceResult.Failure -> recordStartFailure(state, result.error.toPlaybackError())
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
        val progressReport = PlaybackProgressReportState(position, reason, isPaused)
        if (reason == PlaybackProgressReportReason.Checkpoint && progressReport == state.lastProgressReport) {
            activeSession = state.copy(lastKnownPosition = position)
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
            serverDeletionEpoch = state.serverDeletionEpoch,
        )
        val result = try {
            progressSink?.enqueue(report)?.let { domainResult ->
                return when (domainResult) {
                    is DomainResult.Success -> {
                        if (activeSession?.ref == state.ref) {
                            activeSession = state.copy(
                                lastKnownPosition = position,
                                lastProgressReportedAt = now,
                                lastProgressReport = progressReport,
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
                )
            }
        }
    }

    override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        stopStartedSession(session, position, removeWhenStopped = true)

    override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        stopStartedSession(session, position, removeWhenStopped = true)

    override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> {
        val (state, claimGeneration) = installMutex.withLock {
            val current = activeSessionFor(session) ?: return closedOrMissingSession(session)
            if (!current.started) {
                activeSession = null
                lastClosedSessionRef = current.ref
                return DomainResult.Success(Unit)
            }
            activeSession = null
            current to prepareGeneration
        }
        val position = state.lastKnownPosition ?: state.resumePosition?.position ?: Duration.ZERO
        val result = stopStartedState(state, position, removeWhenStopped = true, updateLastClosedOnSuccess = false)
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
        return result
    }

    private fun nextSessionId(): PlaybackSessionId {
        sessionIdFactory?.let { return it() }
        nextSessionNumber += 1
        return PlaybackSessionId("playback-session-$nextSessionNumber")
    }

    private suspend fun closeForReplacement(state: PlaybackSessionState): DomainResult<Unit> {
        if (!state.started) {
            if (activeSession?.ref == state.ref) {
                activeSession = null
            }
            return DomainResult.Success(Unit)
        }
        val position = state.lastKnownPosition ?: state.resumePosition?.position ?: Duration.ZERO
        return stopStartedState(state, position, removeWhenStopped = true, updateLastClosedOnSuccess = false)
    }

    private suspend fun stopStartedSession(
        session: PlaybackSessionRef,
        position: Duration,
        removeWhenStopped: Boolean,
    ): DomainResult<Unit> {
        val state = installMutex.withLock {
            val current = activeSessionFor(session) ?: return closedOrMissingSession(session)
            if (!current.started) {
                activeSession = null
                lastClosedSessionRef = current.ref
                return current.startFailure?.let { DomainResult.Failure(it) } ?: DomainResult.Success(Unit)
            }
            if (removeWhenStopped) {
                // Claim terminal stop ownership synchronously before the remote HTTP call so a
                // concurrent prepare() neither stalls on this HTTP stop nor sends a duplicate
                // closeForReplacement() stop at an older position.
                activeSession = null
                lastClosedSessionRef = current.ref
            }
            current
        }
        return stopStartedState(state, position, removeWhenStopped, updateLastClosedOnSuccess = false)
    }

    private suspend fun stopStartedState(
        state: PlaybackSessionState,
        position: Duration,
        removeWhenStopped: Boolean,
        updateLastClosedOnSuccess: Boolean = true,
    ): DomainResult<Unit> {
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
        val onSuccess: () -> Unit = {
            if (removeWhenStopped) {
                if (activeSession?.ref == state.ref) {
                    activeSession = null
                }
                if (updateLastClosedOnSuccess) {
                    lastClosedSessionRef = state.ref
                }
            } else if (activeSession?.ref == state.ref) {
                activeSession = state.copy(lastKnownPosition = position)
            }
            // 播放结束（看完 / 中途停 / 关闭）后广播：本层无法判定 watched 真值（服务端按阈值判定），
            // 故只通知“该 ref 的播放进度/继续观看条目可能已变”，由订阅方重读，不伪造 watched 布尔（见 ADR-0041）。
            dataChangeBus?.emit(DataChangeEvent.PlaybackProgressChanged(state.mediaRef))
        }
        val result = try {
            stopSink?.enqueue(report)?.let { domainResult ->
                return when (domainResult) {
                    is DomainResult.Success -> {
                        onSuccess()
                        domainResult
                    }
                    is DomainResult.Failure -> domainResult
                }
            }
            val reporter = state.reporter ?: return reporterUnsupported()
            reporter.reportStop(report)
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            return DomainResult.Failure(
                PlaybackError.StorageFailure(
                    message = "Playback stop storage failure." + (error.message?.let { ": $it" } ?: ""),
                    cause = error.message,
                ),
            )
        }
        return result.mapReporterResult(onSuccess)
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
        error: PlaybackError,
    ): DomainResult.Failure {
        if (activeSession?.ref == state.ref) {
            activeSession = state.copy(startFailure = error)
        }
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
        val started: Boolean,
        val startFailure: PlaybackError?,
    )

    private data class PlaybackProgressReportState(
        val position: Duration,
        val reason: PlaybackProgressReportReason,
        val isPaused: Boolean,
    )
}

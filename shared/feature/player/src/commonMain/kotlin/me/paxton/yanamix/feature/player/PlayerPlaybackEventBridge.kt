package me.paxton.yanamix.feature.player

import kotlin.time.Duration
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

class PlayerPlaybackEventBridge(
    private val playbackUseCase: PlaybackUseCase,
    private val session: PlaybackSessionRef,
    private val ref: MediaRef,
    private val trackSelectionRepository: TrackSelectionRepository,
    initialPosition: Duration = Duration.ZERO,
) {
    private var currentPosition: Duration = initialPosition
    private var started: Boolean = false
    private var playingObserved: Boolean = false
    private var terminalReported: Boolean = false

    // 播放上报全程发生在播放器内，故在本桥的两个公开入口（onEvent / close）统一绑定播放器页面归属，
    // 使上报链路（PlaybackUseCase → EmbyPlaybackReporter → HTTP）的日志自动带上「播放器」
    // （ADR-0048 决策 15）。
    //
    // 为什么绑在方法入口而非某个作用域：播放器是覆盖层、不入标签栈，事件流由 PlayerRoute 的
    // LaunchedEffect（组合作用域）驱动，拿不到壳层 entryHolder 的自动注入路径；而这两个方法是所有
    // 上报的唯一必经之处，在此包裹即可全覆盖，且不必改动调用方。
    internal data class BridgeEventOutcome(
        val result: DomainResult<Unit>,
        val completionReported: Boolean = false,
    )

    suspend fun onEvent(event: PlayerEvent): DomainResult<Unit> = onEventWithOutcome(event).result

    internal suspend fun onEventWithOutcome(event: PlayerEvent): BridgeEventOutcome = withPageScope(PlayerPageScope) {
        if (event is PlayerEvent.PlaybackCompleted) {
            if (terminalReported) {
                BridgeEventOutcome(
                    result = DomainResult.Success(Unit),
                    completionReported = false,
                )
            } else {
                terminalReported = true
                BridgeEventOutcome(
                    result = playbackUseCase.reportCompleted(session, currentPosition),
                    completionReported = true,
                )
            }
        } else {
            BridgeEventOutcome(
                result = dispatchEvent(event),
                completionReported = false,
            )
        }
    }

    private suspend fun dispatchEvent(event: PlayerEvent): DomainResult<Unit> = when (event) {
        is PlayerEvent.PositionChanged -> {
            currentPosition = event.position.position
            if ((started || playingObserved) && !terminalReported) {
                playbackUseCase.reportProgress(
                    session = session,
                    position = currentPosition,
                    reason = PlaybackProgressReason.Periodic,
                    isPaused = false,
                )
            } else {
                DomainResult.Success(Unit)
            }
        }
        is PlayerEvent.SeekCompleted -> reportPositionCheckpoint(event.position.position, isPaused = false)
        is PlayerEvent.PauseCheckpoint -> reportPositionCheckpoint(event.position.position, isPaused = true)
        is PlayerEvent.StateChanged -> when (event.to) {
            PlayerState.Playing -> {
                // Remember that playback reached Playing even when the start request failed. Progress
                // after that point is still a real user intent and must enter the local-first queue.
                playingObserved = true
                reportStartedOnce()
            }
            PlayerState.Paused -> reportProgressCheckpoint(isPaused = true)
            PlayerState.Stopped -> reportStoppedOnce()
            else -> DomainResult.Success(Unit)
        }
        is PlayerEvent.PlaybackCompleted -> reportCompletedOnce()
        is PlayerEvent.TracksChanged -> persistUserTrackSelection(event)
        is PlayerEvent.BufferingChanged,
        is PlayerEvent.SourceChanged,
        is PlayerEvent.SurfaceChanged,
        is PlayerEvent.SpeedChanged,
        is PlayerEvent.FirstFrameRendered,
        is PlayerEvent.ErrorOccurred,
        is PlayerEvent.ActionFailed,
        -> DomainResult.Success(Unit)
    }

    suspend fun close(): DomainResult<Unit> = withPageScope(PlayerPageScope) {
        closeInner()
    }

    private suspend fun closeInner(): DomainResult<Unit> {
        if (terminalReported) return DomainResult.Success(Unit)
        terminalReported = true
        return playbackUseCase.close(session)
    }

    // Player-internal track changes are a valid selection origin (see ADR-0023). Only persist when
    // the user actively switched tracks (origin == User); selection ids are datasource ids at the
    // event boundary, so they can be written straight to the repository.
    private suspend fun persistUserTrackSelection(event: PlayerEvent.TracksChanged): DomainResult<Unit> {
        if (event.origin != TrackChangeOrigin.User) {
            return DomainResult.Success(Unit)
        }
        return trackSelectionRepository.set(
            ref = ref,
            selection = UserTrackSelection(
                videoTrackId = event.selected.videoTrackId,
                audioTrackId = event.selected.audioTrackId,
                subtitleTrackId = event.selected.subtitleTrackId,
            ),
        )
    }

    private suspend fun reportStartedOnce(): DomainResult<Unit> {
        if (started || terminalReported) return DomainResult.Success(Unit)
        return when (val result = playbackUseCase.reportStarted(session, currentPosition)) {
            is DomainResult.Success -> {
                started = true
                result
            }
            is DomainResult.Failure -> result
        }
    }

    private suspend fun reportStoppedOnce(): DomainResult<Unit> {
        if (terminalReported) return DomainResult.Success(Unit)
        terminalReported = true
        return playbackUseCase.reportStopped(session, currentPosition)
    }

    private suspend fun reportProgressCheckpoint(isPaused: Boolean): DomainResult<Unit> {
        if ((!started && !playingObserved) || terminalReported) return DomainResult.Success(Unit)
        return playbackUseCase.reportProgress(
            session = session,
            position = currentPosition,
            reason = PlaybackProgressReason.Checkpoint,
            isPaused = isPaused,
        )
    }

    private suspend fun reportPositionCheckpoint(
        position: Duration,
        isPaused: Boolean,
    ): DomainResult<Unit> {
        currentPosition = position
        return reportProgressCheckpoint(isPaused)
    }

    private suspend fun reportCompletedOnce(): DomainResult<Unit> {
        if (terminalReported) return DomainResult.Success(Unit)
        terminalReported = true
        return playbackUseCase.reportCompleted(session, currentPosition)
    }
}

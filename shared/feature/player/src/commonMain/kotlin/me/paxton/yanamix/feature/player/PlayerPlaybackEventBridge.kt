package me.paxton.yanamix.feature.player

import kotlin.time.Duration
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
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
    private var terminalReported: Boolean = false

    suspend fun onEvent(event: PlayerEvent): DomainResult<Unit> = when (event) {
        is PlayerEvent.PositionChanged -> {
            currentPosition = event.position.position
            if (started && !terminalReported) {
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
            PlayerState.Playing -> reportStartedOnce()
            PlayerState.Paused -> reportProgressCheckpoint(isPaused = true)
            PlayerState.Stopped -> reportStoppedOnce()
            else -> DomainResult.Success(Unit)
        }
        PlayerEvent.PlaybackCompleted -> reportCompletedOnce()
        is PlayerEvent.TracksChanged -> persistUserTrackSelection(event)
        is PlayerEvent.BufferingChanged,
        is PlayerEvent.SourceChanged,
        is PlayerEvent.SurfaceChanged,
        PlayerEvent.FirstFrameRendered,
        is PlayerEvent.ErrorOccurred,
        -> DomainResult.Success(Unit)
    }

    suspend fun close(): DomainResult<Unit> {
        if (terminalReported) return DomainResult.Success(Unit)
        terminalReported = true
        return playbackUseCase.close(session)
    }

    // Player-internal track changes are a valid selection origin (see ADR-0023). Only persist when
    // the user actively switched tracks (origin == User) and every selected id mapped back to a
    // datasource id; an unmapped id (mpv runtime-discovered track) would corrupt the stored value.
    private suspend fun persistUserTrackSelection(event: PlayerEvent.TracksChanged): DomainResult<Unit> {
        if (event.origin != TrackChangeOrigin.User || event.containsUnmappedTracks) {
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
        if (!started || terminalReported) return DomainResult.Success(Unit)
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

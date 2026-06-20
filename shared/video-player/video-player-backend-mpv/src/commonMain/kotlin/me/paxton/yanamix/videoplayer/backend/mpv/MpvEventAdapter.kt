package me.paxton.yanamix.videoplayer.backend.mpv

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transform
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

/**
 * Maps native mpv callbacks/properties after they have been emitted as [MpvEngineEvent].
 * Engine wakeup callbacks should only publish to [MpvEngine.events]; this adapter moves
 * event interpretation onto [eventDispatcher] so render/native callback threads do not run
 * playback reporting collectors.
 */
internal class MpvEventAdapter(
    private val engine: MpvEngine,
    private val initialState: () -> PlayerState = { PlayerState.Idle },
    private val errorMapper: MpvErrorMapper = MpvErrorMapper(),
    private val currentLoadRequest: () -> MpvLoadRequest? = { null },
    eventDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val events: Flow<PlayerEvent> = flow {
        var currentState = initialState()

        engine.events.transform { event ->
            when (event) {
                is MpvEngineEvent.Player -> {
                    currentState = event.event.applyTo(currentState)
                    emit(event.event)
                }
                is MpvEngineEvent.State -> {
                    if (event.state != currentState) {
                        emit(PlayerEvent.StateChanged(currentState, event.state))
                        currentState = event.state
                    }
                }
                is MpvEngineEvent.Position -> {
                    emit(PlayerEvent.PositionChanged(event.position))
                }
                is MpvEngineEvent.Buffering -> emit(PlayerEvent.BufferingChanged(event.buffering))
                is MpvEngineEvent.Tracks -> {
                    // Engine-sourced track events are mpv's own observation/auto-selection (System
                    // origin). Reverse-map mpv ordinals to datasource ids before leaving the backend.
                    val reverseMapped = currentLoadRequest()
                        ?.let { event.selected.toDatasourceSelection(it) }
                    emit(
                        PlayerEvent.TracksChanged(
                            tracks = event.tracks,
                            selected = reverseMapped?.selected ?: event.selected,
                            origin = TrackChangeOrigin.System,
                            containsUnmappedTracks = reverseMapped?.containsUnmappedTracks ?: false,
                        ),
                    )
                }
                is MpvEngineEvent.Source -> emit(PlayerEvent.SourceChanged(event.sourceId))
                is MpvEngineEvent.SeekCompleted -> {
                    emit(PlayerEvent.PositionChanged(event.position))
                    emit(PlayerEvent.SeekCompleted(event.position))
                }
                is MpvEngineEvent.EndFile -> {
                    if (event.position != null) {
                        emit(PlayerEvent.PositionChanged(event.position))
                    }
                    when (event.reason) {
                        MpvEndFileReason.Completed -> {
                            if (currentState != PlayerState.Completed) {
                                emit(PlayerEvent.StateChanged(currentState, PlayerState.Completed))
                                currentState = PlayerState.Completed
                            }
                            emit(PlayerEvent.PlaybackCompleted)
                        }
                        MpvEndFileReason.Stopped -> {
                            if (currentState != PlayerState.Stopped) {
                                emit(PlayerEvent.StateChanged(currentState, PlayerState.Stopped))
                                currentState = PlayerState.Stopped
                            }
                        }
                        MpvEndFileReason.Error -> {
                            if (currentState != PlayerState.Error) {
                                emit(PlayerEvent.StateChanged(currentState, PlayerState.Error))
                                currentState = PlayerState.Error
                            }
                            event.failure?.let { failure ->
                                emit(PlayerEvent.ErrorOccurred(errorMapper.map(failure)))
                            }
                        }
                    }
                }
                is MpvEngineEvent.Error -> {
                    if (currentState != PlayerState.Error) {
                        emit(PlayerEvent.StateChanged(currentState, PlayerState.Error))
                        currentState = PlayerState.Error
                    }
                    emit(PlayerEvent.ErrorOccurred(errorMapper.map(event.failure)))
                }
            }
        }.collect { event -> emit(event) }
    }.flowOn(eventDispatcher)

    private fun PlayerEvent.applyTo(currentState: PlayerState): PlayerState = when (this) {
        is PlayerEvent.StateChanged -> to
        PlayerEvent.PlaybackCompleted -> PlayerState.Completed
        is PlayerEvent.ErrorOccurred -> PlayerState.Error
        else -> currentState
    }
}

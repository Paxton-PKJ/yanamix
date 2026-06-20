package me.paxton.yanamix.videoplayer.api

sealed interface PlayerEvent {
    data class StateChanged(
        val from: PlayerState,
        val to: PlayerState,
    ) : PlayerEvent

    data class PositionChanged(
        val position: PlayerPosition,
    ) : PlayerEvent

    data class BufferingChanged(
        val buffering: PlayerBufferingState,
    ) : PlayerEvent

    data class TracksChanged(
        val tracks: PlayerTracks,
        val selected: SelectedTrackState,
        val origin: TrackChangeOrigin = TrackChangeOrigin.System,
        val containsUnmappedTracks: Boolean = false,
    ) : PlayerEvent

    data class SourceChanged(
        val sourceId: String,
    ) : PlayerEvent

    data class SeekCompleted(
        val position: PlayerPosition,
    ) : PlayerEvent

    data class PauseCheckpoint(
        val position: PlayerPosition,
    ) : PlayerEvent

    data class SurfaceChanged(
        val handle: PlayerSurfaceHandle?,
    ) : PlayerEvent

    data class ErrorOccurred(
        val error: PlayerError,
    ) : PlayerEvent

    data object PlaybackCompleted : PlayerEvent
}

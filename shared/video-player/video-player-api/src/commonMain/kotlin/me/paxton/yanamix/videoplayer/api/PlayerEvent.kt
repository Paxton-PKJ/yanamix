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

    /**
     * The player presented its first decoded video frame to the bound surface for the current load.
     * Distinct from the `Playing` state, which a backend may enter as soon as playback is *commanded*
     * (e.g. mpv emits file-loaded before its video output is configured). Consumers that must wait for
     * actual pixels on the surface — such as the desktop fullscreen overlay that masks mpv's stale
     * embedded-size swapchain until real frames arrive — should key off this event, not the state.
     */
    data object FirstFrameRendered : PlayerEvent

    data class ErrorOccurred(
        val error: PlayerError,
    ) : PlayerEvent

    data class SpeedChanged(
        val speed: PlaybackSpeed,
    ) : PlayerEvent

    data object PlaybackCompleted : PlayerEvent
}

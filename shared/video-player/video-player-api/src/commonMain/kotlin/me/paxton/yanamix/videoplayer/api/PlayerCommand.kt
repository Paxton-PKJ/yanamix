package me.paxton.yanamix.videoplayer.api

sealed interface PlayerCommand {
    data class Load(
        val media: PlayerMedia,
    ) : PlayerCommand

    data object Play : PlayerCommand
    data object Pause : PlayerCommand
    data object Stop : PlayerCommand

    data class Seek(
        val position: PlayerPosition,
    ) : PlayerCommand

    data class SelectAudioTrack(
        val trackId: String,
    ) : PlayerCommand

    data class SelectSubtitleTrack(
        val trackId: String?,
    ) : PlayerCommand

    data class SelectVideoTrack(
        val trackId: String,
    ) : PlayerCommand

    data class SelectSource(
        val sourceId: String,
    ) : PlayerCommand

    data class SetPlaybackSpeed(
        val speed: PlaybackSpeed,
    ) : PlayerCommand

    data class BindSurface(
        val request: PlayerSurfaceRequest,
    ) : PlayerCommand

    data class UnbindSurface(
        val handle: PlayerSurfaceHandle,
    ) : PlayerCommand

    data object Release : PlayerCommand
}

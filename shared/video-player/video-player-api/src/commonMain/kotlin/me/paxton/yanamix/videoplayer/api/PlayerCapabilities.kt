package me.paxton.yanamix.videoplayer.api

data class PlayerCapabilities(
    val supportsSeek: Boolean = true,
    val supportsMultipleAudioTracks: Boolean = false,
    val supportsMultipleSubtitleTracks: Boolean = false,
    val supportsExternalSubtitles: Boolean = false,
    val supportsVideoTrackSelection: Boolean = false,
    val supportsSourceSelection: Boolean = false,
    val supportsPlaybackSpeedChange: Boolean = false,
    val supportsStatsOverlay: Boolean = false,
    val supportsSurfaceBinding: Boolean = true,
    val playbackProfile: PlayerPlaybackProfile = PlayerPlaybackProfile(),
    val surfaceCapabilities: PlayerSurfaceCapabilities = PlayerSurfaceCapabilities(),
    val eventCapabilities: PlayerEventCapabilities = PlayerEventCapabilities(),
)

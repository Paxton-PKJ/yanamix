package me.paxton.yanamix.videoplayer.backend.fake

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities

class FakeMediaPlayerFactory(
    private val duration: Duration = 10.minutes,
) : MediaPlayerFactory {

    override val capabilities: PlayerCapabilities = PlayerCapabilities(
        supportsSeek = true,
        supportsMultipleAudioTracks = true,
        supportsMultipleSubtitleTracks = true,
        supportsVideoTrackSelection = true,
        supportsSourceSelection = true,
        supportsPlaybackSpeedChange = true,
        supportsSurfaceBinding = true,
    )

    override suspend fun createPlayer(): MediaPlayer = FakeMediaPlayer(duration = duration, capabilities = capabilities)
}

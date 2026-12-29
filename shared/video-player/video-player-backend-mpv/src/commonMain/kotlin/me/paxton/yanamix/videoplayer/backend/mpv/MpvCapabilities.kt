package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerAudioCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerAudioCodec
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEventCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerHardwareAcceleration
import me.paxton.yanamix.videoplayer.api.PlayerMediaContainer
import me.paxton.yanamix.videoplayer.api.PlayerNetworkCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerPlaybackProfile
import me.paxton.yanamix.videoplayer.api.PlayerRenderPath
import me.paxton.yanamix.videoplayer.api.PlayerStreamingProtocol
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleDelivery
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleFormat
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleProfile
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerVideoCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerVideoDecoder

internal fun mpvPlayerCapabilities(profile: MpvRuntimeProfile): PlayerCapabilities {
    val provided = profile.nativeRuntimeProvided
    return PlayerCapabilities(
        supportsSeek = provided,
        supportsMultipleAudioTracks = provided,
        supportsMultipleSubtitleTracks = provided,
        supportsExternalSubtitles = provided,
        supportsVideoTrackSelection = provided,
        supportsSourceSelection = provided,
        supportsPlaybackSpeedChange = provided,
        supportsStatsOverlay = provided,
        supportsSurfaceBinding = provided,
        playbackProfile = if (provided) mpvPlaybackProfile(profile) else PlayerPlaybackProfile(),
        surfaceCapabilities = if (provided) mpvSurfaceCapabilities(profile) else PlayerSurfaceCapabilities(),
        eventCapabilities = if (provided) mpvEventCapabilities() else PlayerEventCapabilities(),
    )
}

private fun mpvPlaybackProfile(profile: MpvRuntimeProfile): PlayerPlaybackProfile = PlayerPlaybackProfile(
    containers = setOf(
        PlayerMediaContainer.Mkv,
        PlayerMediaContainer.Mka,
        PlayerMediaContainer.Mp4,
        PlayerMediaContainer.M4v,
        PlayerMediaContainer.Mov,
        PlayerMediaContainer.MpegTs,
        PlayerMediaContainer.M2ts,
        PlayerMediaContainer.WebM,
        PlayerMediaContainer.Avi,
        PlayerMediaContainer.Flv,
        PlayerMediaContainer.Asf,
    ),
    video = PlayerVideoCapabilities(
        decoders = setOf(
            PlayerVideoDecoder.H264,
            PlayerVideoDecoder.Hevc8Bit,
            PlayerVideoDecoder.Hevc10Bit,
            PlayerVideoDecoder.Vp9,
            PlayerVideoDecoder.Av1,
            PlayerVideoDecoder.Mpeg2,
            PlayerVideoDecoder.Mpeg4Asp,
            PlayerVideoDecoder.Vc1,
        ),
        hardwareAcceleration = when (profile.platform) {
            MpvRuntimePlatform.Android -> setOf(PlayerHardwareAcceleration.AndroidMediaCodec)
            MpvRuntimePlatform.Windows -> setOf(PlayerHardwareAcceleration.WindowsD3d11va)
            MpvRuntimePlatform.Linux -> emptySet()
            MpvRuntimePlatform.UnsupportedDesktop -> emptySet()
        },
    ),
    audio = PlayerAudioCapabilities(
        decoders = setOf(
            PlayerAudioCodec.Aac,
            PlayerAudioCodec.Mp3,
            PlayerAudioCodec.Ac3,
            PlayerAudioCodec.Eac3,
            PlayerAudioCodec.Dts,
            PlayerAudioCodec.Flac,
            PlayerAudioCodec.Opus,
            PlayerAudioCodec.Vorbis,
            PlayerAudioCodec.Alac,
            PlayerAudioCodec.TrueHd,
        ),
        passthrough = emptySet(),
    ),
    subtitles = PlayerSubtitleCapabilities(
        profiles = setOf(
            PlayerSubtitleProfile(
                PlayerSubtitleFormat.Srt,
                setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl),
            ),
            PlayerSubtitleProfile(
                PlayerSubtitleFormat.WebVtt,
                setOf(
                    PlayerSubtitleDelivery.Embedded,
                    PlayerSubtitleDelivery.ExternalUrl,
                    PlayerSubtitleDelivery.HlsSegment,
                ),
            ),
            PlayerSubtitleProfile(
                PlayerSubtitleFormat.Ass,
                setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl),
            ),
            PlayerSubtitleProfile(
                PlayerSubtitleFormat.Ssa,
                setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl),
            ),
            PlayerSubtitleProfile(
                PlayerSubtitleFormat.Pgs,
                setOf(PlayerSubtitleDelivery.Embedded),
            ),
            PlayerSubtitleProfile(
                PlayerSubtitleFormat.VobSub,
                setOf(PlayerSubtitleDelivery.Embedded),
            ),
            PlayerSubtitleProfile(
                PlayerSubtitleFormat.DvdSub,
                setOf(PlayerSubtitleDelivery.Embedded),
            ),
            PlayerSubtitleProfile(
                PlayerSubtitleFormat.DvbSub,
                setOf(PlayerSubtitleDelivery.Embedded),
            ),
        ),
    ),
    network = PlayerNetworkCapabilities(
        protocols = setOf(
            PlayerStreamingProtocol.Http,
            PlayerStreamingProtocol.Https,
            PlayerStreamingProtocol.Hls,
        ),
        supportsCustomHttpHeaders = true,
        supportsRangeSeek = true,
    ),
)

private fun mpvSurfaceCapabilities(profile: MpvRuntimeProfile): PlayerSurfaceCapabilities = when (profile.platform) {
    MpvRuntimePlatform.Android -> PlayerSurfaceCapabilities(
        supportedHosts = setOf(PlayerSurfaceHost.AndroidSurface),
        renderPaths = setOf(PlayerRenderPath.PlatformSurface),
    )
    MpvRuntimePlatform.Windows -> PlayerSurfaceCapabilities(
        supportedHosts = setOf(PlayerSurfaceHost.DesktopChildWindow),
        renderPaths = setOf(PlayerRenderPath.DesktopChildWindow),
    )
    MpvRuntimePlatform.Linux,
    MpvRuntimePlatform.UnsupportedDesktop -> PlayerSurfaceCapabilities()
}

private fun mpvEventCapabilities(): PlayerEventCapabilities = PlayerEventCapabilities(
    supportsStateChanged = true,
    supportsPositionChanged = true,
    supportsBufferingChanged = true,
    supportsTracksChanged = true,
    supportsSourceChanged = true,
    supportsSurfaceChanged = true,
    supportsSeekCompleted = true,
    // 播放器与两个引擎都不构造 PlayerEvent.PauseCheckpoint（暂停经 StateChanged→Paused 上报 checkpoint），不声称支持。
    supportsPauseCheckpoint = false,
)

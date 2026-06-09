package me.paxton.yanamix.data.playback

import me.paxton.yanamix.datasource.api.DatasourceAudioCodec
import me.paxton.yanamix.datasource.api.DatasourceAudioPlaybackCapabilities
import me.paxton.yanamix.datasource.api.DatasourceHardwareAcceleration
import me.paxton.yanamix.datasource.api.DatasourceMediaContainer
import me.paxton.yanamix.datasource.api.DatasourceNetworkPlaybackCapabilities
import me.paxton.yanamix.datasource.api.DatasourcePlaybackControlCapabilities
import me.paxton.yanamix.datasource.api.DatasourcePlaybackEventCapabilities
import me.paxton.yanamix.datasource.api.DatasourcePlaybackProfile
import me.paxton.yanamix.datasource.api.DatasourceRenderPath
import me.paxton.yanamix.datasource.api.DatasourceStreamingProtocol
import me.paxton.yanamix.datasource.api.DatasourceSubtitleDelivery
import me.paxton.yanamix.datasource.api.DatasourceSubtitleFormat
import me.paxton.yanamix.datasource.api.DatasourceSubtitlePlaybackCapabilities
import me.paxton.yanamix.datasource.api.DatasourceSubtitleProfile
import me.paxton.yanamix.datasource.api.DatasourceSurfaceHost
import me.paxton.yanamix.datasource.api.DatasourceSurfacePlaybackCapabilities
import me.paxton.yanamix.datasource.api.DatasourceVideoDecoder
import me.paxton.yanamix.datasource.api.DatasourceVideoPlaybackCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerAudioCodec
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerHardwareAcceleration
import me.paxton.yanamix.videoplayer.api.PlayerMediaContainer
import me.paxton.yanamix.videoplayer.api.PlayerRenderPath
import me.paxton.yanamix.videoplayer.api.PlayerStreamingProtocol
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleDelivery
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleFormat
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleProfile
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerVideoDecoder

internal fun PlayerCapabilities.toDatasourcePlaybackProfile(): DatasourcePlaybackProfile = DatasourcePlaybackProfile(
    containers = playbackProfile.containers.mapToSet { it.toDatasource() },
    video = DatasourceVideoPlaybackCapabilities(
        decoders = playbackProfile.video.decoders.mapToSet { it.toDatasource() },
        hardwareAcceleration = playbackProfile.video.hardwareAcceleration.mapToSet { it.toDatasource() },
    ),
    audio = DatasourceAudioPlaybackCapabilities(
        decoders = playbackProfile.audio.decoders.mapToSet { it.toDatasource() },
        passthrough = playbackProfile.audio.passthrough.mapToSet { it.toDatasource() },
    ),
    subtitles = DatasourceSubtitlePlaybackCapabilities(
        profiles = playbackProfile.subtitles.profiles.mapToSet { it.toDatasource() },
    ),
    network = DatasourceNetworkPlaybackCapabilities(
        protocols = playbackProfile.network.protocols.mapToSet { it.toDatasource() },
        supportsCustomHttpHeaders = playbackProfile.network.supportsCustomHttpHeaders,
        supportsRangeSeek = playbackProfile.network.supportsRangeSeek,
    ),
    controls = DatasourcePlaybackControlCapabilities(
        supportsPlayPause = true,
        supportsStop = true,
        supportsSeek = supportsSeek,
        supportsResume = supportsSeek,
        supportsAudioTrackSelection = supportsMultipleAudioTracks,
        supportsSubtitleTrackSelection = supportsMultipleSubtitleTracks,
        supportsVideoTrackSelection = supportsVideoTrackSelection,
        supportsSourceSelection = supportsSourceSelection,
        supportsPlaybackSpeedChange = supportsPlaybackSpeedChange,
    ),
    surface = DatasourceSurfacePlaybackCapabilities(
        supportedHosts = if (supportsSurfaceBinding) {
            surfaceCapabilities.supportedHosts.mapToSet { it.toDatasource() }
        } else {
            emptySet()
        },
        renderPaths = if (supportsSurfaceBinding) {
            surfaceCapabilities.renderPaths.mapToSet { it.toDatasource() }
        } else {
            emptySet()
        },
    ),
    events = DatasourcePlaybackEventCapabilities(
        supportsStateChanged = eventCapabilities.supportsStateChanged,
        supportsPositionChanged = eventCapabilities.supportsPositionChanged,
        supportsBufferingChanged = eventCapabilities.supportsBufferingChanged,
        supportsTracksChanged = eventCapabilities.supportsTracksChanged,
        supportsSourceChanged = eventCapabilities.supportsSourceChanged,
        supportsSurfaceChanged = eventCapabilities.supportsSurfaceChanged,
        supportsSeekCompleted = eventCapabilities.supportsSeekCompleted,
        supportsPauseCheckpoint = eventCapabilities.supportsPauseCheckpoint,
    ),
)

private inline fun <T, R> Set<T>.mapToSet(transform: (T) -> R): Set<R> = mapTo(mutableSetOf(), transform)

private fun PlayerMediaContainer.toDatasource(): DatasourceMediaContainer = when (this) {
    PlayerMediaContainer.Mkv -> DatasourceMediaContainer.Mkv
    PlayerMediaContainer.Mka -> DatasourceMediaContainer.Mka
    PlayerMediaContainer.Mp4 -> DatasourceMediaContainer.Mp4
    PlayerMediaContainer.M4v -> DatasourceMediaContainer.M4v
    PlayerMediaContainer.Mov -> DatasourceMediaContainer.Mov
    PlayerMediaContainer.MpegTs -> DatasourceMediaContainer.MpegTs
    PlayerMediaContainer.M2ts -> DatasourceMediaContainer.M2ts
    PlayerMediaContainer.WebM -> DatasourceMediaContainer.WebM
    PlayerMediaContainer.Avi -> DatasourceMediaContainer.Avi
    PlayerMediaContainer.Flv -> DatasourceMediaContainer.Flv
    PlayerMediaContainer.Asf -> DatasourceMediaContainer.Asf
}

private fun PlayerVideoDecoder.toDatasource(): DatasourceVideoDecoder = when (this) {
    PlayerVideoDecoder.H264 -> DatasourceVideoDecoder.H264
    PlayerVideoDecoder.Hevc8Bit -> DatasourceVideoDecoder.Hevc8Bit
    PlayerVideoDecoder.Hevc10Bit -> DatasourceVideoDecoder.Hevc10Bit
    PlayerVideoDecoder.Vp9 -> DatasourceVideoDecoder.Vp9
    PlayerVideoDecoder.Av1 -> DatasourceVideoDecoder.Av1
    PlayerVideoDecoder.Mpeg2 -> DatasourceVideoDecoder.Mpeg2
    PlayerVideoDecoder.Mpeg4Asp -> DatasourceVideoDecoder.Mpeg4Asp
    PlayerVideoDecoder.Vc1 -> DatasourceVideoDecoder.Vc1
}

private fun PlayerHardwareAcceleration.toDatasource(): DatasourceHardwareAcceleration = when (this) {
    PlayerHardwareAcceleration.AndroidMediaCodec -> DatasourceHardwareAcceleration.AndroidMediaCodec
    PlayerHardwareAcceleration.WindowsD3d11va -> DatasourceHardwareAcceleration.WindowsD3d11va
    PlayerHardwareAcceleration.WindowsDxva2 -> DatasourceHardwareAcceleration.WindowsDxva2
    PlayerHardwareAcceleration.LinuxVaapi -> DatasourceHardwareAcceleration.LinuxVaapi
    PlayerHardwareAcceleration.LinuxVdpau -> DatasourceHardwareAcceleration.LinuxVdpau
    PlayerHardwareAcceleration.NvidiaNvdec -> DatasourceHardwareAcceleration.NvidiaNvdec
}

private fun PlayerAudioCodec.toDatasource(): DatasourceAudioCodec = when (this) {
    PlayerAudioCodec.Aac -> DatasourceAudioCodec.Aac
    PlayerAudioCodec.Mp3 -> DatasourceAudioCodec.Mp3
    PlayerAudioCodec.Ac3 -> DatasourceAudioCodec.Ac3
    PlayerAudioCodec.Eac3 -> DatasourceAudioCodec.Eac3
    PlayerAudioCodec.Dts -> DatasourceAudioCodec.Dts
    PlayerAudioCodec.Flac -> DatasourceAudioCodec.Flac
    PlayerAudioCodec.Opus -> DatasourceAudioCodec.Opus
    PlayerAudioCodec.Vorbis -> DatasourceAudioCodec.Vorbis
    PlayerAudioCodec.Alac -> DatasourceAudioCodec.Alac
    PlayerAudioCodec.TrueHd -> DatasourceAudioCodec.TrueHd
}

private fun PlayerSubtitleProfile.toDatasource(): DatasourceSubtitleProfile = DatasourceSubtitleProfile(
    format = format.toDatasource(),
    deliveries = deliveries.mapToSet { it.toDatasource() },
)

private fun PlayerSubtitleFormat.toDatasource(): DatasourceSubtitleFormat = when (this) {
    PlayerSubtitleFormat.Srt -> DatasourceSubtitleFormat.Srt
    PlayerSubtitleFormat.WebVtt -> DatasourceSubtitleFormat.WebVtt
    PlayerSubtitleFormat.Ass -> DatasourceSubtitleFormat.Ass
    PlayerSubtitleFormat.Ssa -> DatasourceSubtitleFormat.Ssa
    PlayerSubtitleFormat.Pgs -> DatasourceSubtitleFormat.Pgs
    PlayerSubtitleFormat.VobSub -> DatasourceSubtitleFormat.VobSub
    PlayerSubtitleFormat.DvdSub -> DatasourceSubtitleFormat.DvdSub
    PlayerSubtitleFormat.DvbSub -> DatasourceSubtitleFormat.DvbSub
}

private fun PlayerSubtitleDelivery.toDatasource(): DatasourceSubtitleDelivery = when (this) {
    PlayerSubtitleDelivery.Embedded -> DatasourceSubtitleDelivery.Embedded
    PlayerSubtitleDelivery.ExternalUrl -> DatasourceSubtitleDelivery.ExternalUrl
    PlayerSubtitleDelivery.HlsSegment -> DatasourceSubtitleDelivery.HlsSegment
    PlayerSubtitleDelivery.BurnInRequired -> DatasourceSubtitleDelivery.BurnInRequired
}

private fun PlayerStreamingProtocol.toDatasource(): DatasourceStreamingProtocol = when (this) {
    PlayerStreamingProtocol.Http -> DatasourceStreamingProtocol.Http
    PlayerStreamingProtocol.Https -> DatasourceStreamingProtocol.Https
    PlayerStreamingProtocol.Hls -> DatasourceStreamingProtocol.Hls
}

private fun PlayerSurfaceHost.toDatasource(): DatasourceSurfaceHost = when (this) {
    PlayerSurfaceHost.AndroidSurface -> DatasourceSurfaceHost.AndroidSurface
    PlayerSurfaceHost.DesktopChildWindow -> DatasourceSurfaceHost.DesktopChildWindow
    PlayerSurfaceHost.DesktopOpenGlRenderTarget -> DatasourceSurfaceHost.DesktopOpenGlRenderTarget
    PlayerSurfaceHost.TestSurface -> DatasourceSurfaceHost.TestSurface
    PlayerSurfaceHost.Unknown -> DatasourceSurfaceHost.Unknown
}

private fun PlayerRenderPath.toDatasource(): DatasourceRenderPath = when (this) {
    PlayerRenderPath.PlatformSurface -> DatasourceRenderPath.PlatformSurface
    PlayerRenderPath.DesktopChildWindow -> DatasourceRenderPath.DesktopChildWindow
    PlayerRenderPath.SharedOpenGlContext -> DatasourceRenderPath.SharedOpenGlContext
}

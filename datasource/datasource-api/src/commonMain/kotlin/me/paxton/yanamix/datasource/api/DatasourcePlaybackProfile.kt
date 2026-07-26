package me.paxton.yanamix.datasource.api

import me.paxton.yanamix.domain.id.MediaRef

data class DatasourcePlaybackRequest(
    val ref: MediaRef,
    val profile: DatasourcePlaybackProfile = DatasourcePlaybackProfile(),
)

data class DatasourcePlaybackProfile(
    val containers: Set<DatasourceMediaContainer> = emptySet(),
    val video: DatasourceVideoPlaybackCapabilities = DatasourceVideoPlaybackCapabilities(),
    val audio: DatasourceAudioPlaybackCapabilities = DatasourceAudioPlaybackCapabilities(),
    val subtitles: DatasourceSubtitlePlaybackCapabilities = DatasourceSubtitlePlaybackCapabilities(),
    val network: DatasourceNetworkPlaybackCapabilities = DatasourceNetworkPlaybackCapabilities(),
    val controls: DatasourcePlaybackControlCapabilities = DatasourcePlaybackControlCapabilities(),
    val surface: DatasourceSurfacePlaybackCapabilities = DatasourceSurfacePlaybackCapabilities(),
    val events: DatasourcePlaybackEventCapabilities = DatasourcePlaybackEventCapabilities(),
)

enum class DatasourceMediaContainer {
    Mkv,
    Mka,
    Mp4,
    M4v,
    Mov,
    MpegTs,
    M2ts,
    WebM,
    Avi,
    Flv,
    Asf,
}

data class DatasourceVideoPlaybackCapabilities(
    val decoders: Set<DatasourceVideoDecoder> = emptySet(),
    val hardwareAcceleration: Set<DatasourceHardwareAcceleration> = emptySet(),
)

enum class DatasourceVideoDecoder {
    H264,
    Hevc8Bit,
    Hevc10Bit,
    Vp9,
    Av1,
    Mpeg2,
    Mpeg4Asp,
    Vc1,
}

enum class DatasourceHardwareAcceleration {
    AndroidMediaCodec,
    WindowsD3d11va,
    WindowsDxva2,
    LinuxVaapi,
    LinuxVdpau,
    NvidiaNvdec,
}

data class DatasourceAudioPlaybackCapabilities(
    val decoders: Set<DatasourceAudioCodec> = emptySet(),
    val passthrough: Set<DatasourceAudioCodec> = emptySet(),
)

enum class DatasourceAudioCodec {
    Aac,
    Mp3,
    Ac3,
    Eac3,
    Dts,
    Flac,
    Opus,
    Vorbis,
    Alac,
    TrueHd,
}

data class DatasourceSubtitlePlaybackCapabilities(
    val profiles: Set<DatasourceSubtitleProfile> = emptySet(),
)

data class DatasourceSubtitleProfile(
    val format: DatasourceSubtitleFormat,
    val deliveries: Set<DatasourceSubtitleDelivery>,
)

enum class DatasourceSubtitleFormat {
    Srt,
    WebVtt,
    Ass,
    Ssa,
    Pgs,
    VobSub,
    DvdSub,
    DvbSub,
}

enum class DatasourceSubtitleDelivery {
    Embedded,
    ExternalUrl,
    HlsSegment,
    BurnInRequired,
}

data class DatasourceNetworkPlaybackCapabilities(
    val protocols: Set<DatasourceStreamingProtocol> = emptySet(),
    val supportsCustomHttpHeaders: Boolean = false,
    val supportsRangeSeek: Boolean = false,
)

enum class DatasourceStreamingProtocol {
    Http,
    Https,
    Hls,
}

data class DatasourcePlaybackControlCapabilities(
    val supportsPlayPause: Boolean = false,
    val supportsStop: Boolean = false,
    val supportsSeek: Boolean = false,
    val supportsResume: Boolean = false,
    val supportsAudioTrackSelection: Boolean = false,
    val supportsSubtitleTrackSelection: Boolean = false,
    val supportsVideoTrackSelection: Boolean = false,
    val supportsSourceSelection: Boolean = false,
    val supportsPlaybackSpeedChange: Boolean = false,
)

data class DatasourceSurfacePlaybackCapabilities(
    val supportedHosts: Set<DatasourceSurfaceHost> = emptySet(),
    val renderPaths: Set<DatasourceRenderPath> = emptySet(),
)

enum class DatasourceSurfaceHost {
    AndroidSurface,
    DesktopChildWindow,
    // 桌面端 Compose 画布内渲染（MediaMP mpv Render API 后端）。
    DesktopComposeCanvas,
    TestSurface,
    Unknown,
}

enum class DatasourceRenderPath {
    PlatformSurface,
    DesktopChildWindow,
    // 桌面端 Compose 画布渲染路径（MediaMP Render API 后端）。
    ComposeCanvas,
}

data class DatasourcePlaybackEventCapabilities(
    val supportsStateChanged: Boolean = true,
    val supportsPositionChanged: Boolean = true,
    val supportsBufferingChanged: Boolean = false,
    val supportsTracksChanged: Boolean = false,
    val supportsSourceChanged: Boolean = false,
    val supportsSurfaceChanged: Boolean = false,
    val supportsSeekCompleted: Boolean = false,
    val supportsPauseCheckpoint: Boolean = false,
)

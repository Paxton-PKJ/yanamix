package me.paxton.yanamix.videoplayer.api

data class PlayerPlaybackProfile(
    val containers: Set<PlayerMediaContainer> = emptySet(),
    val video: PlayerVideoCapabilities = PlayerVideoCapabilities(),
    val audio: PlayerAudioCapabilities = PlayerAudioCapabilities(),
    val subtitles: PlayerSubtitleCapabilities = PlayerSubtitleCapabilities(),
    val network: PlayerNetworkCapabilities = PlayerNetworkCapabilities(),
)

enum class PlayerMediaContainer {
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

data class PlayerVideoCapabilities(
    val decoders: Set<PlayerVideoDecoder> = emptySet(),
    val hardwareAcceleration: Set<PlayerHardwareAcceleration> = emptySet(),
)

enum class PlayerVideoDecoder {
    H264,
    Hevc8Bit,
    Hevc10Bit,
    Vp9,
    Av1,
    Mpeg2,
    Mpeg4Asp,
    Vc1,
}

enum class PlayerHardwareAcceleration {
    AndroidMediaCodec,
    WindowsD3d11va,
    WindowsDxva2,
    LinuxVaapi,
    LinuxVdpau,
    NvidiaNvdec,
}

data class PlayerAudioCapabilities(
    val decoders: Set<PlayerAudioCodec> = emptySet(),
    val passthrough: Set<PlayerAudioCodec> = emptySet(),
)

enum class PlayerAudioCodec {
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

data class PlayerSubtitleCapabilities(
    val profiles: Set<PlayerSubtitleProfile> = emptySet(),
)

data class PlayerSubtitleProfile(
    val format: PlayerSubtitleFormat,
    val deliveries: Set<PlayerSubtitleDelivery>,
)

enum class PlayerSubtitleFormat {
    Srt,
    WebVtt,
    Ass,
    Ssa,
    Pgs,
    VobSub,
    DvdSub,
    DvbSub,
}

enum class PlayerSubtitleDelivery {
    Embedded,
    ExternalUrl,
    HlsSegment,
    BurnInRequired,
}

data class PlayerNetworkCapabilities(
    val protocols: Set<PlayerStreamingProtocol> = emptySet(),
    val supportsCustomHttpHeaders: Boolean = false,
    val supportsRangeSeek: Boolean = false,
)

enum class PlayerStreamingProtocol {
    Http,
    Https,
    Hls,
}

data class PlayerSurfaceCapabilities(
    val supportedHosts: Set<PlayerSurfaceHost> = emptySet(),
    val renderPaths: Set<PlayerRenderPath> = emptySet(),
)

enum class PlayerSurfacePlatform {
    Android,
    Desktop,
    Test,
    Unknown,
}

enum class PlayerSurfaceHost {
    AndroidSurface,
    DesktopChildWindow,
    // 桌面端 Compose 画布内渲染（MediaMP mpv Render API：视频经共享 GPU 纹理成为 Compose 场景内的
    // 普通 draw call，画面在主窗口内部，不依赖 AWT child window HWND，也无需独立 Overlay 窗口）。
    DesktopComposeCanvas,
    TestSurface,
    Unknown,
}

enum class PlayerRenderPath {
    PlatformSurface,
    DesktopChildWindow,
    // 桌面端 Compose 画布渲染路径（MediaMP Render API），与 DesktopComposeCanvas host 配对。
    ComposeCanvas,
}

data class PlayerEventCapabilities(
    val supportsStateChanged: Boolean = true,
    val supportsPositionChanged: Boolean = true,
    val supportsBufferingChanged: Boolean = false,
    val supportsTracksChanged: Boolean = false,
    val supportsSourceChanged: Boolean = false,
    val supportsSurfaceChanged: Boolean = false,
    val supportsSeekCompleted: Boolean = false,
    val supportsPauseCheckpoint: Boolean = false,
)

package me.paxton.yanamix.videoplayer.backend.mediamp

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

/**
 * Windows MediaMP（libmpv Render API）后端能力描述。
 *
 * 播放能力集依据 MediaMP 官方 runtime 的实际 FFmpeg 构建口径（mediamp buildSrc
 * `FfmpegTargets.kt` 的 `--enable-decoder/--enable-demuxer` 白名单，`--disable-everything` 起点）。
 * MediaMP 0.3.0 起该白名单大幅放宽（FFmpeg 8 / avcodec-62）：ac3/eac3/dca(DTS)/truehd/vorbis/alac
 * 音频、mpeg2video/vc1 视频、avi/asf/rm 容器均已启用，0.2.0 时代「eac3 direct play 无声、须靠
 * 服务端转码规避」的限制不复存在。口径以已发布 runtime 制品为准（`avcodec-62.dll` 内嵌的 configure
 * 命令行可直接读出），不以本地 mediamp 源码树（可能领先于已发布版本）为准。
 * **flv demuxer 仍未启用**，因此 Flv 不申报。
 * 渲染路径：DesktopComposeCanvas / ComposeCanvas（视频帧经共享 GPU 纹理进入 Compose 合成树）。
 */
internal fun mediampWindowsCapabilities(): PlayerCapabilities = mediampDesktopCapabilities(
    hardwareAcceleration = setOf(PlayerHardwareAcceleration.WindowsD3d11va),
)

/**
 * Linux MediaMP（系统 libmpv + Render API）后端能力描述。
 *
 * 与 Windows 共享桌面 ComposeCanvas 渲染路径与编解码能力基线，硬件加速声明 Linux 对应的
 * VA-API / VDPAU / NVDEC，不包含 Windows 专用的 D3D11VA。
 */
internal fun mediampLinuxCapabilities(): PlayerCapabilities = mediampDesktopCapabilities(
    hardwareAcceleration = setOf(
        PlayerHardwareAcceleration.LinuxVaapi,
        PlayerHardwareAcceleration.LinuxVdpau,
        PlayerHardwareAcceleration.NvidiaNvdec,
    ),
)

private fun mediampDesktopCapabilities(
    hardwareAcceleration: Set<PlayerHardwareAcceleration>,
): PlayerCapabilities = PlayerCapabilities(
    supportsSeek = true,
    supportsMultipleAudioTracks = true,
    supportsMultipleSubtitleTracks = true,
    supportsExternalSubtitles = true,
    supportsVideoTrackSelection = true,
    supportsSourceSelection = true,
    supportsPlaybackSpeedChange = true,
    supportsStatsOverlay = true,
    supportsSurfaceBinding = true,
    playbackProfile = mediampDesktopPlaybackProfile(hardwareAcceleration),
    surfaceCapabilities = PlayerSurfaceCapabilities(
        supportedHosts = setOf(PlayerSurfaceHost.DesktopComposeCanvas),
        renderPaths = setOf(PlayerRenderPath.ComposeCanvas),
    ),
    eventCapabilities = PlayerEventCapabilities(
        supportsStateChanged = true,
        supportsPositionChanged = true,
        supportsBufferingChanged = true,
        supportsTracksChanged = true,
        supportsSourceChanged = true,
        supportsSurfaceChanged = true,
        supportsSeekCompleted = true,
        // 适配器从不构造 PlayerEvent.PauseCheckpoint（暂停经 StateChanged→Paused 上报 checkpoint），不声称支持。
        supportsPauseCheckpoint = false,
    ),
)

private fun mediampDesktopPlaybackProfile(
    hardwareAcceleration: Set<PlayerHardwareAcceleration>,
): PlayerPlaybackProfile = PlayerPlaybackProfile(
    // 与 runtime 启用的 demuxer 对应：matroska（mkv/mka/webm）、mov（mp4/m4v/mov）、mpegts（ts/m2ts）、
    // avi、asf（wmv/wma）。rm/rmvb 已启用但 Yanamix 能力枚举无对应项，暂不申报。
    // flv demuxer 未启用，不申报。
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
        PlayerMediaContainer.Asf,
    ),
    video = PlayerVideoCapabilities(
        // 启用的视频 decoder：h264/hevc/av1(libdav1d)/vp9/mpeg4(ASP)/mpeg2video/vc1
        // （另有 wmv1-3、rv30/rv40，无对应能力枚举项）。
        decoders = setOf(
            PlayerVideoDecoder.H264,
            PlayerVideoDecoder.Hevc8Bit,
            PlayerVideoDecoder.Hevc10Bit,
            PlayerVideoDecoder.Vp9,
            PlayerVideoDecoder.Av1,
            PlayerVideoDecoder.Mpeg4Asp,
            PlayerVideoDecoder.Mpeg2,
            PlayerVideoDecoder.Vc1,
        ),
        hardwareAcceleration = hardwareAcceleration,
    ),
    audio = PlayerAudioCapabilities(
        // 启用的音频 decoder：aac(+aac_latm)/mp3/mp2/opus/flac/ac3/eac3/dca(DTS 含 DTS-HD MA)/
        // truehd/vorbis/alac（另有 wmav1-2/wmapro、cook/sipr/atrac3、pcm/adpcm 系列）。
        // passthrough 保持空集：当前走软解 + wasapi 混音，未接入位流直通。
        decoders = setOf(
            PlayerAudioCodec.Aac,
            PlayerAudioCodec.Mp3,
            PlayerAudioCodec.Opus,
            PlayerAudioCodec.Flac,
            PlayerAudioCodec.Ac3,
            PlayerAudioCodec.Eac3,
            PlayerAudioCodec.Dts,
            PlayerAudioCodec.TrueHd,
            PlayerAudioCodec.Vorbis,
            PlayerAudioCodec.Alac,
        ),
        passthrough = emptySet(),
    ),
    subtitles = PlayerSubtitleCapabilities(
        // 启用的字幕 decoder：ass/ssa/srt/subrip/text/webvtt/movtext/pgssub/dvdsub。
        // VobSub 与 DvdSub 同走 dvdsub 解码器；dvbsub 未启用，不申报。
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
        ),
    ),
    network = PlayerNetworkCapabilities(
        // runtime 附带 OpenSSL（libssl/libcrypto DLL），http/https/tls 与 hls demuxer 均启用。
        protocols = setOf(
            PlayerStreamingProtocol.Http,
            PlayerStreamingProtocol.Https,
            PlayerStreamingProtocol.Hls,
        ),
        supportsCustomHttpHeaders = true,
        supportsRangeSeek = true,
    ),
)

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
 * `FfmpegTargets.kt` 的 `--enable-decoder/--enable-demuxer` 白名单，`--disable-everything` 起点）：
 * 该构建为裁剪版，能力**窄于** Paxton-PKJ 全功能 LGPL 构建——尤其无 ac3/eac3/dts 音频解码器
 * （真机实测 eac3 direct play 失败「Failed to initialize a decoder for codec 'eac3'」）。
 * 因此 profile 必须如实申报，让 Emby 端协商为不支持的编码转码/换流，而不是 direct play 后静默无声。
 * 渲染路径：DesktopComposeCanvas / ComposeCanvas（视频帧经共享 GPU 纹理进入 Compose 合成树）。
 */
internal fun mediampWindowsCapabilities(): PlayerCapabilities = PlayerCapabilities(
    supportsSeek = true,
    supportsMultipleAudioTracks = true,
    supportsMultipleSubtitleTracks = true,
    supportsExternalSubtitles = true,
    supportsVideoTrackSelection = true,
    supportsSourceSelection = true,
    supportsPlaybackSpeedChange = true,
    supportsStatsOverlay = true,
    supportsSurfaceBinding = true,
    playbackProfile = mediampWindowsPlaybackProfile(),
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
        supportsPauseCheckpoint = true,
    ),
)

private fun mediampWindowsPlaybackProfile(): PlayerPlaybackProfile = PlayerPlaybackProfile(
    // 与 runtime 启用的 demuxer 对应：matroska（mkv/mka/webm）、mov（mp4/m4v/mov）、mpegts（ts/m2ts）。
    // avi/flv/asf demuxer 未启用，不申报。
    containers = setOf(
        PlayerMediaContainer.Mkv,
        PlayerMediaContainer.Mka,
        PlayerMediaContainer.Mp4,
        PlayerMediaContainer.M4v,
        PlayerMediaContainer.Mov,
        PlayerMediaContainer.MpegTs,
        PlayerMediaContainer.M2ts,
        PlayerMediaContainer.WebM,
    ),
    video = PlayerVideoCapabilities(
        // 启用的视频 decoder：h264/hevc/av1/vp9/mpeg4(ASP)。mpeg2video/vc1 未启用。
        decoders = setOf(
            PlayerVideoDecoder.H264,
            PlayerVideoDecoder.Hevc8Bit,
            PlayerVideoDecoder.Hevc10Bit,
            PlayerVideoDecoder.Vp9,
            PlayerVideoDecoder.Av1,
            PlayerVideoDecoder.Mpeg4Asp,
        ),
        hardwareAcceleration = setOf(PlayerHardwareAcceleration.WindowsD3d11va),
    ),
    audio = PlayerAudioCapabilities(
        // 启用的音频 decoder 仅 aac/opus/mp3/flac；ac3/eac3/dts/vorbis/alac/truehd 一律未启用，
        // 申报后 Emby 会为这些编码转码（否则 direct play 无声）。
        decoders = setOf(
            PlayerAudioCodec.Aac,
            PlayerAudioCodec.Mp3,
            PlayerAudioCodec.Opus,
            PlayerAudioCodec.Flac,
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

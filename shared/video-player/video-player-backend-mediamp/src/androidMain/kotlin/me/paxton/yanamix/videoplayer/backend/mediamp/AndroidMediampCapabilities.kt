package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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

internal val androidMediampCapabilityCache = AndroidMediampCapabilityCache(::probeAndroidMediampDecoders)

/** MediaMP 0.5.1 ExoPlayer / Media3 1.9.0; independent of the Windows mpv runtime. */
internal fun androidMediampCapabilities(): PlayerCapabilities = androidMediampCapabilityCache.capabilities

internal suspend fun resolveAndroidMediampCapabilities(): PlayerCapabilities =
    androidMediampCapabilityCache.resolveCapabilities()

/**
 * Codec availability is process/device scoped, rather than media or output-route scoped. Enumerate
 * once, on first use, so repeated factory/profile reads do not repeatedly query the platform.
 * Query failures propagate; an unavailable codec service must not masquerade as an empty profile.
 */
internal class AndroidMediampCapabilityCache(
    private val ioDispatcher: CoroutineDispatcher,
    private val decoders: () -> List<AndroidMediampDecoder>,
) {
    constructor(decoders: () -> List<AndroidMediampDecoder>) : this(Dispatchers.IO, decoders)

    @Volatile
    private var cached: PlayerCapabilities? = null
    private val mutex = Mutex()
    private val syncLock = Any()

    val capabilities: PlayerCapabilities
        get() = cached ?: synchronized(syncLock) {
            cached ?: createAndroidMediampCapabilities(decoders()).also { cached = it }
        }

    suspend fun resolveCapabilities(): PlayerCapabilities {
        cached?.let { return it }
        return mutex.withLock {
            cached ?: withContext(ioDispatcher) {
                synchronized(syncLock) {
                    cached ?: createAndroidMediampCapabilities(decoders()).also { cached = it }
                }
            }
        }
    }
}

/** Plain values keep capability negotiation testable on a host JVM without executing Android APIs. */
internal data class AndroidMediampDecoder(
    val codec: AndroidMediampCodec,
    val hardwareAccelerated: Boolean = false,
    val supportsHevcMain10: Boolean = false,
    val supportsMpeg4AdvancedSimple: Boolean = false,
)

internal enum class AndroidMediampCodec(
    val mimeType: String,
    val videoDecoder: PlayerVideoDecoder? = null,
    val audioDecoder: PlayerAudioCodec? = null,
) {
    H264("video/avc", videoDecoder = PlayerVideoDecoder.H264),
    Hevc("video/hevc", videoDecoder = PlayerVideoDecoder.Hevc8Bit),
    Vp9("video/x-vnd.on2.vp9", videoDecoder = PlayerVideoDecoder.Vp9),
    Av1("video/av01", videoDecoder = PlayerVideoDecoder.Av1),
    Mpeg2("video/mpeg2", videoDecoder = PlayerVideoDecoder.Mpeg2),
    Mpeg4Asp("video/mp4v-es", videoDecoder = PlayerVideoDecoder.Mpeg4Asp),
    Vc1("video/wvc1", videoDecoder = PlayerVideoDecoder.Vc1),
    Aac("audio/mp4a-latm", audioDecoder = PlayerAudioCodec.Aac),
    Mp3("audio/mpeg", audioDecoder = PlayerAudioCodec.Mp3),
    Ac3("audio/ac3", audioDecoder = PlayerAudioCodec.Ac3),
    Eac3("audio/eac3", audioDecoder = PlayerAudioCodec.Eac3),
    Dts("audio/vnd.dts", audioDecoder = PlayerAudioCodec.Dts),
    DtsHd("audio/vnd.dts.hd", audioDecoder = PlayerAudioCodec.Dts),
    Flac("audio/flac", audioDecoder = PlayerAudioCodec.Flac),
    Opus("audio/opus", audioDecoder = PlayerAudioCodec.Opus),
    Vorbis("audio/vorbis", audioDecoder = PlayerAudioCodec.Vorbis),
    Alac("audio/alac", audioDecoder = PlayerAudioCodec.Alac),
    TrueHd("audio/true-hd", audioDecoder = PlayerAudioCodec.TrueHd),
}

internal fun createAndroidMediampCapabilities(decoders: List<AndroidMediampDecoder>): PlayerCapabilities =
    PlayerCapabilities(
        supportsSeek = true,
        supportsMultipleAudioTracks = true,
        supportsMultipleSubtitleTracks = true,
        supportsExternalSubtitles = true,
        supportsVideoTrackSelection = true,
        supportsSourceSelection = true,
        supportsPlaybackSpeedChange = true,
        supportsStatsOverlay = false,
        // ExoPlayerMediampPlayerSurface owns PlayerView/AndroidView and its Surface lifecycle.
        // The application injects that composable; MediaPlayer.bindSurface is not used.
        supportsSurfaceBinding = false,
        playbackProfile = androidMediampPlaybackProfile(decoders),
        surfaceCapabilities = PlayerSurfaceCapabilities(
            supportedHosts = setOf(PlayerSurfaceHost.AndroidSurface),
            renderPaths = setOf(PlayerRenderPath.PlatformSurface),
        ),
        eventCapabilities = PlayerEventCapabilities(
            supportsStateChanged = true,
            supportsPositionChanged = true,
            supportsBufferingChanged = true,
            supportsTracksChanged = true,
            supportsSourceChanged = true,
            supportsSurfaceChanged = false,
            supportsSeekCompleted = true,
            supportsPauseCheckpoint = false,
        ),
    )

private fun androidMediampPlaybackProfile(decoders: List<AndroidMediampDecoder>): PlayerPlaybackProfile =
    PlayerPlaybackProfile(
        // Media3 1.9.0 DefaultExtractorsFactory: Matroska, MP4, TS, AVI and FLV. ASF is absent.
        // These are demuxer declarations, not a promise that every container/codec combination
        // or every stream profile is supported. The public profile has no per-container matrix.
        // https://github.com/androidx/media/blob/1.9.0/libraries/extractor/src/main/java/androidx/media3/extractor/DefaultExtractorsFactory.java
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
        ),
        video = PlayerVideoCapabilities(
            decoders = buildSet {
                decoders.mapNotNullTo(this) { it.supportedVideoDecoder() }
                if (decoders.any { it.codec == AndroidMediampCodec.Hevc && it.supportsHevcMain10 }) {
                    add(PlayerVideoDecoder.Hevc10Bit)
                }
            },
            // Availability of a hardware video decoder means hardware acceleration can be tried;
            // it does not assert that a particular stream will successfully use it. Software
            // decoders still contribute their codecs, including HEVC/AV1 on software-only devices.
            hardwareAcceleration = if (decoders.any { it.supportedVideoDecoder() != null && it.hardwareAccelerated }) {
                setOf(PlayerHardwareAcceleration.AndroidMediaCodec)
            } else {
                emptySet()
            },
        ),
        audio = PlayerAudioCapabilities(
            decoders = decoders.mapNotNull { it.codec.audioDecoder }.toSet(),
            // MediaCodec decoders are not evidence of HDMI/Bluetooth/AudioTrack bitstream support.
            // Output routes can change; no route-dependent passthrough capability is negotiated.
            passthrough = emptySet(),
        ),
        subtitles = androidMediampSubtitleCapabilities(),
        network = PlayerNetworkCapabilities(
            protocols = setOf(PlayerStreamingProtocol.Http, PlayerStreamingProtocol.Https, PlayerStreamingProtocol.Hls),
            supportsCustomHttpHeaders = true,
            supportsRangeSeek = true,
        ),
    )

private fun AndroidMediampDecoder.supportedVideoDecoder(): PlayerVideoDecoder? =
    if (codec == AndroidMediampCodec.Mpeg4Asp && !supportsMpeg4AdvancedSimple) {
        // Android also uses video/mp4v-es for Simple Profile, which does not imply ASP support.
        null
    } else {
        codec.videoDecoder
    }

private fun androidMediampSubtitleCapabilities(): PlayerSubtitleCapabilities = PlayerSubtitleCapabilities(
    // DefaultSubtitleParserFactory + MatroskaExtractor in Media3 1.9.0, displayed by PlayerView.
    // ASS/SSA use Media3's SsaParser, not libass: this does not promise full libass styling/effects.
    // Bitmap subtitle initialization comes from the container; do not advertise raw external
    // bitmap URLs or generic DVD subtitle delivery just because a parser class exists.
    // https://github.com/androidx/media/blob/1.9.0/libraries/extractor/src/main/java/androidx/media3/extractor/text/DefaultSubtitleParserFactory.java
    profiles = setOf(
        PlayerSubtitleProfile(
            PlayerSubtitleFormat.Srt,
            setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl),
        ),
        PlayerSubtitleProfile(
            PlayerSubtitleFormat.WebVtt,
            setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl, PlayerSubtitleDelivery.HlsSegment),
        ),
        PlayerSubtitleProfile(
            PlayerSubtitleFormat.Ass,
            setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl),
        ),
        PlayerSubtitleProfile(
            PlayerSubtitleFormat.Ssa,
            setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl),
        ),
        PlayerSubtitleProfile(PlayerSubtitleFormat.Pgs, setOf(PlayerSubtitleDelivery.Embedded)),
        PlayerSubtitleProfile(PlayerSubtitleFormat.VobSub, setOf(PlayerSubtitleDelivery.Embedded)),
        PlayerSubtitleProfile(PlayerSubtitleFormat.DvbSub, setOf(PlayerSubtitleDelivery.Embedded)),
    ),
)

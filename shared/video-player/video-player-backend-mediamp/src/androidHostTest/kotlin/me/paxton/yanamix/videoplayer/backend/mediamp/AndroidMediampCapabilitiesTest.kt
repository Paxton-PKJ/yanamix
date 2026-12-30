package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.PlayerAudioCodec
import me.paxton.yanamix.videoplayer.api.PlayerHardwareAcceleration
import me.paxton.yanamix.videoplayer.api.PlayerMediaContainer
import me.paxton.yanamix.videoplayer.api.PlayerRenderPath
import me.paxton.yanamix.videoplayer.api.PlayerStreamingProtocol
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleDelivery
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleFormat
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerVideoDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Executes only the production negotiation logic; no Android stubs, codec service or device. */
class AndroidMediampCapabilitiesTest {
    @Test
    fun softwareOnlyDeviceKeepsItsDecodersWithoutClaimingHardwareAcceleration() {
        val profile = createAndroidMediampCapabilities(
            listOf(
                AndroidMediampDecoder(AndroidMediampCodec.H264),
                AndroidMediampDecoder(AndroidMediampCodec.Hevc, supportsHevcMain10 = true),
                AndroidMediampDecoder(AndroidMediampCodec.Av1),
                AndroidMediampDecoder(AndroidMediampCodec.Aac),
            ),
        ).playbackProfile

        assertEquals(
            setOf(PlayerVideoDecoder.H264, PlayerVideoDecoder.Hevc8Bit, PlayerVideoDecoder.Hevc10Bit, PlayerVideoDecoder.Av1),
            profile.video.decoders,
        )
        assertTrue(profile.video.hardwareAcceleration.isEmpty())
        assertEquals(setOf(PlayerAudioCodec.Aac), profile.audio.decoders)
    }

    @Test
    fun hevcMimeAloneDoesNotClaimTenBitDecoding() {
        val video = createAndroidMediampCapabilities(
            listOf(AndroidMediampDecoder(AndroidMediampCodec.Hevc, hardwareAccelerated = true)),
        ).playbackProfile.video

        assertEquals(setOf(PlayerVideoDecoder.Hevc8Bit), video.decoders)
        assertEquals(setOf(PlayerHardwareAcceleration.AndroidMediaCodec), video.hardwareAcceleration)
    }

    @Test
    fun tenBitFlagOnAnotherCodecDoesNotEnableHevc() {
        val video = createAndroidMediampCapabilities(
            listOf(AndroidMediampDecoder(AndroidMediampCodec.Vp9, supportsHevcMain10 = true)),
        ).playbackProfile.video

        assertEquals(setOf(PlayerVideoDecoder.Vp9), video.decoders)
    }

    @Test
    fun mpeg4SimpleProfileDoesNotPromiseAdvancedSimpleProfile() {
        val simpleOnly = createAndroidMediampCapabilities(
            listOf(AndroidMediampDecoder(AndroidMediampCodec.Mpeg4Asp, hardwareAccelerated = true)),
        ).playbackProfile.video
        val advancedSimple = createAndroidMediampCapabilities(
            listOf(
                AndroidMediampDecoder(
                    AndroidMediampCodec.Mpeg4Asp,
                    hardwareAccelerated = true,
                    supportsMpeg4AdvancedSimple = true,
                ),
            ),
        ).playbackProfile.video

        assertTrue(simpleOnly.decoders.isEmpty())
        assertTrue(simpleOnly.hardwareAcceleration.isEmpty())
        assertEquals(setOf(PlayerVideoDecoder.Mpeg4Asp), advancedSimple.decoders)
        assertEquals(setOf(PlayerHardwareAcceleration.AndroidMediaCodec), advancedSimple.hardwareAcceleration)
    }

    @Test
    fun audioDecodingDoesNotPromisePassthroughOrVideoHardwareAcceleration() {
        val profile = createAndroidMediampCapabilities(
            listOf(
                AndroidMediampDecoder(AndroidMediampCodec.Ac3, hardwareAccelerated = true),
                AndroidMediampDecoder(AndroidMediampCodec.Eac3),
                AndroidMediampDecoder(AndroidMediampCodec.Dts),
                AndroidMediampDecoder(AndroidMediampCodec.DtsHd),
                AndroidMediampDecoder(AndroidMediampCodec.TrueHd),
            ),
        ).playbackProfile

        assertEquals(setOf(PlayerAudioCodec.Ac3, PlayerAudioCodec.Eac3, PlayerAudioCodec.Dts, PlayerAudioCodec.TrueHd), profile.audio.decoders)
        assertTrue(profile.audio.passthrough.isEmpty())
        assertTrue(profile.video.hardwareAcceleration.isEmpty())
        assertTrue(profile.video.decoders.isEmpty())
    }

    @Test
    fun emptyDeviceInventoryDoesNotBorrowAnyMpvDecoders() {
        val profile = createAndroidMediampCapabilities(emptyList()).playbackProfile

        assertTrue(profile.video.decoders.isEmpty())
        assertTrue(profile.audio.decoders.isEmpty())
        assertTrue(profile.audio.passthrough.isEmpty())
    }

    @Test
    fun deviceInventoryIsQueriedOnceAcrossCapabilityReads() {
        var queries = 0
        val cache = AndroidMediampCapabilityCache {
            queries++
            listOf(AndroidMediampDecoder(AndroidMediampCodec.H264))
        }

        assertEquals(0, queries)
        val first = cache.capabilities
        assertSame(first, cache.capabilities)
        assertSame(first.playbackProfile, cache.capabilities.playbackProfile)
        assertEquals(1, queries)
    }

    @Test
    fun codecServiceFailureIsExposedInsteadOfNegotiatingAnEmptyProfile() {
        val failure = IllegalStateException("codec query failed")
        val cache = AndroidMediampCapabilityCache { throw failure }

        assertSame(failure, assertFailsWith<IllegalStateException> { cache.capabilities })
    }

    @Test
    fun containersComeFromMedia3ExtractorsRatherThanWindowsFfmpeg() {
        val containers = createAndroidMediampCapabilities(emptyList()).playbackProfile.containers

        assertTrue(PlayerMediaContainer.Mkv in containers)
        assertTrue(PlayerMediaContainer.Mp4 in containers)
        assertTrue(PlayerMediaContainer.MpegTs in containers)
        assertTrue(PlayerMediaContainer.Flv in containers)
        assertFalse(PlayerMediaContainer.Asf in containers)
    }

    @Test
    fun textSubtitlesSupportExternalUrlsWhileBitmapSubtitlesRemainEmbedded() {
        val profiles = createAndroidMediampCapabilities(emptyList()).playbackProfile.subtitles.profiles
            .associate { it.format to it.deliveries }

        for (format in listOf(PlayerSubtitleFormat.Srt, PlayerSubtitleFormat.Ass, PlayerSubtitleFormat.Ssa)) {
            assertEquals(setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl), profiles[format])
        }
        assertEquals(
            setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl, PlayerSubtitleDelivery.HlsSegment),
            profiles[PlayerSubtitleFormat.WebVtt],
        )
        for (format in listOf(PlayerSubtitleFormat.Pgs, PlayerSubtitleFormat.VobSub, PlayerSubtitleFormat.DvbSub)) {
            assertEquals(setOf(PlayerSubtitleDelivery.Embedded), profiles[format])
        }
        assertFalse(PlayerSubtitleFormat.DvdSub in profiles)
        assertTrue(profiles.values.none { PlayerSubtitleDelivery.BurnInRequired in it })
    }

    @Test
    fun hlsAuthenticatedRangeRequestsAndPlaybackControlsAreNegotiated() {
        val capabilities = createAndroidMediampCapabilities(emptyList())

        assertEquals(
            setOf(PlayerStreamingProtocol.Http, PlayerStreamingProtocol.Https, PlayerStreamingProtocol.Hls),
            capabilities.playbackProfile.network.protocols,
        )
        assertTrue(capabilities.playbackProfile.network.supportsCustomHttpHeaders)
        assertTrue(capabilities.playbackProfile.network.supportsRangeSeek)
        assertTrue(capabilities.supportsSeek)
        assertTrue(capabilities.supportsPlaybackSpeedChange)
        assertTrue(capabilities.supportsMultipleAudioTracks)
        assertTrue(capabilities.supportsMultipleSubtitleTracks)
        assertTrue(capabilities.supportsVideoTrackSelection)
        assertTrue(capabilities.supportsSourceSelection)
        assertTrue(capabilities.supportsExternalSubtitles)
        assertFalse(capabilities.supportsStatsOverlay)
    }

    @Test
    fun androidViewSurfaceDoesNotRequireNativeBindOrInventSurfaceEvents() {
        val capabilities = createAndroidMediampCapabilities(emptyList())

        assertFalse(capabilities.supportsSurfaceBinding)
        assertEquals(setOf(PlayerSurfaceHost.AndroidSurface), capabilities.surfaceCapabilities.supportedHosts)
        assertEquals(setOf(PlayerRenderPath.PlatformSurface), capabilities.surfaceCapabilities.renderPaths)
        assertFalse(capabilities.eventCapabilities.supportsSurfaceChanged)
        assertTrue(capabilities.eventCapabilities.supportsSeekCompleted)
        assertFalse(capabilities.eventCapabilities.supportsPauseCheckpoint)
    }
}

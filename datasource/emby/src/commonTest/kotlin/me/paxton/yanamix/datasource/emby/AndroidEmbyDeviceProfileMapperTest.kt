package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAudioCodec
import me.paxton.yanamix.datasource.api.DatasourceAudioPlaybackCapabilities
import me.paxton.yanamix.datasource.api.DatasourceMediaContainer
import me.paxton.yanamix.datasource.api.DatasourceNetworkPlaybackCapabilities
import me.paxton.yanamix.datasource.api.DatasourcePlaybackControlCapabilities
import me.paxton.yanamix.datasource.api.DatasourcePlaybackProfile
import me.paxton.yanamix.datasource.api.DatasourceStreamingProtocol
import me.paxton.yanamix.datasource.api.DatasourceSubtitleDelivery
import me.paxton.yanamix.datasource.api.DatasourceSubtitleFormat
import me.paxton.yanamix.datasource.api.DatasourceSubtitlePlaybackCapabilities
import me.paxton.yanamix.datasource.api.DatasourceSubtitleProfile
import me.paxton.yanamix.datasource.api.DatasourceVideoDecoder
import me.paxton.yanamix.datasource.api.DatasourceVideoPlaybackCapabilities
import me.paxton.yanamix.datasource.emby.mapper.toEmbyDeviceProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidEmbyDeviceProfileMapperTest {
    @Test
    fun limitedDeviceKeepsItsHevcBitDepthAndDoesNotTreatPassthroughAsDecoding() {
        // Datasource-neutral fixture for an Android device with HEVC Main but no Main10 decoder.
        // A connected output's AC3 passthrough must not become a local decoding promise.
        val profile = DatasourcePlaybackProfile(
            containers = setOf(DatasourceMediaContainer.Mkv, DatasourceMediaContainer.Mp4, DatasourceMediaContainer.MpegTs),
            video = DatasourceVideoPlaybackCapabilities(
                decoders = setOf(DatasourceVideoDecoder.H264, DatasourceVideoDecoder.Hevc8Bit),
            ),
            audio = DatasourceAudioPlaybackCapabilities(
                decoders = setOf(DatasourceAudioCodec.Aac, DatasourceAudioCodec.Mp3),
                passthrough = setOf(DatasourceAudioCodec.Ac3),
            ),
            network = DatasourceNetworkPlaybackCapabilities(protocols = setOf(DatasourceStreamingProtocol.Hls)),
            controls = DatasourcePlaybackControlCapabilities(supportsSeek = true),
        ).toEmbyDeviceProfile()

        val direct = profile.directPlayProfiles.single()
        assertEquals("mkv,mp4,ts", direct.container)
        assertEquals("h264,hevc", direct.videoCodec)
        assertEquals("aac,mp3", direct.audioCodec)
        assertEquals("8", profile.codecProfiles.single { it.codec == "hevc" }.conditions.single().value)
        assertFalse(profile.codecProfiles.any { it.codec.orEmpty().split(',').contains("ac3") })
        val transcode = profile.transcodingProfiles.single()
        assertEquals("hls", transcode.protocol)
        assertEquals("Auto", transcode.transcodeSeekInfo)
        assertEquals("aac,mp3", transcode.audioCodec)
    }

    @Test
    fun embeddedBitmapAndExternalTextSubtitleDeliveriesAreNotWidened() {
        val subtitles = DatasourcePlaybackProfile(
            subtitles = DatasourceSubtitlePlaybackCapabilities(
                profiles = setOf(
                    DatasourceSubtitleProfile(DatasourceSubtitleFormat.Pgs, setOf(DatasourceSubtitleDelivery.Embedded)),
                    DatasourceSubtitleProfile(DatasourceSubtitleFormat.VobSub, setOf(DatasourceSubtitleDelivery.Embedded)),
                    DatasourceSubtitleProfile(DatasourceSubtitleFormat.DvbSub, setOf(DatasourceSubtitleDelivery.Embedded)),
                    DatasourceSubtitleProfile(DatasourceSubtitleFormat.Ass, setOf(DatasourceSubtitleDelivery.ExternalUrl)),
                    DatasourceSubtitleProfile(DatasourceSubtitleFormat.Ssa, setOf(DatasourceSubtitleDelivery.ExternalUrl)),
                    DatasourceSubtitleProfile(DatasourceSubtitleFormat.WebVtt, setOf(DatasourceSubtitleDelivery.HlsSegment)),
                ),
            ),
        ).toEmbyDeviceProfile().subtitleProfiles

        assertEquals(
            setOf("pgssub" to "Embed", "vobsub" to "Embed", "dvbsub" to "Embed", "ass" to "External", "ssa" to "External", "vtt" to "Hls"),
            subtitles.map { it.format to it.method }.toSet(),
        )
        assertTrue(subtitles.none { it.method == "Encode" })
    }
}

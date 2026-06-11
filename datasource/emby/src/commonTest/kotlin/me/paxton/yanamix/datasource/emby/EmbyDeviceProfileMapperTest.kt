package me.paxton.yanamix.datasource.emby

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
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

class EmbyDeviceProfileMapperTest {
    @Test
    fun mapsPlaybackProfileToDirectTranscodeCodecAndSubtitleProfiles() {
        val deviceProfile = playbackProfile().toEmbyDeviceProfile()

        val directPlayProfile = deviceProfile.directPlayProfiles.single()
        assertEquals("Video", directPlayProfile.type)
        assertEquals("mkv,mka,mp4,m4v,mov,ts,m2ts,webm,avi,flv,asf", directPlayProfile.container)
        assertEquals("h264,hevc,vp9,av1,mpeg2video,mpeg4,vc1", directPlayProfile.videoCodec)
        assertEquals("aac,mp3,ac3,eac3,dts,flac,opus,vorbis,alac,truehd", directPlayProfile.audioCodec)

        val transcodingProfile = deviceProfile.transcodingProfiles.single()
        assertEquals("Video", transcodingProfile.type)
        assertEquals("ts", transcodingProfile.container)
        assertEquals("hls", transcodingProfile.protocol)
        assertEquals("Streaming", transcodingProfile.context)
        assertEquals("Auto", transcodingProfile.transcodeSeekInfo)

        val hevcProfile = assertNotNull(deviceProfile.codecProfiles.singleOrNull { it.codec == "hevc" })
        val hevcBitDepth = hevcProfile.conditions.single()
        assertEquals("LessThanEqual", hevcBitDepth.condition)
        assertEquals("VideoBitDepth", hevcBitDepth.property)
        assertEquals("10", hevcBitDepth.value)

        val audioProfile = assertNotNull(deviceProfile.codecProfiles.singleOrNull { it.type == "Audio" })
        assertTrue("dts" in audioProfile.codec.orEmpty())
        assertTrue("flac" in audioProfile.codec.orEmpty())
        assertTrue("opus" in audioProfile.codec.orEmpty())
        assertTrue("vorbis" in audioProfile.codec.orEmpty())
        assertTrue("alac" in audioProfile.codec.orEmpty())
        assertTrue("truehd" in audioProfile.codec.orEmpty())

        assertTrue(deviceProfile.subtitleProfiles.any { it.format == "pgssub" && it.method == "Embed" })
        assertTrue(deviceProfile.subtitleProfiles.any { it.format == "vobsub" && it.method == "Embed" })
        assertTrue(deviceProfile.subtitleProfiles.any { it.format == "dvdsub" && it.method == "Embed" })
        assertTrue(deviceProfile.subtitleProfiles.any { it.format == "dvbsub" && it.method == "Embed" })
        assertTrue(deviceProfile.subtitleProfiles.any { it.format == "srt" && it.method == "External" })
        assertTrue(deviceProfile.subtitleProfiles.any { it.format == "vtt" && it.method == "Hls" })
        assertTrue(deviceProfile.subtitleProfiles.none { it.method == "Encode" })
    }

    @Test
    fun burnInProfileMapsToEncodeDeliveryOnlyWhenExplicitlyRequested() {
        val profile = DatasourcePlaybackProfile(
            subtitles = DatasourceSubtitlePlaybackCapabilities(
                profiles = setOf(
                    DatasourceSubtitleProfile(
                        DatasourceSubtitleFormat.Pgs,
                        setOf(DatasourceSubtitleDelivery.BurnInRequired),
                    ),
                ),
            ),
        )

        val subtitleProfile = profile.toEmbyDeviceProfile().subtitleProfiles.single()

        assertEquals("pgssub", subtitleProfile.format)
        assertEquals("Encode", subtitleProfile.method)
    }

    private fun playbackProfile(): DatasourcePlaybackProfile = DatasourcePlaybackProfile(
        containers = setOf(
            DatasourceMediaContainer.Mkv,
            DatasourceMediaContainer.Mka,
            DatasourceMediaContainer.Mp4,
            DatasourceMediaContainer.M4v,
            DatasourceMediaContainer.Mov,
            DatasourceMediaContainer.MpegTs,
            DatasourceMediaContainer.M2ts,
            DatasourceMediaContainer.WebM,
            DatasourceMediaContainer.Avi,
            DatasourceMediaContainer.Flv,
            DatasourceMediaContainer.Asf,
        ),
        video = DatasourceVideoPlaybackCapabilities(
            decoders = setOf(
                DatasourceVideoDecoder.H264,
                DatasourceVideoDecoder.Hevc8Bit,
                DatasourceVideoDecoder.Hevc10Bit,
                DatasourceVideoDecoder.Vp9,
                DatasourceVideoDecoder.Av1,
                DatasourceVideoDecoder.Mpeg2,
                DatasourceVideoDecoder.Mpeg4Asp,
                DatasourceVideoDecoder.Vc1,
            ),
        ),
        audio = DatasourceAudioPlaybackCapabilities(
            decoders = setOf(
                DatasourceAudioCodec.Aac,
                DatasourceAudioCodec.Mp3,
                DatasourceAudioCodec.Ac3,
                DatasourceAudioCodec.Eac3,
                DatasourceAudioCodec.Dts,
                DatasourceAudioCodec.Flac,
                DatasourceAudioCodec.Opus,
                DatasourceAudioCodec.Vorbis,
                DatasourceAudioCodec.Alac,
                DatasourceAudioCodec.TrueHd,
            ),
        ),
        subtitles = DatasourceSubtitlePlaybackCapabilities(
            profiles = setOf(
                DatasourceSubtitleProfile(
                    DatasourceSubtitleFormat.Srt,
                    setOf(DatasourceSubtitleDelivery.Embedded, DatasourceSubtitleDelivery.ExternalUrl),
                ),
                DatasourceSubtitleProfile(
                    DatasourceSubtitleFormat.WebVtt,
                    setOf(
                        DatasourceSubtitleDelivery.Embedded,
                        DatasourceSubtitleDelivery.ExternalUrl,
                        DatasourceSubtitleDelivery.HlsSegment,
                    ),
                ),
                DatasourceSubtitleProfile(
                    DatasourceSubtitleFormat.Pgs,
                    setOf(DatasourceSubtitleDelivery.Embedded),
                ),
                DatasourceSubtitleProfile(
                    DatasourceSubtitleFormat.VobSub,
                    setOf(DatasourceSubtitleDelivery.Embedded),
                ),
                DatasourceSubtitleProfile(
                    DatasourceSubtitleFormat.DvdSub,
                    setOf(DatasourceSubtitleDelivery.Embedded),
                ),
                DatasourceSubtitleProfile(
                    DatasourceSubtitleFormat.DvbSub,
                    setOf(DatasourceSubtitleDelivery.Embedded),
                ),
            ),
        ),
        network = DatasourceNetworkPlaybackCapabilities(
            protocols = setOf(
                DatasourceStreamingProtocol.Http,
                DatasourceStreamingProtocol.Https,
                DatasourceStreamingProtocol.Hls,
            ),
            supportsCustomHttpHeaders = true,
            supportsRangeSeek = true,
        ),
        controls = DatasourcePlaybackControlCapabilities(
            supportsSeek = true,
            supportsResume = true,
        ),
    )
}

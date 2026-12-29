package me.paxton.yanamix.data.aggregation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.EpisodeMediaDelivery
import me.paxton.yanamix.domain.aggregation.EpisodeQualitySummary
import me.paxton.yanamix.domain.aggregation.EpisodeRecommendationReason
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.domain.settings.CrossServerAudioCodec
import me.paxton.yanamix.domain.settings.CrossServerHdrType
import me.paxton.yanamix.domain.settings.CrossServerRecommendationMode
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreset
import me.paxton.yanamix.domain.settings.comparisonOrder
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack

class EpisodeQualitySelectionTest {
    @Test
    fun userAudioSelectionWinsBeforeLanguageAndDefaultGroups() {
        val source = source(
            id = "source",
            audio = listOf(
                audio("preferred", "aac", language = "eng", channels = 8, bitrate = 1_000_000, isDefault = true),
                audio("chosen", "mp3", language = "deu", channels = 2, bitrate = 128_000),
            ),
        )

        val quality = selectBestEpisodeQuality(
            sources = listOf(source),
            userSelection = UserTrackSelection(audioTrackId = "chosen"),
            preferredAudioLanguage = "eng",
        )

        assertEquals("mp3", quality?.audioCodec)
        assertEquals(2, quality?.audioChannels)
    }

    @Test
    fun preferredLanguageGroupChoosesCodecThenChannelsThenBitrate() {
        val source = source(
            id = "source",
            audio = listOf(
                audio("lossy", "eac3", language = "en", channels = 8, bitrate = 1_500_000),
                audio("lossless-low", "flac", language = "eng", channels = 2, bitrate = 500_000),
                audio("lossless-best", "truehd", language = "en-US", channels = 6, bitrate = 3_000_000),
                audio("default", "truehd", language = "jpn", channels = 8, bitrate = 4_000_000, isDefault = true),
            ),
        )

        val quality = selectBestEpisodeQuality(listOf(source), null, "eng")

        assertEquals("truehd", quality?.audioCodec)
        assertEquals(6, quality?.audioChannels)
    }

    /** 偏好简体时，编码更好的繁体轨不得压过简体轨：先按脚本接近程度分档，再在档内比编码（work 2676d3de 第 10 项）。 */
    @Test
    fun preferredLanguageGroupKeepsExactScriptAheadOfBetterCodecInOtherScript() {
        val source = source(
            id = "source",
            audio = listOf(
                audio("hant-lossless", "truehd", language = "zh-Hant", channels = 8, bitrate = 4_000_000),
                audio("hans-lossy", "aac", language = "zh-Hans", channels = 2, bitrate = 192_000),
            ),
        )

        val quality = selectBestEpisodeQuality(listOf(source), null, "zh-Hans")

        assertEquals("aac", quality?.audioCodec)
    }

    @Test
    fun preferredLanguageGroupUsesModernCoreAndTraditionalLossyTiers() {
        val source = source(
            id = "source",
            audio = listOf(
                audio("traditional", "ac3", language = "eng", channels = 12, bitrate = 2_000_000),
                audio("core", "dts", language = "eng", channels = 8, bitrate = 1_500_000),
                audio("modern", "eac3", language = "eng", channels = 2, bitrate = 256_000),
            ),
        )

        val quality = selectBestEpisodeQuality(listOf(source), null, "eng")

        assertEquals("eac3", quality?.audioCodec)
        assertEquals(2, quality?.audioChannels)
    }

    @Test
    fun defaultGroupThenFirstTrackThenNoAudioCompleteTheFixedFallbackLayers() {
        val defaultGroup = source(
            id = "default-group",
            audio = listOf(
                audio("first", "mp3", language = "jpn"),
                audio("default-lossy", "aac", language = "deu", channels = 8, isDefault = true),
                audio("default-lossless", "flac", language = "fra", channels = 2, isDefault = true),
            ),
        )
        val firstOnly = source(
            id = "first-only",
            audio = listOf(
                audio("first", "mp3", language = "jpn"),
                audio("second", "flac", language = "deu"),
            ),
        )
        val noAudio = source(id = "no-audio", audio = emptyList())

        assertEquals("flac", selectBestEpisodeQuality(listOf(defaultGroup), null, "eng")?.audioCodec)
        assertEquals("mp3", selectBestEpisodeQuality(listOf(firstOnly), null, "eng")?.audioCodec)
        assertEquals(null, selectBestEpisodeQuality(listOf(noAudio), null, "eng")?.audioCodec)
    }

    @Test
    fun fixedSourceOrderPrefersResolutionBeforeDeliveryAndKeepsFirstOnFullTie() {
        val directHd = source("direct-hd", PlayerMediaDelivery.Direct, width = 1920, height = 1080)
        val transcodedUhd = source("transcoded-uhd", PlayerMediaDelivery.Transcoded, width = 3840, height = 2160)
        val sameUhdLater = source("same-later", PlayerMediaDelivery.Transcoded, width = 3840, height = 2160)

        val quality = selectBestEpisodeQuality(
            listOf(directHd, transcodedUhd, sameUhdLater),
            userSelection = null,
            preferredAudioLanguage = null,
        )

        assertEquals("transcoded-uhd", quality?.sourceId)
    }

    @Test
    fun resolutionComparesProgressiveLineCountInsteadOfPixelCount() {
        val wider1080 = quality("wider", width = 2048, height = 1080, frameRate = 24.0)
        val standard1080 = quality("standard", width = 1920, height = 1080, frameRate = 60.0)
        val criteria = listOf(CrossServerComparisonCriterion.Resolution, CrossServerComparisonCriterion.FrameRate)

        val comparison = compareQuality(standard1080, wider1080, criteria)

        assertEquals(1, comparison.order)
        assertEquals(CrossServerComparisonCriterion.FrameRate, comparison.decisiveCriterion)
    }

    @Test
    fun knownValuesBeatUnknownAndHdrVariantsTieBeforeFrameRate() {
        val unknown = quality("unknown", frameRate = 120.0)
        val sdr = quality("sdr", range = "SDR")
        val hdr10 = quality("hdr10", range = "HDR10", frameRate = 24.0)
        val dolbyVision = quality("dv", range = "Dolby Vision", frameRate = 60.0)
        val criteria = listOf(CrossServerComparisonCriterion.Hdr, CrossServerComparisonCriterion.FrameRate)

        assertEquals(1, compareQuality(sdr, unknown, criteria).order)
        assertEquals(1, compareQuality(hdr10, sdr, criteria).order)
        assertEquals(1, compareQuality(dolbyVision, hdr10, criteria).order)
        assertEquals(CrossServerComparisonCriterion.FrameRate, compareQuality(dolbyVision, hdr10, criteria).decisiveCriterion)
    }

    @Test
    fun dolbyVisionAliasesAndEitherRangeFieldBeatSdr() {
        val dolbyVision = quality("dv", range = "SDR", videoRange = "dolbyvision")
        val sdr = quality("sdr", range = "SDR")

        assertEquals(
            1,
            compareQuality(dolbyVision, sdr, listOf(CrossServerComparisonCriterion.Hdr)).order,
        )
    }

    @Test
    fun detailedHdrOrderCanRankRecognizedTypesWhileBasicKeepsHdrAboveSdr() {
        val hdr = candidate("hdr", quality("hdr", range = "DolbyVision"))
        val sdr = candidate("sdr", quality("sdr", range = "SDR"))
        val evaluation = CrossServerEpisodeEvaluation(hdr.episodeRef!!, listOf(hdr, sdr))
        val sdrFirst = listOf(CrossServerHdrType.Sdr) + CrossServerHdrType.entries.filterNot { it == CrossServerHdrType.Sdr }

        val basic = rankCrossServerEpisodeEvaluation(
            evaluation,
            CrossServerRecommendationPreferences(hdrOrder = sdrFirst),
        )
        val detailed = rankCrossServerEpisodeEvaluation(
            evaluation,
            CrossServerRecommendationPreferences(
                mode = CrossServerRecommendationMode.Detailed,
                detailedOrder = CrossServerRecommendationPreset.VideoQuality.comparisonOrder(),
                hdrOrder = sdrFirst,
            ),
        )

        assertEquals(ServerId("hdr"), basic.recommendedServerId)
        assertEquals(ServerId("sdr"), detailed.recommendedServerId)
    }

    @Test
    fun audioCodecUsesLosslessThreeLossyTiersUnknownAndDtsProfiles() {
        val dtsMa = quality("ma", audioCodec = "dts", audioProfile = "DTS-HD MA", channels = 2)
        val modern = quality("modern", audioCodec = "eac3", channels = 2)
        val dtsHra = quality("hra", audioCodec = "dts", audioProfile = "DTS-HD HRA", channels = 8)
        val traditional = quality("traditional", audioCodec = "ac3", channels = 12)
        val unknown = quality("unknown", audioCodec = "custom", channels = 12)
        val criteria = listOf(CrossServerComparisonCriterion.AudioCodec, CrossServerComparisonCriterion.AudioChannels)

        assertEquals(1, compareQuality(dtsMa, modern, criteria).order)
        assertEquals(1, compareQuality(modern, dtsHra, criteria).order)
        assertEquals(1, compareQuality(dtsHra, traditional, criteria).order)
        assertEquals(1, compareQuality(dtsHra, unknown, criteria).order)
    }

    @Test
    fun detailedAudioCodecOrderCanOverrideServerRankingButNotBasicDefaults() {
        val lossless = candidate("lossless", quality("lossless", audioCodec = "truehd"))
        val mp3 = candidate("mp3", quality("mp3", audioCodec = "mp3"))
        val evaluation = CrossServerEpisodeEvaluation(lossless.episodeRef!!, listOf(lossless, mp3))
        val reversed = CrossServerAudioCodec.entries.reversed()

        val basic = rankCrossServerEpisodeEvaluation(
            evaluation,
            CrossServerRecommendationPreferences(audioCodecOrder = reversed),
        )
        val detailed = rankCrossServerEpisodeEvaluation(
            evaluation,
            CrossServerRecommendationPreferences(
                mode = CrossServerRecommendationMode.Detailed,
                detailedOrder = CrossServerRecommendationPreset.AudioQuality.comparisonOrder(),
                audioCodecOrder = reversed,
            ),
        )

        assertEquals(ServerId("lossless"), basic.recommendedServerId)
        assertEquals(ServerId("mp3"), detailed.recommendedServerId)
    }

    @Test
    fun numericCriteriaRemainLexicographicAntisymmetricAndTransitive() {
        val low = EpisodeQualitySummary(
            sourceId = "low",
            delivery = EpisodeMediaDelivery.Direct,
            frameRate = 24.0,
            videoBitrate = 5_000_000,
            audioCodec = "aac",
            audioChannels = 2,
            audioBitrate = 128_000,
        )
        val medium = low.copy(
            sourceId = "medium",
            frameRate = 30.0,
            videoBitrate = 8_000_000,
            audioChannels = 6,
            audioBitrate = 640_000,
        )
        val high = medium.copy(
            sourceId = "high",
            frameRate = 60.0,
            videoBitrate = 16_000_000,
            audioBitrate = 1_500_000,
        )
        val criteria = listOf(
            CrossServerComparisonCriterion.FrameRate,
            CrossServerComparisonCriterion.VideoBitrate,
            CrossServerComparisonCriterion.AudioCodec,
            CrossServerComparisonCriterion.AudioChannels,
            CrossServerComparisonCriterion.AudioBitrate,
        )

        assertEquals(1, compareQuality(medium, low, criteria).order)
        assertEquals(1, compareQuality(high, medium, criteria).order)
        assertEquals(1, compareQuality(high, low, criteria).order)
        assertEquals(-1, compareQuality(low, high, criteria).order)

        val sameVideoLowAudio = high.copy(sourceId = "same-low-audio", audioChannels = 2, audioBitrate = 128_000)
        val sameVideoHighAudio = high.copy(sourceId = "same-high-audio", audioChannels = 6, audioBitrate = 640_000)
        assertEquals(1, compareQuality(sameVideoHighAudio, sameVideoLowAudio, criteria).order)
        assertEquals(
            CrossServerComparisonCriterion.AudioChannels,
            compareQuality(sameVideoHighAudio, sameVideoLowAudio, criteria).decisiveCriterion,
        )
        val sameChannelsHigherBitrate = sameVideoHighAudio.copy(sourceId = "higher-audio-bitrate", audioBitrate = 1_500_000)
        assertEquals(
            CrossServerComparisonCriterion.AudioBitrate,
            compareQuality(sameChannelsHigherBitrate, sameVideoHighAudio, criteria).decisiveCriterion,
        )
    }

    @Test
    fun basicAndDetailedOrdersOnlyChangeServerRanking() {
        val current = candidate("current", quality("current", delivery = EpisodeMediaDelivery.Transcoded, width = 3840, height = 2160), current = true)
        val other = candidate("other", quality("other", delivery = EpisodeMediaDelivery.Direct, width = 1920, height = 1080))
        val base = CrossServerEpisodeEvaluation(current.episodeRef!!, listOf(current, other))
        val directOrder = listOf(
            CrossServerComparisonCriterion.Delivery,
            CrossServerComparisonCriterion.Resolution,
            CrossServerComparisonCriterion.Hdr,
            CrossServerComparisonCriterion.FrameRate,
            CrossServerComparisonCriterion.VideoBitrate,
            CrossServerComparisonCriterion.AudioCodec,
            CrossServerComparisonCriterion.AudioChannels,
            CrossServerComparisonCriterion.AudioBitrate,
        )

        val videoWinner = rankCrossServerEpisodeEvaluation(base, CrossServerRecommendationPreferences())
        val directWinner = rankCrossServerEpisodeEvaluation(
            base,
            CrossServerRecommendationPreferences(basicPreset = CrossServerRecommendationPreset.DirectPlayback),
        )
        val detailedWinner = rankCrossServerEpisodeEvaluation(
            base,
            CrossServerRecommendationPreferences(
                mode = CrossServerRecommendationMode.Detailed,
                detailedOrder = directOrder,
            ),
        )

        assertEquals(ServerId("current"), videoWinner.recommendedServerId)
        assertEquals(EpisodeRecommendationReason.HigherResolution, videoWinner.recommendationReason)
        assertEquals(ServerId("other"), directWinner.recommendedServerId)
        assertEquals(ServerId("other"), detailedWinner.recommendedServerId)
    }

    @Test
    fun autoRecommendationOffClearsWinnerWithoutChangingCandidates() {
        val only = candidate("only", quality("only"))
        val base = CrossServerEpisodeEvaluation(only.episodeRef!!, listOf(only))

        val ranked = rankCrossServerEpisodeEvaluation(
            base,
            CrossServerRecommendationPreferences(automaticServerRecommendationEnabled = false),
        )

        assertEquals(base.candidates, ranked.candidates)
        assertEquals(null, ranked.recommendedServerId)
        assertEquals(null, ranked.recommendationReason)
    }

    @Test
    fun detailedOrderRequiresAllCriteriaExactlyOnce() {
        assertFailsWith<IllegalArgumentException> {
            CrossServerRecommendationPreferences(
                mode = CrossServerRecommendationMode.Detailed,
                detailedOrder = listOf(CrossServerComparisonCriterion.Resolution),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            CrossServerRecommendationPreferences(hdrOrder = listOf(CrossServerHdrType.DolbyVision))
        }
        assertFailsWith<IllegalArgumentException> {
            CrossServerRecommendationPreferences(audioCodecOrder = listOf(CrossServerAudioCodec.TrueHd))
        }
    }

    private fun source(
        id: String,
        delivery: PlayerMediaDelivery = PlayerMediaDelivery.Direct,
        width: Int = 1920,
        height: Int = 1080,
        audio: List<PlayerAudioTrack> = listOf(audio("audio", "aac", channels = 2)),
    ) = PlayerMediaSource(
        id = id,
        uri = "https://media/$id",
        delivery = delivery,
        tracks = PlayerTracks(
            video = listOf(PlayerVideoTrack("video", "hevc", width = width, height = height)),
            audio = audio,
        ),
    )

    private fun audio(
        id: String,
        codec: String,
        language: String? = null,
        channels: Int? = null,
        bitrate: Long? = null,
        isDefault: Boolean = false,
    ) = PlayerAudioTrack(id, codec, language, channels = channels, bitrate = bitrate, isDefault = isDefault)

    private fun quality(
        id: String,
        delivery: EpisodeMediaDelivery = EpisodeMediaDelivery.Direct,
        width: Int? = null,
        height: Int? = null,
        range: String? = null,
        videoRange: String? = null,
        frameRate: Double? = null,
        audioCodec: String? = null,
        audioProfile: String? = null,
        channels: Int? = null,
    ) = EpisodeQualitySummary(
        sourceId = id,
        delivery = delivery,
        width = width,
        height = height,
        videoRangeType = range,
        videoRange = videoRange,
        frameRate = frameRate,
        audioCodec = audioCodec,
        audioProfile = audioProfile,
        audioChannels = channels,
    )

    private fun candidate(server: String, quality: EpisodeQualitySummary, current: Boolean = false): CrossServerEpisodeCandidate {
        val serverId = ServerId(server)
        val ref = MediaRef(serverId, MediaId("episode"))
        val match = MediaMatch(
            ref = ref,
            server = ServerProfile(serverId, server, "https://$server"),
            item = MediaItem(ref, "Media", MediaType.Episode),
            confidence = MatchConfidence.Strong,
            isCurrentServer = current,
        )
        return CrossServerEpisodeCandidate(
            match = match,
            episodeRef = ref,
            seasonNumber = 1,
            episodeNumber = 1,
            availability = if (current) CrossServerEpisodeAvailability.CurrentServer(quality)
            else CrossServerEpisodeAvailability.Available(quality),
        )
    }
}

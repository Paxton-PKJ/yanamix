package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeUnavailableReason
import me.paxton.yanamix.domain.aggregation.EpisodeMediaDelivery
import me.paxton.yanamix.domain.aggregation.EpisodeQualitySummary
import me.paxton.yanamix.domain.aggregation.EpisodeRecommendationReason
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class CrossServerCardPresentationTest {
    private val current = match("current", current = true)
    private val other = match("other")
    private val sourceRef = MediaRef(current.server.id, MediaId("e5"))
    private val otherEpisodeRef = MediaRef(other.server.id, MediaId("e5"))

    @Test
    fun posterUsesOnlyTheMatchingServersPrimaryImage() {
        val match = match(
            id = "poster",
            images = listOf(
                MediaImage("https://example.invalid/backdrop", kind = MediaImageKind.Backdrop),
                MediaImage("https://example.invalid/primary", kind = MediaImageKind.Primary),
                MediaImage("https://example.invalid/thumbnail", kind = MediaImageKind.Thumbnail),
            ),
        )

        assertEquals("https://example.invalid/primary", crossServerPosterUrl(match))
    }

    @Test
    fun posterDoesNotFallBackWhenPrimaryImageIsMissing() {
        val match = match(
            id = "no-primary",
            images = listOf(
                MediaImage("https://example.invalid/backdrop", kind = MediaImageKind.Backdrop),
                MediaImage("https://example.invalid/thumbnail", kind = MediaImageKind.Thumbnail),
            ),
        )

        assertNull(crossServerPosterUrl(match))
    }

    @Test
    fun availableRecommendationShowsOnlyRealQualityFieldsAndReason() {
        val quality = EpisodeQualitySummary(
            sourceId = "source",
            delivery = EpisodeMediaDelivery.Direct,
            width = 3840,
            height = 2160,
            videoBitrate = 24_600_000,
            videoCodec = "hevc",
            frameRate = 23.976,
            videoRangeType = "HDR10",
            audioCodec = "truehd",
            audioChannelLayout = "7.1",
        )
        val presentation = crossServerCardPresentation(
            match = other,
            evaluationState = readyState(
                CrossServerEpisodeAvailability.Available(quality),
                recommended = true,
            ),
            language = AppDisplayLanguage.SimplifiedChinese,
        )

        assertEquals("S02E05", presentation.episodeLabel)
        assertEquals("可用", presentation.status)
        assertNull(presentation.statusKind)
        assertEquals("可直放", presentation.deliveryLabel)
        assertEquals(
            listOf(
                CrossServerMediaInfoRow(CrossServerMediaInfoKind.Resolution, "分辨率", "2160p · HDR10"),
                CrossServerMediaInfoRow(CrossServerMediaInfoKind.FrameRate, "帧率", "23.976 fps"),
                CrossServerMediaInfoRow(CrossServerMediaInfoKind.Video, "编码", "hevc · 24600 kbps"),
                CrossServerMediaInfoRow(CrossServerMediaInfoKind.Audio, "音频", "truehd · 7.1"),
            ),
            presentation.mediaInfoRows,
        )
        assertEquals(
            listOf("可直放", "2160p · HDR10", "23.976 fps", "hevc · 24600 kbps", "truehd · 7.1"),
            presentation.qualityLines,
        )
        assertTrue(presentation.isRecommended)
        assertEquals("自动优选 · 可直放", presentation.recommendationDescription)
    }

    @Test
    fun missingQualityFieldsAreOmittedRatherThanInvented() {
        val presentation = crossServerCardPresentation(
            match = other,
            evaluationState = readyState(
                CrossServerEpisodeAvailability.Available(
                    EpisodeQualitySummary(sourceId = "source", delivery = EpisodeMediaDelivery.Unknown),
                ),
            ),
            language = AppDisplayLanguage.SimplifiedChinese,
        )

        assertEquals(listOf("播放方式未知"), presentation.qualityLines)
        assertFalse(presentation.qualityLines.any { "0×0" in it || "SDR" in it || "0 kbps" in it })
        assertFalse(presentation.isRecommended)
        assertNull(presentation.recommendationDescription)
    }

    @Test
    fun currentServerKeepsCurrentIdentityWhenItAlsoWinsRecommendation() {
        val presentation = crossServerCardPresentation(
            match = current,
            evaluationState = readyState(CrossServerEpisodeAvailability.CurrentServer(null), recommended = true),
            language = AppDisplayLanguage.SimplifiedChinese,
        )

        assertTrue(presentation.isCurrentServer)
        assertEquals("当前", presentation.status)
        assertNull(presentation.statusKind)
        assertTrue(presentation.isRecommended)
        assertEquals("自动优选 · 可直放", presentation.recommendationDescription)
    }

    @Test
    fun onlyAvailableRecommendationOmitsTheUniqueAvailabilityMarker() {
        val presentation = crossServerCardPresentation(
            match = other,
            evaluationState = readyState(
                availability = CrossServerEpisodeAvailability.Available(
                    EpisodeQualitySummary(sourceId = "source", delivery = EpisodeMediaDelivery.Direct),
                ),
                recommended = true,
                recommendationReason = EpisodeRecommendationReason.OnlyAvailable,
            ),
            language = AppDisplayLanguage.SimplifiedChinese,
        )

        assertTrue(presentation.isRecommended)
        assertEquals("自动优选", presentation.recommendationDescription)
    }

    @Test
    fun currentServerPresentationUsesProjectedMediaInfoRows() {
        val quality = EpisodeQualitySummary(
            sourceId = "current-source",
            delivery = EpisodeMediaDelivery.Transcoded,
            width = 1920,
            height = 1080,
            videoCodec = "h264",
            audioCodec = "aac",
            audioChannels = 2,
        )

        val presentation = crossServerCardPresentation(
            match = current,
            evaluationState = readyState(CrossServerEpisodeAvailability.CurrentServer(quality)),
            language = AppDisplayLanguage.SimplifiedChinese,
        )

        assertEquals(3, presentation.mediaInfoRows.size)
        assertEquals("1080p", presentation.mediaInfoRows[0].value)
        assertEquals("h264", presentation.mediaInfoRows[1].value)
        assertEquals("aac · 2 声道", presentation.mediaInfoRows[2].value)
    }

    @Test
    fun integerFrameRateOmitsDecimalSuffix() {
        val presentation = crossServerCardPresentation(
            match = other,
            evaluationState = readyState(
                CrossServerEpisodeAvailability.Available(
                    EpisodeQualitySummary(
                        sourceId = "source",
                        delivery = EpisodeMediaDelivery.Direct,
                        frameRate = 60.0,
                    ),
                ),
            ),
            language = AppDisplayLanguage.SimplifiedChinese,
        )

        assertEquals(
            CrossServerMediaInfoRow(CrossServerMediaInfoKind.FrameRate, "帧率", "60 fps"),
            presentation.mediaInfoRows.single(),
        )
    }

    @Test
    fun missingEpisodeUsesTheNewLocalizedCopy() {
        val presentation = crossServerCardPresentation(
            match = other,
            evaluationState = readyState(
                CrossServerEpisodeAvailability.Unavailable(CrossServerEpisodeUnavailableReason.MissingEpisode),
            ),
            language = AppDisplayLanguage.SimplifiedChinese,
        )

        assertEquals("缺少该集", presentation.status)
        assertEquals(CrossServerCardStatusKind.Unavailable, presentation.statusKind)
    }

    private fun readyState(
        availability: CrossServerEpisodeAvailability,
        recommended: Boolean = false,
        recommendationReason: EpisodeRecommendationReason = EpisodeRecommendationReason.DirectPlayback,
    ): CrossServerEpisodeEvaluationState.Ready {
        val candidateMatch = if (availability is CrossServerEpisodeAvailability.CurrentServer) current else other
        val candidateRef = if (candidateMatch.isCurrentServer) sourceRef else otherEpisodeRef
        return CrossServerEpisodeEvaluationState.Ready(
            CrossServerEpisodeEvaluation(
                sourceEpisodeRef = sourceRef,
                candidates = listOf(
                    CrossServerEpisodeCandidate(candidateMatch, candidateRef, 2, 5, availability),
                ),
                recommendedServerId = candidateMatch.server.id.takeIf { recommended },
                recommendedEpisodeRef = candidateRef.takeIf { recommended },
                recommendationReason = recommendationReason.takeIf { recommended },
            ),
        )
    }

    private fun match(
        id: String,
        current: Boolean = false,
        images: List<MediaImage> = emptyList(),
    ): MediaMatch {
        val serverId = ServerId(id)
        val ref = MediaRef(serverId, MediaId("series"))
        return MediaMatch(
            ref = ref,
            server = ServerProfile(serverId, id.replaceFirstChar(Char::uppercase), "https://example.invalid"),
            item = MediaItem(ref, "Series", MediaType.Series, images = images),
            confidence = if (current) MatchConfidence.Strong else MatchConfidence.Weak,
            isCurrentServer = current,
        )
    }
}

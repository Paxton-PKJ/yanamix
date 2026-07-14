package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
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
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class CrossServerCardPresentationTest {
    private val current = match("current", current = true)
    private val other = match("other")
    private val sourceRef = MediaRef(current.server.id, MediaId("e5"))
    private val otherEpisodeRef = MediaRef(other.server.id, MediaId("e5"))

    @Test
    fun availableRecommendationShowsOnlyRealQualityFieldsAndReason() {
        val quality = EpisodeQualitySummary(
            sourceId = "source",
            delivery = EpisodeMediaDelivery.Direct,
            width = 3840,
            height = 2160,
            videoBitrate = 24_600_000,
            videoCodec = "hevc",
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
        assertEquals(listOf("可直放", "3840×2160 · HDR10", "hevc · 24600 kbps", "truehd · 7.1"), presentation.qualityLines)
        assertEquals("自动优选 · 可直放", presentation.recommendation)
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
        assertNull(presentation.recommendation)
    }

    @Test
    fun currentServerRemainsCurrentAndCannotBecomeRecommendation() {
        val presentation = crossServerCardPresentation(
            match = current,
            evaluationState = readyState(CrossServerEpisodeAvailability.CurrentServer, recommended = true),
            language = AppDisplayLanguage.SimplifiedChinese,
        )

        assertTrue(presentation.isCurrentServer)
        assertEquals("当前", presentation.status)
        assertNull(presentation.recommendation)
    }

    private fun readyState(
        availability: CrossServerEpisodeAvailability,
        recommended: Boolean = false,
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
                recommendationReason = EpisodeRecommendationReason.DirectPlayback.takeIf { recommended },
            ),
        )
    }

    private fun match(id: String, current: Boolean = false): MediaMatch {
        val serverId = ServerId(id)
        val ref = MediaRef(serverId, MediaId("series"))
        return MediaMatch(
            ref = ref,
            server = ServerProfile(serverId, id.replaceFirstChar(Char::uppercase), "https://example.invalid"),
            item = MediaItem(ref, "Series", MediaType.Series),
            confidence = if (current) MatchConfidence.Strong else MatchConfidence.Weak,
            isCurrentServer = current,
        )
    }
}

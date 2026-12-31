package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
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
import me.paxton.yanamix.ui.strings.resolve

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
    fun availableRecommendationShowsOnlyRealQualityFieldsAndReason() = runTest {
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
        )

        val lang = AppDisplayLanguage.SimplifiedChinese
        assertEquals("S02E05", presentation.episodeLabel)
        assertEquals("可用", presentation.status?.resolve(lang))
        assertNull(presentation.statusKind)
        assertEquals("可直放", presentation.deliveryLabel?.resolve(lang))
        assertEquals(
            listOf(
                Triple(CrossServerMediaInfoKind.Resolution, "分辨率", "2160p · HDR10"),
                Triple(CrossServerMediaInfoKind.FrameRate, "帧率", "23.976 fps"),
                Triple(CrossServerMediaInfoKind.Video, "编码", "hevc · 24600 kbps"),
                Triple(CrossServerMediaInfoKind.Audio, "音频", "truehd · 7.1"),
            ),
            presentation.mediaInfoRows.map { Triple(it.kind, it.label.resolve(lang), it.value.resolve(lang)) },
        )
        assertEquals(
            listOf("可直放", "2160p · HDR10", "23.976 fps", "hevc · 24600 kbps", "truehd · 7.1"),
            presentation.qualityLines.map { it.resolve(lang) },
        )
        assertTrue(presentation.isRecommended)
        assertEquals("自动优选 · 可直放", presentation.recommendationDescription?.resolve(lang))
    }

    @Test
    fun missingQualityFieldsAreOmittedRatherThanInvented() = runTest {
        val presentation = crossServerCardPresentation(
            match = other,
            evaluationState = readyState(
                CrossServerEpisodeAvailability.Available(
                    EpisodeQualitySummary(sourceId = "source", delivery = EpisodeMediaDelivery.Unknown),
                ),
            ),
        )

        val qualityLines = presentation.qualityLines.map { it.resolve(AppDisplayLanguage.SimplifiedChinese) }
        assertEquals(listOf("播放方式未知"), qualityLines)
        assertFalse(qualityLines.any { "0×0" in it || "SDR" in it || "0 kbps" in it })
        assertFalse(presentation.isRecommended)
        assertNull(presentation.recommendationDescription)
    }

    @Test
    fun currentServerKeepsCurrentIdentityWhenItAlsoWinsRecommendation() = runTest {
        val presentation = crossServerCardPresentation(
            match = current,
            evaluationState = readyState(CrossServerEpisodeAvailability.CurrentServer(null), recommended = true),
        )

        val lang = AppDisplayLanguage.SimplifiedChinese
        assertTrue(presentation.isCurrentServer)
        assertEquals("当前", presentation.status?.resolve(lang))
        assertNull(presentation.statusKind)
        assertTrue(presentation.isRecommended)
        assertEquals("自动优选 · 可直放", presentation.recommendationDescription?.resolve(lang))
    }

    @Test
    fun onlyAvailableRecommendationOmitsTheUniqueAvailabilityMarker() = runTest {
        val presentation = crossServerCardPresentation(
            match = other,
            evaluationState = readyState(
                availability = CrossServerEpisodeAvailability.Available(
                    EpisodeQualitySummary(sourceId = "source", delivery = EpisodeMediaDelivery.Direct),
                ),
                recommended = true,
                recommendationReason = EpisodeRecommendationReason.OnlyAvailable,
            ),
        )

        assertTrue(presentation.isRecommended)
        assertEquals("自动优选", presentation.recommendationDescription?.resolve(AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun currentServerPresentationUsesProjectedMediaInfoRows() = runTest {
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
        )

        val lang = AppDisplayLanguage.SimplifiedChinese
        assertEquals(3, presentation.mediaInfoRows.size)
        assertEquals("1080p", presentation.mediaInfoRows[0].value.resolve(lang))
        assertEquals("h264", presentation.mediaInfoRows[1].value.resolve(lang))
        assertEquals("aac · 2 声道", presentation.mediaInfoRows[2].value.resolve(lang))
    }

    @Test
    fun integerFrameRateOmitsDecimalSuffix() = runTest {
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
        )

        val lang = AppDisplayLanguage.SimplifiedChinese
        val row = presentation.mediaInfoRows.single()
        assertEquals(
            Triple(CrossServerMediaInfoKind.FrameRate, "帧率", "60 fps"),
            Triple(row.kind, row.label.resolve(lang), row.value.resolve(lang)),
        )
    }

    @Test
    fun missingEpisodeUsesTheNewLocalizedCopy() = runTest {
        val presentation = crossServerCardPresentation(
            match = other,
            evaluationState = readyState(
                CrossServerEpisodeAvailability.Unavailable(CrossServerEpisodeUnavailableReason.MissingEpisode),
            ),
        )

        assertEquals("缺少该集", presentation.status?.resolve(AppDisplayLanguage.SimplifiedChinese))
        assertEquals(CrossServerCardStatusKind.Unavailable, presentation.statusKind)
    }

    @Test
    fun partialCheckingStateKeepsCompletedCardsReadyWhileSiblingIsChecking() = runTest {
        val checkingSibling = match("checking-sibling")
        val missingSibling = match("missing-sibling")
        val quality = EpisodeQualitySummary(
            sourceId = "source",
            delivery = EpisodeMediaDelivery.Direct,
            width = 1920,
            height = 1080,
            videoCodec = "hevc",
        )
        val evaluationState = CrossServerEpisodeEvaluationState.Checking(
            sourceEpisodeRef = sourceRef,
            seasonNumber = 2,
            episodeNumber = 5,
            checkingMatchRefs = setOf(checkingSibling.ref),
            evaluation = CrossServerEpisodeEvaluation(
                sourceEpisodeRef = sourceRef,
                candidates = listOf(
                    CrossServerEpisodeCandidate(
                        match = other,
                        episodeRef = otherEpisodeRef,
                        seasonNumber = 2,
                        episodeNumber = 5,
                        availability = CrossServerEpisodeAvailability.Available(quality),
                    ),
                    CrossServerEpisodeCandidate(
                        match = missingSibling,
                        episodeRef = null,
                        seasonNumber = 2,
                        episodeNumber = 5,
                        availability = CrossServerEpisodeAvailability.Unavailable(
                            CrossServerEpisodeUnavailableReason.MissingEpisode,
                        ),
                    ),
                ),
                recommendedServerId = other.server.id,
                recommendedEpisodeRef = otherEpisodeRef,
                recommendationReason = EpisodeRecommendationReason.OnlyAvailable,
            ),
        )

        val lang = AppDisplayLanguage.SimplifiedChinese
        val readyPresentation = crossServerCardPresentation(other, evaluationState)
        assertEquals("S02E05", readyPresentation.episodeLabel)
        assertEquals("可用", readyPresentation.status?.resolve(lang))
        assertNull(readyPresentation.statusKind)
        assertEquals("可直放", readyPresentation.deliveryLabel?.resolve(lang))
        assertTrue(readyPresentation.isRecommended)
        assertEquals(2, readyPresentation.mediaInfoRows.size)

        val checkingPresentation = crossServerCardPresentation(checkingSibling, evaluationState)
        assertEquals("S02E05", checkingPresentation.episodeLabel)
        assertEquals("正在检测", checkingPresentation.status?.resolve(lang))
        assertEquals(CrossServerCardStatusKind.Checking, checkingPresentation.statusKind)
        assertFalse(checkingPresentation.isRecommended)

        val missingPresentation = crossServerCardPresentation(missingSibling, evaluationState)
        assertEquals("缺少该集", missingPresentation.status?.resolve(lang))
        assertEquals(CrossServerCardStatusKind.Unavailable, missingPresentation.statusKind)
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

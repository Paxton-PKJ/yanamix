package me.paxton.yanamix.feature.library

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.media.toMediaCardTypeLabelRes
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.applyPlatformLocale
import me.paxton.yanamix.ui.strings.common_list_separator
import org.jetbrains.compose.resources.getString

/**
 * 推荐区 Hero「两段速翻页 + 背景优先预加载」纯函数单测（§三–§八 全量重构）。
 *
 * 覆盖：舞台落位/主导页、两段速图片位移 vs 揭示遮罩（含恒 reveal≥imageShift 不变量）、内容错峰入场、
 * 视差位移/揭示裁剪边界、吸附时长、离屏预热优先级队列/并发窗口、可见资源就绪门控、信息行拼接。
 */
class LibraryRecommendationPagerDragTest {

    private val tolerance = 1e-4f

    // ── §五/§八 舞台落位与主导页 ────────────────────────────────────────────────

    @Test
    fun restStageRendersOnlyCurrentPage() {
        val placements = recommendationStagePlacements(RecommendationStage.Rest(index = 2))
        assertEquals(1, placements.size)
        assertEquals(
            RecommendationStagePlacement(
                index = 2,
                role = RecommendationStageRole.Current,
                direction = 0,
                progress = 0f,
            ),
            placements.single(),
        )
    }

    @Test
    fun transitionStageStacksOutgoingBelowIncoming() {
        val placements = recommendationStagePlacements(
            RecommendationStage.Transition(fromIndex = 0, toIndex = 1, direction = 1, progress = 0.3f),
        )
        assertEquals(2, placements.size)
        // 离场页在前（下层），入场页在后（上层）。
        assertEquals(RecommendationStageRole.Outgoing, placements[0].role)
        assertEquals(0, placements[0].index)
        assertEquals(RecommendationStageRole.Incoming, placements[1].role)
        assertEquals(1, placements[1].index)
        placements.forEach {
            assertEquals(1, it.direction)
            assertEquals(0.3f, it.progress, tolerance)
        }
    }

    @Test
    fun transitionStageCoercesProgressIntoUnitRange() {
        val placements = recommendationStagePlacements(
            RecommendationStage.Transition(fromIndex = 0, toIndex = 1, direction = 1, progress = 1.5f),
        )
        placements.forEach { assertEquals(1f, it.progress, tolerance) }
    }

    @Test
    fun degenerateTransitionWithEqualIndexesFallsBackToSingleCurrentPage() {
        val placements = recommendationStagePlacements(
            RecommendationStage.Transition(fromIndex = 2, toIndex = 2, direction = 1, progress = 0.4f),
        )
        assertEquals(1, placements.size)
        assertEquals(RecommendationStageRole.Current, placements.single().role)
        assertEquals(2, placements.single().index)
    }

    @Test
    fun dominantIndexTracksRestIndex() {
        assertEquals(5, recommendationDominantIndex(RecommendationStage.Rest(index = 5)))
    }

    @Test
    fun dominantIndexSwitchesToTargetAtOrPastHalfProgress() {
        val forward = { p: Float ->
            recommendationDominantIndex(
                RecommendationStage.Transition(fromIndex = 0, toIndex = 1, direction = 1, progress = p),
            )
        }
        assertEquals(0, forward(0.49f))
        assertEquals(1, forward(0.5f))
        assertEquals(1, forward(0.7f))
    }

    // ── §五 两段速：图片慢（smoothstep）vs 揭示遮罩快，恒 reveal ≥ imageShift ─────────

    @Test
    fun imageShiftIsSmoothstepWithClampedEndpoints() {
        assertEquals(0f, recommendationImageShiftFraction(-1f), tolerance)
        assertEquals(0f, recommendationImageShiftFraction(0f), tolerance)
        assertEquals(0.5f, recommendationImageShiftFraction(0.5f), tolerance)
        assertEquals(1f, recommendationImageShiftFraction(1f), tolerance)
        assertEquals(1f, recommendationImageShiftFraction(2f), tolerance)
    }

    @Test
    fun revealFractionClampsEndpointsAndLeadsMidway() {
        assertEquals(0f, recommendationRevealFraction(0f), tolerance)
        assertEquals(1f, recommendationRevealFraction(1f), tolerance)
        // reveal(0.5)=1-0.5^2.2≈0.7824，明显领先 imageShift(0.5)=0.5。
        assertEquals(0.78246f, recommendationRevealFraction(0.5f), 1e-3f)
    }

    @Test
    fun revealAlwaysLeadsOrTiesImageShiftAcrossWholeProgress() {
        // §五 核心不变量：遮罩恒不慢于图片位移；端点相等，内部严格领先。同时验证两者单调不减。
        var prevShift = -1f
        var prevReveal = -1f
        for (i in 0..100) {
            val p = i / 100f
            val shift = recommendationImageShiftFraction(p)
            val reveal = recommendationRevealFraction(p)
            assertTrue(reveal >= shift - tolerance, "reveal($p)=$reveal < imageShift=$shift")
            if (i in 1..99) {
                assertTrue(reveal > shift, "reveal($p)=$reveal 未严格领先 imageShift=$shift")
            }
            assertTrue(shift >= prevShift - tolerance, "imageShift 非单调于 $p")
            assertTrue(reveal >= prevReveal - tolerance, "reveal 非单调于 $p")
            prevShift = shift
            prevReveal = reveal
        }
        assertEquals(0f, recommendationImageShiftFraction(0f), tolerance)
        assertEquals(0f, recommendationRevealFraction(0f), tolerance)
        assertEquals(1f, recommendationImageShiftFraction(1f), tolerance)
        assertEquals(1f, recommendationRevealFraction(1f), tolerance)
    }

    @Test
    fun contentRevealHoldsUntilStaggerDelayThenRescales() {
        // 层 0 无延迟：等同整体揭示曲线。
        assertEquals(
            recommendationRevealFraction(0.4f),
            recommendationContentRevealFraction(progress = 0.4f, delayFraction = 0f),
            tolerance,
        )
        // 延迟前保持 0。
        assertEquals(0f, recommendationContentRevealFraction(progress = 0.5f, delayFraction = 0.5f), tolerance)
        // 延迟后按剩余进度重标定：progress=0.75, delay=0.5 → rescaled=0.5。
        assertEquals(
            recommendationRevealFraction(0.5f),
            recommendationContentRevealFraction(progress = 0.75f, delayFraction = 0.5f),
            tolerance,
        )
        // 进度满时任何层都完全入场。
        assertEquals(1f, recommendationContentRevealFraction(progress = 1f, delayFraction = 0.16f), tolerance)
    }

    // ── §四/§五 背景视差位移 ────────────────────────────────────────────────────

    @Test
    fun imageTranslationIsZeroBeforeMeasurementAndForCurrentPage() {
        assertEquals(
            0f,
            recommendationImageTranslationPx(RecommendationStageRole.Incoming, 1, 0.3f, pageWidthPx = 0f),
            tolerance,
        )
        assertEquals(
            0f,
            recommendationImageTranslationPx(RecommendationStageRole.Current, 1, 0.3f, pageWidthPx = 1000f),
            tolerance,
        )
    }

    @Test
    fun incomingConvergesFromLeadSideOutgoingDriftsOpposite() {
        val width = 1000f
        val parallaxAtFull = RecommendationImageParallaxFraction * width // 160
        // 去下一页（dir=+1）：入场页起始偏移最大、progress=1 收敛到 0。
        assertEquals(
            parallaxAtFull,
            recommendationImageTranslationPx(RecommendationStageRole.Incoming, 1, 0f, width),
            tolerance,
        )
        assertEquals(
            0f,
            recommendationImageTranslationPx(RecommendationStageRole.Incoming, 1, 1f, width),
            tolerance,
        )
        // 离场页朝反向（-dir）漂移，progress=1 达到最大位移。
        assertEquals(
            -parallaxAtFull,
            recommendationImageTranslationPx(RecommendationStageRole.Outgoing, 1, 1f, width),
            tolerance,
        )
        // 去上一页（dir=-1）：离场页朝 +x 漂移。
        assertEquals(
            parallaxAtFull,
            recommendationImageTranslationPx(RecommendationStageRole.Outgoing, -1, 1f, width),
            tolerance,
        )
    }

    // ── §五 入场页揭示裁剪边界 ──────────────────────────────────────────────────

    @Test
    fun incomingRevealBoundsSweepFromLeadEdge() {
        // 去下一页：从右缘向左揭示 [1-reveal,1]。
        val startForward = recommendationIncomingRevealBounds(direction = 1, progress = 0f)
        assertEquals(1f, startForward.leftFraction, tolerance)
        assertEquals(1f, startForward.rightFraction, tolerance)
        val endForward = recommendationIncomingRevealBounds(direction = 1, progress = 1f)
        assertEquals(0f, endForward.leftFraction, tolerance)
        assertEquals(1f, endForward.rightFraction, tolerance)
        // 去上一页：从左缘向右揭示 [0,reveal]。
        val startBack = recommendationIncomingRevealBounds(direction = -1, progress = 0f)
        assertEquals(0f, startBack.leftFraction, tolerance)
        assertEquals(0f, startBack.rightFraction, tolerance)
        val endBack = recommendationIncomingRevealBounds(direction = -1, progress = 1f)
        assertEquals(0f, endBack.leftFraction, tolerance)
        assertEquals(1f, endBack.rightFraction, tolerance)
    }

    // ── §六 左下三层内容错峰滑入/滑出 ────────────────────────────────────────────

    @Test
    fun contentTranslationSettlesAtZeroWhenFullyEntered() {
        assertEquals(
            0f,
            recommendationContentTranslationPx(RecommendationStageRole.Current, 1, 0.5f, 0, travelPx = 100f),
            tolerance,
        )
        // 入场页 progress=1：完全到位（0 偏移）。
        for (layer in 0..2) {
            assertEquals(
                0f,
                recommendationContentTranslationPx(RecommendationStageRole.Incoming, 1, 1f, layer, travelPx = 100f),
                tolerance,
            )
        }
        // 入场页 progress=0, 层 0：从来向侧起始 = direction*travel。
        assertEquals(
            100f,
            recommendationContentTranslationPx(RecommendationStageRole.Incoming, 1, 0f, 0, travelPx = 100f),
            tolerance,
        )
        // 离场页 progress=1：朝反向滑出满行程。
        assertEquals(
            -100f,
            recommendationContentTranslationPx(RecommendationStageRole.Outgoing, 1, 1f, 0, travelPx = 100f),
            tolerance,
        )
    }

    @Test
    fun laterContentLayersStartAfterEarlierOnesDueToStagger() {
        // 在同一中段进度，层 0（无延迟）已入场量应 ≥ 层 1 ≥ 层 2（错峰）。已入场量越大 → 剩余偏移越小。
        val p = 0.3f
        val travel = 100f
        val offset0 = recommendationContentTranslationPx(RecommendationStageRole.Incoming, 1, p, 0, travel)
        val offset1 = recommendationContentTranslationPx(RecommendationStageRole.Incoming, 1, p, 1, travel)
        val offset2 = recommendationContentTranslationPx(RecommendationStageRole.Incoming, 1, p, 2, travel)
        assertTrue(offset0 <= offset1 + tolerance, "层0剩余偏移应不大于层1：$offset0 vs $offset1")
        assertTrue(offset1 <= offset2 + tolerance, "层1剩余偏移应不大于层2：$offset1 vs $offset2")
        // 越界层沿用最后一层延迟（0.16），不抛异常。
        val offsetOob = recommendationContentTranslationPx(RecommendationStageRole.Incoming, 1, p, 9, travel)
        assertEquals(offset2, offsetOob, tolerance)
    }

    @Test
    fun contentAlphaCrossFadesBetweenOutgoingAndIncoming() {
        assertEquals(1f, recommendationContentAlpha(RecommendationStageRole.Current, 0.5f, 0), tolerance)
        // 入场：progress=0 全透明、progress=1 不透明。
        assertEquals(0f, recommendationContentAlpha(RecommendationStageRole.Incoming, 0f, 0), tolerance)
        assertEquals(1f, recommendationContentAlpha(RecommendationStageRole.Incoming, 1f, 0), tolerance)
        // 离场：progress=0 不透明、progress=1 全透明（与 imageShift 反相）。
        assertEquals(1f, recommendationContentAlpha(RecommendationStageRole.Outgoing, 0f, 0), tolerance)
        assertEquals(0f, recommendationContentAlpha(RecommendationStageRole.Outgoing, 1f, 0), tolerance)
    }

    // ── §八 松手吸附/回弹时长（按剩余行程等比缩放） ───────────────────────────────

    @Test
    fun settleDurationScalesWithRemainingTravel() {
        // 提交：剩余 = 1-magnitude。
        assertEquals(210, recommendationSettleDurationMillis(magnitude = 0.5f, complete = true, fullDurationMillis = 420))
        assertEquals(315, recommendationSettleDurationMillis(magnitude = 0.25f, complete = true, fullDurationMillis = 420))
        // 回弹：剩余 = magnitude。
        assertEquals(210, recommendationSettleDurationMillis(magnitude = 0.5f, complete = false, fullDurationMillis = 420))
    }

    @Test
    fun settleDurationNeverDropsToNonPositiveTween() {
        // 退化输入（剩余≈0）至少 1ms，避免 tween 非正时长；非产品限制。
        assertEquals(1, recommendationSettleDurationMillis(magnitude = 1f, complete = true, fullDurationMillis = 420))
        assertEquals(1, recommendationSettleDurationMillis(magnitude = 0f, complete = false, fullDurationMillis = 420))
    }

    // ── §三 背景优先离屏预热队列与并发窗口 ───────────────────────────────────────

    @Test
    fun preloadQueueIsEmptyForEmptyItemList() {
        assertTrue(recommendationPreloadQueue(itemCount = 0, currentIndex = 0).isEmpty())
    }

    @Test
    fun preloadQueueInterleavesNearPagesThenBackgroundsBeforeFarLogos() {
        val queue = recommendationPreloadQueue(itemCount = 4, currentIndex = 0)
        assertEquals(
            listOf(
                RecommendationPreloadSlot(0, RecommendationPreloadImageRole.Background),
                RecommendationPreloadSlot(0, RecommendationPreloadImageRole.Logo),
                RecommendationPreloadSlot(1, RecommendationPreloadImageRole.Background),
                RecommendationPreloadSlot(1, RecommendationPreloadImageRole.Logo),
                RecommendationPreloadSlot(2, RecommendationPreloadImageRole.Background),
                RecommendationPreloadSlot(3, RecommendationPreloadImageRole.Background),
                RecommendationPreloadSlot(2, RecommendationPreloadImageRole.Logo),
                RecommendationPreloadSlot(3, RecommendationPreloadImageRole.Logo),
            ),
            queue,
        )
    }

    @Test
    fun preloadQueueRotatesOrderToStartFromCurrentIndex() {
        val queue = recommendationPreloadQueue(itemCount = 4, currentIndex = 2)
        // 顺序从当前页起环绕：2,3,0,1。近端两页 bg+logo 交替，远端先全 bg 后全 logo。
        assertEquals(
            listOf(
                RecommendationPreloadSlot(2, RecommendationPreloadImageRole.Background),
                RecommendationPreloadSlot(2, RecommendationPreloadImageRole.Logo),
                RecommendationPreloadSlot(3, RecommendationPreloadImageRole.Background),
                RecommendationPreloadSlot(3, RecommendationPreloadImageRole.Logo),
                RecommendationPreloadSlot(0, RecommendationPreloadImageRole.Background),
                RecommendationPreloadSlot(1, RecommendationPreloadImageRole.Background),
                RecommendationPreloadSlot(0, RecommendationPreloadImageRole.Logo),
                RecommendationPreloadSlot(1, RecommendationPreloadImageRole.Logo),
            ),
            queue,
        )
    }

    @Test
    fun activeSlotsSkipRenderedPagesAndCapAtConcurrency() {
        val queue = recommendationPreloadQueue(itemCount = 4, currentIndex = 0)
        val active = recommendationPreloadActiveSlots(
            queue = queue,
            renderedIndexes = setOf(0),
            terminalSlots = emptySet(),
            concurrency = RecommendationPreloadConcurrency,
        )
        assertEquals(
            listOf(
                RecommendationPreloadSlot(1, RecommendationPreloadImageRole.Background),
                RecommendationPreloadSlot(1, RecommendationPreloadImageRole.Logo),
                RecommendationPreloadSlot(2, RecommendationPreloadImageRole.Background),
            ),
            active,
        )
    }

    @Test
    fun activeSlotsSkipTerminalSlotsAndDropRenderedIncomingPage() {
        val queue = recommendationPreloadQueue(itemCount = 4, currentIndex = 0)
        // 过渡期当前页+入场页(0,1)都在渲染 → 预热跳过；已终态槽位也跳过。
        val active = recommendationPreloadActiveSlots(
            queue = queue,
            renderedIndexes = setOf(0, 1),
            terminalSlots = setOf(RecommendationPreloadSlot(2, RecommendationPreloadImageRole.Background)),
            concurrency = 3,
        )
        assertEquals(
            listOf(
                RecommendationPreloadSlot(3, RecommendationPreloadImageRole.Background),
                RecommendationPreloadSlot(2, RecommendationPreloadImageRole.Logo),
                RecommendationPreloadSlot(3, RecommendationPreloadImageRole.Logo),
            ),
            active,
        )
    }

    @Test
    fun activeSlotsAreEmptyWhenConcurrencyIsZero() {
        val queue = recommendationPreloadQueue(itemCount = 4, currentIndex = 0)
        assertTrue(
            recommendationPreloadActiveSlots(queue, renderedIndexes = emptySet(), terminalSlots = emptySet(), concurrency = 0)
                .isEmpty(),
        )
    }

    // ── §七 可见资源就绪门控 ────────────────────────────────────────────────────

    @Test
    fun visibleRecommendationResourcesRequireBothPrimaryAndLogoTerminalStates() {
        assertFalse(recommendationVisibleResourcesReady(primaryTerminal = false, logoTerminal = false))
        assertFalse(recommendationVisibleResourcesReady(primaryTerminal = true, logoTerminal = false))
        assertFalse(recommendationVisibleResourcesReady(primaryTerminal = false, logoTerminal = true))
        assertTrue(recommendationVisibleResourcesReady(primaryTerminal = true, logoTerminal = true))
    }

    // ── §六 信息行拼接：顺序（评分·年份·类型·流派·分级）与缺失字段无多余分隔符 ─────────

    @Test
    fun metaLineOrdersFieldsAndUsesLocalizedTypeLabel() = kotlinx.coroutines.test.runTest {
        suspend fun resolveMetaLine(media: MediaItem, language: AppDisplayLanguage): String {
            applyPlatformLocale(language)
            val typeLabel = if (media.type != MediaType.Unknown) {
                getString(media.type.toMediaCardTypeLabelRes())
            } else {
                null
            }
            val sep = getString(Res.string.common_list_separator)
            return formatRecommendationMetaLine(media, typeLabel, sep)
        }

        val movie = mediaItem(
            type = MediaType.Movie,
            productionYear = 2024,
            genres = listOf("动作", "冒险"),
            contentRating = "PG-13",
            communityRating = 8.5,
        )
        assertEquals(
            "★ 8.5  ·  2024  ·  电影  ·  动作、冒险  ·  PG-13",
            resolveMetaLine(movie, AppDisplayLanguage.SimplifiedChinese),
        )

        val series = mediaItem(
            type = MediaType.Series,
            productionYear = 2008,
            genres = listOf("剧情"),
            contentRating = "TV-14",
            communityRating = 9.0,
        )
        assertEquals(
            "★ 9.0  ·  2008  ·  剧集  ·  剧情  ·  TV-14",
            resolveMetaLine(series, AppDisplayLanguage.SimplifiedChinese),
        )

        // 英文语言：多流派用逗号空格连接，字段间仍用「 · 」。
        assertEquals(
            "★ 8.5  ·  2024  ·  Movie  ·  Action, Adventure  ·  PG-13",
            resolveMetaLine(
                mediaItem(
                    type = MediaType.Movie,
                    productionYear = 2024,
                    genres = listOf("Action", "Adventure"),
                    contentRating = "PG-13",
                    communityRating = 8.5,
                ),
                AppDisplayLanguage.English,
            ),
        )
    }

    @Test
    fun metaLineOmitsMissingFieldsWithoutDoubleSeparators() {
        // 仅评分 + 年份，类型 Unknown、无类别、无分级：中间不出现空段或双分隔符；顺序仍是评分在前。
        val sparse = mediaItem(
            type = MediaType.Unknown,
            productionYear = 2024,
            communityRating = 8.5,
        )
        assertEquals("★ 8.5  ·  2024", formatRecommendationMetaLine(sparse, typeLabel = null, genreSeparator = "、"))
    }

    @Test
    fun metaLineIsEmptyWhenNoFieldsPresent() {
        val empty = mediaItem(type = MediaType.Unknown)
        assertEquals("", formatRecommendationMetaLine(empty, typeLabel = null, genreSeparator = "、"))
    }

    @Test
    fun logoBoundsFavorHeightForPortraitAndCapWidthForLandscape() {
        // 竖条靠更高 maxHeight；横条靠更紧的 maxWidth，避免宽槽 Fit 后过大。
        val bounds = recommendationLogoBounds(heroWidth = 400.dp, heroHeight = 200.dp)
        assertEquals(400.dp * RecommendationLogoMaxWidthFraction, bounds.maxWidth)
        assertEquals(200.dp * RecommendationLogoMaxHeightFraction, bounds.maxHeight)
        assertTrue(RecommendationLogoMaxHeightFraction > 0.22f, "竖条 logo 高度预算应高于旧 0.22")
        assertTrue(
            RecommendationLogoMaxWidthFraction < 0.5f,
            "横条 logo 宽度预算应明显收紧，避免铺满宽槽",
        )
    }

    @Test
    fun shortestPageDirectionPicksForwardWhenCloserOrTied() {
        assertEquals(1, recommendationShortestPageDirection(from = 0, to = 2, count = 10))
        assertEquals(1, recommendationShortestPageDirection(from = 0, to = 5, count = 10)) // 等距取前进
        assertEquals(1, recommendationShortestPageDirection(from = 8, to = 1, count = 10)) // 前向 3 步
    }

    @Test
    fun shortestPageDirectionPicksBackwardWhenCloser() {
        assertEquals(-1, recommendationShortestPageDirection(from = 0, to = 8, count = 10))
        assertEquals(-1, recommendationShortestPageDirection(from = 2, to = 0, count = 10))
    }

    private fun mediaItem(
        type: MediaType,
        productionYear: Int? = null,
        genres: List<String> = emptyList(),
        contentRating: String? = null,
        communityRating: Double? = null,
    ): MediaItem = MediaItem(
        ref = MediaRef(ServerId("server-1"), MediaId("media-${type.name}")),
        title = "Title",
        type = type,
        productionYear = productionYear,
        genres = genres,
        contentRating = contentRating,
        communityRating = communityRating,
    )
}

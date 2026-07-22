package me.paxton.yanamix.feature.library

import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 推荐区纵向视差：背景层 50% 速度；hero 滚动量派生；整页毛玻璃图源选择。
 */
class LibraryRecommendationParallaxTest {

    @Test
    fun parallaxTranslation_isHalfOfHeroScroll() {
        assertEquals(0f, recommendationBackgroundParallaxTranslationY(0f))
        assertEquals(50f, recommendationBackgroundParallaxTranslationY(100f))
        assertEquals(0f, recommendationBackgroundParallaxTranslationY(-20f), "负滚动量按 0 处理")
        assertEquals(
            40f,
            recommendationBackgroundParallaxTranslationY(100f, factor = 0.4f),
        )
        assertEquals(
            RecommendationVerticalParallaxFactor,
            0.5f,
            "产品约定背景滚动为内容层 50%",
        )
    }

    @Test
    fun heroScroll_fromVisibleRecommendationOffset() {
        val key = "library-recommendation"
        assertEquals(
            0f,
            recommendationHeroScrollPx(
                visibleItems = listOf(key to 0),
                firstVisibleItemIndex = 0,
                recommendationKey = key,
                pagerHeightPx = 800,
            ),
        )
        assertEquals(
            120f,
            recommendationHeroScrollPx(
                visibleItems = listOf(key to -120),
                firstVisibleItemIndex = 0,
                recommendationKey = key,
                pagerHeightPx = 800,
            ),
        )
        // 尚未滚出视口上方的正 offset 不计入滚动量
        assertEquals(
            0f,
            recommendationHeroScrollPx(
                visibleItems = listOf(key to 40),
                firstVisibleItemIndex = 0,
                recommendationKey = key,
                pagerHeightPx = 800,
            ),
        )
    }

    @Test
    fun heroScroll_whenRecommendationOffscreen_usesPagerHeight() {
        assertEquals(
            800f,
            recommendationHeroScrollPx(
                visibleItems = listOf("library-categories" to 0),
                firstVisibleItemIndex = 1,
                recommendationKey = "library-recommendation",
                pagerHeightPx = 800,
            ),
        )
        assertEquals(
            0f,
            recommendationHeroScrollPx(
                visibleItems = emptyList(),
                firstVisibleItemIndex = 0,
                recommendationKey = "library-recommendation",
                pagerHeightPx = 800,
            ),
        )
    }

    @Test
    fun pageBackdropUrl_prefersBackdropThenThumbnailThenPrimary() {
        assertEquals(
            "bd",
            recommendationPageBackdropUrl(
                media(
                    MediaImage(url = "pr", kind = MediaImageKind.Primary),
                    MediaImage(url = "th", kind = MediaImageKind.Thumbnail),
                    MediaImage(url = "bd", kind = MediaImageKind.Backdrop),
                ),
            ),
        )
        assertEquals(
            "th",
            recommendationPageBackdropUrl(
                media(
                    MediaImage(url = "pr", kind = MediaImageKind.Primary),
                    MediaImage(url = "th", kind = MediaImageKind.Thumbnail),
                ),
            ),
        )
        assertEquals(
            "pr",
            recommendationPageBackdropUrl(
                media(MediaImage(url = "pr", kind = MediaImageKind.Primary)),
            ),
        )
        assertNull(recommendationPageBackdropUrl(media()))
    }

    private fun media(vararg images: MediaImage): MediaItem = MediaItem(
        ref = MediaRef(ServerId("s"), MediaId("m")),
        title = "t",
        type = MediaType.Movie,
        images = images.toList(),
    )
}

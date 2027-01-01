package me.paxton.yanamix.feature.library

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType

@OptIn(ExperimentalTestApi::class)
class LibraryScrollDeferralDesktopTest {

    private val items = List(2) { index ->
        MediaItem(
            ref = MediaRef(ServerId("server-1"), MediaId("media-$index")),
            title = "Recommendation $index",
            type = MediaType.Movie,
        )
    }

    @Test
    fun recommendationPagerReadsParallaxOnlyInDrawPhaseAndDoesNotRecomposeOnScroll() = runComposeUiTest {
        var scrollPx by mutableFloatStateOf(0f)
        var inComposition = false
        var compositionReads = 0
        var drawReads = 0
        var parentCompositions = 0

        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                SideEffect { parentCompositions++ }
                inComposition = true
                RecommendationPager(
                    items = items,
                    onMediaClick = {},
                    modifier = Modifier.fillMaxWidth().height(400.dp),
                    verticalParallaxScrollPx = {
                        if (inComposition) {
                            compositionReads++
                        } else {
                            drawReads++
                        }
                        scrollPx
                    },
                    frostedPageBackgroundEnabled = false,
                )
                inComposition = false
            }
        }
        waitForIdle()

        val initialDrawReads = drawReads
        assertEquals(0, compositionReads, "RecommendationPager must not read verticalParallaxScrollPx during composition")
        assertTrue(initialDrawReads > 0, "RecommendationPager must read verticalParallaxScrollPx during draw phase")
        assertEquals(1, parentCompositions)

        for (nextScroll in listOf(15f, 45f, 95f, 160f)) {
            scrollPx = nextScroll
            waitForIdle()
        }

        assertEquals(0, compositionReads, "Scrolling must not trigger composition-phase reads in RecommendationPager")
        assertEquals(1, parentCompositions, "Parent scope must not recompose when parallax scroll changes")
        assertTrue(drawReads > initialDrawReads, "Draw phase must re-read verticalParallaxScrollPx as scroll changes")
    }

    @Test
    fun recommendationEmptyPlaceholderReadsParallaxOnlyInDrawPhaseAndDoesNotRecomposeOnScroll() = runComposeUiTest {
        var scrollPx by mutableFloatStateOf(0f)
        var inComposition = false
        var compositionReads = 0
        var drawReads = 0
        var parentCompositions = 0

        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                SideEffect { parentCompositions++ }
                inComposition = true
                RecommendationEmptyPlaceholder(
                    modifier = Modifier.fillMaxWidth().height(400.dp),
                    verticalParallaxScrollPx = {
                        if (inComposition) {
                            compositionReads++
                        } else {
                            drawReads++
                        }
                        scrollPx
                    },
                    frostedPageBackgroundEnabled = false,
                )
                inComposition = false
            }
        }
        waitForIdle()

        val initialDrawReads = drawReads
        assertEquals(
            0,
            compositionReads,
            "RecommendationEmptyPlaceholder must not read verticalParallaxScrollPx during composition",
        )
        assertTrue(
            initialDrawReads > 0,
            "RecommendationEmptyPlaceholder must read verticalParallaxScrollPx during draw phase",
        )
        assertEquals(1, parentCompositions)

        for (nextScroll in listOf(15f, 45f, 95f, 160f)) {
            scrollPx = nextScroll
            waitForIdle()
        }

        assertEquals(
            0,
            compositionReads,
            "Scrolling must not trigger composition-phase reads in RecommendationEmptyPlaceholder",
        )
        assertEquals(1, parentCompositions, "Parent scope must not recompose when parallax scroll changes")
        assertTrue(drawReads > initialDrawReads, "Draw phase must re-read verticalParallaxScrollPx as scroll changes")
    }
}

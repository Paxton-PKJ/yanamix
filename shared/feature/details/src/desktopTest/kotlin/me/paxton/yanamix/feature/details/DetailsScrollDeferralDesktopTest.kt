package me.paxton.yanamix.feature.details

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary

@OptIn(ExperimentalTestApi::class)
class DetailsScrollDeferralDesktopTest {

    private val serverId = ServerId("server-1")

    private val detail = MediaDetail(
        ref = MediaRef(serverId, MediaId("series-1")),
        title = "Scroll Deferral Series",
        type = MediaType.Series,
        overview = List(20) { "Detailed overview paragraph $it for vertical scroll testing." }.joinToString("\n"),
        seasons = List(4) { index ->
            SeasonSummary(
                id = MediaId("season-$index"),
                title = "Season ${index + 1}",
                seasonNumber = index + 1,
            )
        },
        episodes = List(6) { index ->
            EpisodeSummary(
                id = MediaId("episode-$index"),
                title = "Episode ${index + 1}",
                seasonNumber = 1,
                episodeNumber = index + 1,
            )
        },
    )

    @Test
    fun detailsHeroBackdropReadsParallaxOnlyInDrawPhaseAndDoesNotRecomposeOnScroll() = runComposeUiTest {
        var scrollPx by mutableFloatStateOf(0f)
        var inComposition = false
        var compositionReads = 0
        var drawReads = 0
        var logoActionsCompositions = 0

        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                inComposition = true
                DetailsHeroBackdrop(
                    detail = detail,
                    heroHeight = 400.dp,
                    verticalParallaxScrollPx = {
                        if (inComposition) {
                            compositionReads++
                        } else {
                            drawReads++
                        }
                        scrollPx
                    },
                    frostedPageBackgroundEnabled = false,
                    onGenreClick = { _, _ -> },
                    modifier = Modifier.fillMaxWidth().height(400.dp),
                    logoActions = {
                        SideEffect { logoActionsCompositions++ }
                    },
                )
                inComposition = false
            }
        }
        waitForIdle()

        val initialDrawReads = drawReads
        assertEquals(0, compositionReads, "DetailsHeroBackdrop must not read verticalParallaxScrollPx during composition")
        assertTrue(initialDrawReads > 0, "DetailsHeroBackdrop must read verticalParallaxScrollPx during draw phase")
        assertEquals(1, logoActionsCompositions, "Initial composition should occur once")

        for (nextScroll in listOf(20f, 55f, 110f, 175f)) {
            scrollPx = nextScroll
            waitForIdle()
        }

        assertEquals(0, compositionReads, "Scrolling must not trigger composition-phase reads of verticalParallaxScrollPx")
        assertEquals(1, logoActionsCompositions, "DetailsHeroBackdrop must not recompose when parallax scroll changes")
        assertTrue(drawReads > initialDrawReads, "Draw phase must re-read verticalParallaxScrollPx as scroll changes")
    }

    @Test
    fun detailsScreenTopButtonThemeFiresOnlyOnHeroThresholdCrossing() = runComposeUiTest {
        val emissions = mutableListOf<Boolean?>()

        setContent {
            Box(Modifier.size(800.dp, 480.dp)) {
                MaterialTheme(colorScheme = lightColorScheme()) {
                    DetailsScreen(
                        state = DetailsUiState.Content(
                            detail = detail,
                            selectedSeasonNumber = 1,
                            seasonEpisodes = detail.episodes,
                        ),
                        onRetry = {},
                        onRefresh = {},
                        onPlay = { _, _, _ -> },
                        onPersonClick = {},
                        onSelectSeason = {},
                        onSelectEpisode = {},
                        onSelectAudioTrack = {},
                        onSelectSubtitleTrack = {},
                        onSelectSource = {},
                        onToggleFavorite = {},
                        onClearFavoriteError = {},
                        onToggleWatched = {},
                        onClearWatchedError = {},
                        onBack = {},
                        frostedPageBackgroundEnabled = false,
                        onTopButtonThemeChange = { emissions += it },
                    )
                }
            }
        }

        mainClock.advanceTimeBy(250)
        waitForIdle()
        assertEquals(listOf<Boolean?>(null), emissions, "Initial emission over hero without luminance should be null")

        val scrollable = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        // Three small zero-fling drags that stay well within the hero height threshold (480*0.55 - 56 = 208dp).
        var lastScrollOffset = 0f
        repeat(3) {
            scrollable.performTouchInput {
                down(Offset(centerX, centerY))
                moveBy(Offset(0f, -40f), delayMillis = 100)
                advanceEventTime(300)
                up()
            }
            mainClock.advanceTimeBy(250)
            waitForIdle()
            val currentOffset = scrollable.fetchSemanticsNode()
                .config[SemanticsProperties.VerticalScrollAxisRange]
                .value()
            assertTrue(
                currentOffset > lastScrollOffset,
                "Expected vertical scroll offset to advance (was $lastScrollOffset, now $currentOffset)",
            )
            lastScrollOffset = currentOffset
        }

        assertEquals(
            listOf<Boolean?>(null),
            emissions,
            "Scrolling within the hero boundary must not restart debounce or re-emit onTopButtonThemeChange",
        )

        // Scroll past the hero boundary (heroHeightPx - buttonAreaHeightPx).
        repeat(3) {
            scrollable.performTouchInput {
                swipe(
                    start = Offset(centerX, bottom * 0.9f),
                    end = Offset(centerX, top + 20f),
                    durationMillis = 50,
                )
            }
        }
        mainClock.advanceTimeBy(250)
        waitForIdle()

        assertEquals(
            listOf<Boolean?>(null, false),
            emissions,
            "Crossing the hero boundary in light theme should emit useLightButtons = false after 200ms debounce",
        )

        // Additional small drag while already past the hero boundary must not re-emit.
        scrollable.performTouchInput {
            down(Offset(centerX, centerY))
            moveBy(Offset(0f, -40f), delayMillis = 100)
            advanceEventTime(300)
            up()
        }
        mainClock.advanceTimeBy(250)
        waitForIdle()

        assertEquals(
            listOf<Boolean?>(null, false),
            emissions,
            "Further scrolling past the hero boundary must not re-emit onTopButtonThemeChange",
        )
    }
}

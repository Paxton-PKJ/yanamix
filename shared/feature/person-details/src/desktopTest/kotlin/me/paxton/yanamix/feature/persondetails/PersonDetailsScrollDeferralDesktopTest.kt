package me.paxton.yanamix.feature.persondetails

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail

@OptIn(ExperimentalTestApi::class)
class PersonDetailsScrollDeferralDesktopTest {

    private val serverId = ServerId("server-1")

    private val personDetail = PersonDetail(
        ref = PersonRef(serverId, PersonId("person-1"), "Scroll Test Person"),
        name = "Scroll Test Person",
        overview = List(35) { "Biography line $it to ensure enough scrollable height past the hero." }
            .joinToString("\n"),
        movies = List(6) { index ->
            MediaItem(
                ref = MediaRef(serverId, MediaId("movie-$index")),
                title = "Movie $index",
                type = MediaType.Movie,
            )
        },
        series = List(6) { index ->
            MediaItem(
                ref = MediaRef(serverId, MediaId("series-$index")),
                title = "Series $index",
                type = MediaType.Series,
            )
        },
    )

    @Test
    fun personDetailsTopButtonThemeFiresOnlyOnHeroThresholdCrossing() = runComposeUiTest {
        val emissions = mutableListOf<Boolean?>()

        setContent {
            Box(Modifier.fillMaxSize()) {
                MaterialTheme(colorScheme = lightColorScheme()) {
                    PersonDetailsScreen(
                        state = PersonDetailsUiState.Content(detail = personDetail),
                        onRetry = {},
                        onRefresh = {},
                        onMediaClick = {},
                        onBack = {},
                        onTopButtonThemeChange = { emissions += it },
                    )
                }
            }
        }

        mainClock.advanceTimeBy(250)
        waitForIdle()
        assertEquals(listOf<Boolean?>(null), emissions, "Initial emission over hero without luminance should be null")

        val scrollable = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        // Three small zero-fling drags that stay well within the hero boundary.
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
            kotlin.test.assertTrue(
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

        // Further scrolling past the hero boundary must not re-emit.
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

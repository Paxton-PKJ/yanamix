package me.paxton.yanamix.feature.search

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import org.junit.Rule
import org.junit.Test

class SearchLiveRegionDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun hasLiveRegion(mode: LiveRegionMode): SemanticsMatcher =
        SemanticsMatcher("liveRegion == $mode") { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) == mode
        }

    private fun mediaResult(index: Int): SearchResult.Media = SearchResult.Media(
        MediaItem(
            ref = MediaRef(ServerId("srv-1"), MediaId("m-$index")),
            title = "Movie $index",
            type = MediaType.Movie,
        ),
    )

    @Test
    fun searchResultCountAnnouncesAfter500msSettleWindow() {
        composeRule.mainClock.autoAdvance = false
        val strings = resolveSearchStrings(AppDisplayLanguage.English)
        var results by mutableStateOf(listOf(mediaResult(1), mediaResult(2), mediaResult(3)))

        composeRule.setContent {
            CompositionLocalProvider(LocalAppDisplayLanguage provides AppDisplayLanguage.English) {
                MaterialTheme {
                    SearchScreen(
                        state = SearchUiState.Content(
                            query = "mov",
                            options = SearchOptions(),
                            rawResults = results,
                        ),
                        onQueryChange = {},
                        onSearch = {},
                        onOptionChange = { _, _ -> },
                        onSuggestionClick = {},
                        onFilterChange = {},
                        onSortChange = { _, _ -> },
                        onDisplayStyleChange = {},
                        onResetResultPreferences = {},
                        onRetry = {},
                        onMediaClick = {},
                        onPersonClick = {},
                    )
                }
            }
        }

        // Before 500 ms settle window, rapid updates do not announce intermediate counts.
        composeRule.onNodeWithTag(SearchResultCountLiveRegionTag)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assert(hasContentDescription(""))

        composeRule.mainClock.advanceTimeBy(300L)
        results = listOf(mediaResult(1))
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.onNodeWithTag(SearchResultCountLiveRegionTag)
            .assert(hasContentDescription(""))

        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag(SearchResultCountLiveRegionTag)
            .assert(hasContentDescription(strings.resultCount(1)))
    }
}

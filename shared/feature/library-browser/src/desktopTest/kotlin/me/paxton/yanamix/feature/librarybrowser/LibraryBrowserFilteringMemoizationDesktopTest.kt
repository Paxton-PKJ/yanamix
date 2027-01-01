package me.paxton.yanamix.feature.librarybrowser

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import me.paxton.yanamix.ui.strings.AppPlurals
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppPluralString
import me.paxton.yanamix.ui.strings.resolveAppString
import org.junit.Rule
import org.junit.Test

/**
 * Recomposition regression tests for [LibraryBrowserScreen] and [MediaListScreen].
 *
 * Uses a [CountingList] over 5,000 items to verify:
 * - Default [MediaItemFilterState] triggers 0 list iterations (fast path).
 * - Active filters iterate each source list only once on initial composition (reused for toolbar + body).
 * - Toggling [MediaCardDisplayStyle], opening/closing sheets, or recomposing with unchanged inputs
 *   triggers 0 additional filter scans or filter-option scans.
 * - Changing `allItems`, `favorites`, `selectedTab`, or `filter` updates toolbar count and items immediately.
 */
class LibraryBrowserFilteringMemoizationDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val language = AppLanguageSettings.lockedDisplayLanguage
    private val filterDescription = resolveAppString(language, AppStrings.common_filter)
    private val displayDescription = resolveAppString(language, AppStrings.common_display)
    private val styleListLabel = resolveAppString(language, AppStrings.browse_style_list)

    private fun resultCountText(count: Int): String = resolveAppPluralString(
        language,
        AppPlurals.library_browser_result_count,
        count,
        LocaleFormatters.formatInteger(count, language),
    )

    @Test
    fun libraryBrowserMemoizesFilteringAndOptionsAcrossStyleAndSheetToggles() {
        val allItems = CountingList(generateMediaItems(prefix = "all", count = 5_000))
        val favoriteItems = CountingList(generateMediaItems(prefix = "fav", count = 500))
        val sciFiFilter = MediaItemFilterState(selectedGenres = setOf("Sci-Fi"))

        var contentState by mutableStateOf(
            LibraryBrowserContent(
                libraryName = "Movies",
                selectedTab = LibraryBrowserTab.All,
                allItems = allItems,
                favorites = favoriteItems,
                displayStyle = MediaCardDisplayStyle.PosterGrid,
                filter = MediaItemFilterState(),
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 720.dp, height = 640.dp)) {
                    LibraryBrowserScreen(
                        state = LibraryBrowserUiState.Content(contentState),
                        onTabSelected = { contentState = contentState.copy(selectedTab = it) },
                        onRetry = {},
                        onRefresh = {},
                        onMediaClick = {},
                        onWatchHistoryClick = { _, _ -> },
                        onGenreClick = {},
                        onTagClick = {},
                        onFolderClick = { _, _ -> },
                        onDisplayStyleChange = { contentState = contentState.copy(displayStyle = it) },
                        onFilterChange = { contentState = contentState.copy(filter = it) },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Default filter hits the fast path: 0 full-list iterations.
        assertEquals(0, allItems.iteratorCalls)
        assertEquals(0, favoriteItems.iteratorCalls)
        composeRule.onNodeWithText(resultCountText(5_000)).assertExists()

        // Activate a filter: each list is filtered exactly once (shared by toolbar count and tab body).
        contentState = contentState.copy(filter = sciFiFilter)
        composeRule.waitForIdle()

        assertEquals(1, allItems.iteratorCalls)
        assertEquals(1, favoriteItems.iteratorCalls)
        composeRule.onNodeWithText(resultCountText(2_500)).assertExists()

        // Toggling display styles must not re-filter either list.
        contentState = contentState.copy(displayStyle = MediaCardDisplayStyle.List)
        composeRule.waitForIdle()
        contentState = contentState.copy(displayStyle = MediaCardDisplayStyle.BackdropCards)
        composeRule.waitForIdle()

        assertEquals(1, allItems.iteratorCalls)
        assertEquals(1, favoriteItems.iteratorCalls)

        // Opening the display sheet and selecting a style must not re-filter or compute filter options.
        composeRule.onNodeWithContentDescription(displayDescription).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(styleListLabel).performClick()
        composeRule.waitForIdle()
        assertEquals(1, allItems.iteratorCalls)
        assertEquals(1, favoriteItems.iteratorCalls)

        // Switching to Favorites tab uses the already-memoized filteredFavorites (0 new filter scans)
        // and updates the toolbar count immediately.
        contentState = contentState.copy(selectedTab = LibraryBrowserTab.Favorites)
        composeRule.waitForIdle()

        assertEquals(1, allItems.iteratorCalls)
        assertEquals(1, favoriteItems.iteratorCalls)
        composeRule.onNodeWithText(resultCountText(250)).assertExists()

        // Switch back to All tab and open the filter sheet: toMediaItemFilterOptions runs once (4 passes).
        contentState = contentState.copy(selectedTab = LibraryBrowserTab.All)
        composeRule.waitForIdle()

        val scansBeforeFilterSheet = allItems.iteratorCalls
        composeRule.onNodeWithContentDescription(filterDescription).performClick()
        composeRule.waitForIdle()

        val scansAfterOpeningFilterSheet = allItems.iteratorCalls
        assertEquals(scansBeforeFilterSheet + 4, scansAfterOpeningFilterSheet)

        // Recomposing while the filter sheet is open (e.g., changing displayStyle) must NOT recompute options.
        contentState = contentState.copy(displayStyle = MediaCardDisplayStyle.BannerCards)
        composeRule.waitForIdle()
        assertEquals(scansAfterOpeningFilterSheet, allItems.iteratorCalls)
    }

    @Test
    fun mediaListContentMemoizesFilteringAcrossDisplayStyleChanges() {
        val items = CountingList(generateMediaItems(prefix = "list", count = 5_000))
        val dramaFilter = MediaItemFilterState(selectedGenres = setOf("Drama"))

        var state by mutableStateOf(
            MediaListUiState.Content(
                title = "Genre",
                items = items,
                displayStyle = MediaCardDisplayStyle.PosterGrid,
                filter = dramaFilter,
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 720.dp, height = 640.dp)) {
                    MediaListScreen(
                        state = state,
                        onRetry = {},
                        onRefresh = {},
                        onMediaClick = {},
                        onDisplayStyleChange = { state = state.copy(displayStyle = it) },
                        onFilterChange = { state = state.copy(filter = it) },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, items.iteratorCalls)
        composeRule.onNodeWithText(resultCountText(2_500)).assertExists()

        // Toggling display style must not re-filter the 5,000-item list.
        state = state.copy(displayStyle = MediaCardDisplayStyle.List)
        composeRule.waitForIdle()
        state = state.copy(displayStyle = MediaCardDisplayStyle.BackdropCards)
        composeRule.waitForIdle()

        assertEquals(1, items.iteratorCalls)

        // Updating filter immediately recomputes and updates result count.
        state = state.copy(filter = MediaItemFilterState())
        composeRule.waitForIdle()

        assertEquals(1, items.iteratorCalls)
        composeRule.onNodeWithText(resultCountText(5_000)).assertExists()
    }

    private class CountingList<T>(private val delegate: List<T>) : AbstractList<T>() {
        var iteratorCalls: Int = 0
            private set

        override val size: Int
            get() = delegate.size

        override fun get(index: Int): T = delegate[index]

        override fun iterator(): Iterator<T> {
            iteratorCalls += 1
            return delegate.iterator()
        }
    }

    private companion object {
        val serverId = ServerId("srv-browser-memo")

        fun generateMediaItems(prefix: String, count: Int): List<MediaItem> = List(count) { index ->
            MediaItem(
                ref = MediaRef(serverId, MediaId("$prefix-$index")),
                title = "$prefix Item $index",
                type = MediaType.Movie,
                productionYear = 2000 + (index % 25),
                genres = listOf(if (index % 2 == 0) "Sci-Fi" else "Drama"),
                tags = listOf("Tag-${index % 5}"),
                contentRating = if (index % 2 == 0) "PG-13" else "TV-MA",
            )
        }
    }
}

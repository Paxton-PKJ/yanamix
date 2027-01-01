package me.paxton.yanamix.feature.favorites

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import org.junit.Rule
import org.junit.Test

/**
 * Recomposition regression test for [FavoritesRoute] (`FavoritesContent`).
 *
 * Uses a [CountingList] over 5,000 items to verify that:
 * - Default [MediaItemFilterState] triggers 0 filter scans (fast path).
 * - Active filters scan `rawResults` once on composition and 0 additional times when toggling
 *   [MediaCardDisplayStyle] or opening filter/display sheets.
 * - Updating the filter immediately recomputes and updates the toolbar count.
 */
class FavoritesFilteringMemoizationDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val language = AppLanguageSettings.lockedDisplayLanguage
    private val strings = resolveFavoritesStrings(language)
    private val filterDescription = strings.filter
    private val displayDescription = strings.display
    private val confirmLabel = resolveAppString(language, AppStrings.common_confirm)

    @Test
    fun favoritesContentMemoizesFilteringAcrossDisplayStyleAndSheetToggles() {
        val rawResults = CountingList(generateResults(count = 5_000))
        val mediaRepo = CountingFavoritesMediaRepository(rawResults)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val holder = FavoritesStateHolder(
                mediaRepo = mediaRepo,
                serverId = serverId,
                scope = scope,
                dataChangeBus = NoopBus(),
                categoryPreferenceRepo = PassthroughCategoryRepo(),
            )

            // Reset after state holder's one-time availableFilters() precomputation.
            rawResults.resetCount()

            composeRule.setContent {
                MaterialTheme {
                    Surface(modifier = Modifier.size(width = 720.dp, height = 640.dp)) {
                        FavoritesRoute(
                            holder = holder,
                            onMediaClick = {},
                            onPersonClick = {},
                            onEpisodeClick = { _, _ -> },
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // Default filter hits the fast path: 0 iterations.
            assertEquals(0, rawResults.iteratorCalls)
            composeRule.onNodeWithText(strings.resultCount(5_000)).assertExists()

            // Activate a filter: scans rawResults exactly once.
            holder.updateFilter(MediaItemFilterState(selectedGenres = setOf("Sci-Fi")))
            composeRule.waitForIdle()

            assertEquals(1, rawResults.iteratorCalls)
            composeRule.onNodeWithText(strings.resultCount(2_500)).assertExists()

            // Toggling display styles must not re-filter rawResults.
            holder.updateDisplayStyle(MediaCardDisplayStyle.List)
            composeRule.waitForIdle()
            holder.updateDisplayStyle(MediaCardDisplayStyle.BackdropCards)
            composeRule.waitForIdle()

            assertEquals(1, rawResults.iteratorCalls)

            // Opening and closing the filter sheet must not re-filter rawResults.
            composeRule.onNodeWithContentDescription(filterDescription).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(confirmLabel).performClick()
            composeRule.waitForIdle()

            assertEquals(1, rawResults.iteratorCalls)

            // Changing filter immediately recomputes and updates the toolbar count.
            holder.updateFilter(MediaItemFilterState(selectedGenres = setOf("Drama")))
            composeRule.waitForIdle()

            assertEquals(2, rawResults.iteratorCalls)
            composeRule.onNodeWithText(strings.resultCount(2_500)).assertExists()

            // Opening the display sheet must not re-filter rawResults.
            composeRule.onNodeWithContentDescription(displayDescription).performClick()
            composeRule.waitForIdle()

            assertEquals(2, rawResults.iteratorCalls)
        } finally {
            scope.cancel()
        }
    }

    private class CountingList<T>(private val delegate: List<T>) : AbstractList<T>() {
        var iteratorCalls: Int = 0
            private set

        fun resetCount() {
            iteratorCalls = 0
        }

        override val size: Int
            get() = delegate.size

        override fun get(index: Int): T = delegate[index]

        override fun iterator(): Iterator<T> {
            iteratorCalls += 1
            return delegate.iterator()
        }
    }

    private class CountingFavoritesMediaRepository(
        items: List<SearchResult>,
    ) : MediaRepository {
        private val flow = MutableStateFlow(
            Resource(
                value = items,
                origin = Resource.Origin.Cache,
                lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )

        override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> = flow

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(emptyList())

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = unsupported()

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = unsupported()

        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = unsupported()

        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = unsupported()

        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = unsupported()

        private fun <T> unsupported(): DomainResult<T> =
            DomainResult.Failure(DomainError.Unsupported("not used"))
    }

    private class NoopBus : DataChangeBus {
        override val events: SharedFlow<DataChangeEvent> = MutableSharedFlow()
        override fun emit(event: DataChangeEvent) = Unit
    }

    private class PassthroughCategoryRepo : LibraryCategoryPreferenceRepository {
        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(LibraryCategoryPreference.Empty)

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> = DomainResult.Success(Unit)
    }

    private companion object {
        val serverId = ServerId("srv-fav-memo")

        fun generateResults(count: Int): List<SearchResult> = List(count) { index ->
            SearchResult.Media(
                MediaItem(
                    ref = MediaRef(serverId, MediaId("fav-$index")),
                    title = "Favorite Movie $index",
                    type = MediaType.Movie,
                    productionYear = 2000 + (index % 25),
                    genres = listOf(if (index % 2 == 0) "Sci-Fi" else "Drama"),
                    tags = listOf("Tag-${index % 5}"),
                    contentRating = if (index % 2 == 0) "PG-13" else "TV-MA",
                ),
            )
        }
    }
}

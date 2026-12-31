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
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import org.junit.Rule
import org.junit.Test

/**
 * Business-level acceptance tests for [resolveFavoritesStrings] 0/1/2 counts and [FavoritesRoute]'s
 * filter picker list separator (including labels containing `%`).
 */
class FavoritesFormattingAcceptanceDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun favoritesStringsCountsCoverZeroOneTwo() {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)
        val strings = resolveFavoritesStrings(AppLanguageSettings.lockedDisplayLanguage)

        assertEquals("0 项", strings.resultCount(0))
        assertEquals("1 项", strings.resultCount(1))
        assertEquals("2 项", strings.resultCount(2))

        assertEquals("0 集", strings.episodeCount(0))
        assertEquals("1 集", strings.episodeCount(1))
        assertEquals("2 集", strings.episodeCount(2))
    }

    @Test
    fun filterPickerRowJoinsSelectedLabelsWithListSeparatorAndPreservesPercent() {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)

        val genreA = "100% 精选"
        val genreB = "动作 %s %1\$s"
        val serverId = ServerId("srv-fav-1")
        val mediaRepo = StaticFavoritesMediaRepository(
            items = listOf(
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("m1")),
                        title = "Movie 1",
                        type = MediaType.Movie,
                        genres = listOf(genreA, genreB),
                    ),
                ),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val holder = FavoritesStateHolder(
                mediaRepo = mediaRepo,
                serverId = serverId,
                scope = scope,
                dataChangeBus = NoopDataChangeBus(),
                categoryPreferenceRepo = PassthroughCategoryPreferenceRepo(),
            )
            holder.updateFilter(MediaItemFilterState(selectedGenres = setOf(genreA, genreB)))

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

            // Open the filter sheet via the toolbar Filter button.
            composeRule.onNodeWithContentDescription("筛选").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithText("$genreA、$genreB").assertExists()
        } finally {
            scope.cancel()
        }
    }

    private class StaticFavoritesMediaRepository(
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

    private class NoopDataChangeBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 16)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }

    private class PassthroughCategoryPreferenceRepo : LibraryCategoryPreferenceRepository {
        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(LibraryCategoryPreference.Empty)
        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> = DomainResult.Success(Unit)
    }
}

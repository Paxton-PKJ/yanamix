package me.paxton.yanamix.feature.favorites

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.PersonSearchItem
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository

class FavoritesStateTest {
    private val serverId = ServerId("server-1")

    @Test
    fun availableFiltersDeriveFromCurrentResults() {
        val filters = sampleMediaResults().availableFilters()

        assertEquals(listOf("Crime", "Drama", "Sci-Fi"), filters.genres)
        assertEquals(listOf("Crime", "Drama", "Sci-Fi"), filters.tags)
        assertEquals(listOf(2024, 2008), filters.years)
        assertEquals(listOf(2020, 2000), filters.yearDecades)
        assertEquals(listOf("PG-13", "TV-MA"), filters.ratings)
    }

    @Test
    fun filtersByGenreTagYearRatingAndPlayback() {
        val filtered = applyFavoritesResultView(
            results = sampleMediaResults(),
            filter = FavoritesFilterState(
                selectedGenres = setOf("Crime"),
                selectedTags = setOf("Crime"),
                selectedYears = setOf(2008),
                selectedRatings = setOf("TV-MA"),
                playback = FavoritesPlaybackFilter.InProgress,
            ),
        )

        assertEquals(listOf("Breaking Bad"), filtered.mapTitle())
    }

    @Test
    fun yearDecadeFilterMatchesByDecade() {
        val filtered = applyFavoritesResultView(
            results = sampleMediaResults(),
            filter = FavoritesFilterState(selectedYearDecades = setOf(2000)),
        )

        assertEquals(listOf("Breaking Bad"), filtered.mapTitle())
    }

    @Test
    fun displayStyleStorageRoundTrips() {
        FavoritesDisplayStyle.entries.forEach { style ->
            assertEquals(style, FavoritesDisplayStyle.fromStorageValue(style.storageValue))
        }
        assertNull(FavoritesDisplayStyle.fromStorageValue("unknown"))
    }

    @Test
    fun episodesTabHasNoDisplayStyleToggle() {
        assertTrue(FavoritesTab.Movies.supportsDisplayStyle)
        assertTrue(FavoritesTab.Series.supportsDisplayStyle)
        assertTrue(FavoritesTab.Actors.supportsDisplayStyle)
        assertTrue(FavoritesTab.Seasons.supportsDisplayStyle)
        assertTrue(!FavoritesTab.Episodes.supportsDisplayStyle)
    }

    @Test
    fun holderLoadsSelectedTabOnInit() {
        val holder = FavoritesStateHolder(
            mediaRepo = RecordingFavoritesRepository(sampleMediaResults()),
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dataChangeBus = TestDataChangeBus(),
        )

        val state = holder.state.value
        assertEquals(FavoritesTab.Movies, state.selectedTab)
        val content = assertIs<FavoritesTabState.Content>(state.currentTabState)
        assertEquals(2, content.rawResults.size)
    }

    @Test
    fun holderLoadsEachTabOnFirstSelectionAndCachesWithinVisit() {
        val repository = RecordingFavoritesRepository(sampleMediaResults())
        val holder = FavoritesStateHolder(
            mediaRepo = repository,
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dataChangeBus = TestDataChangeBus(),
        )

        // 初始化加载电影标签一次。
        assertEquals(1, repository.favoriteQueries.size)
        assertEquals(setOf(MediaType.Movie), repository.favoriteQueries.last().mediaTypes)

        // 首次切到演员标签触发 favoritePeople 查询。
        holder.selectTab(FavoritesTab.Actors)
        assertEquals(2, repository.favoriteQueries.size)
        assertTrue(repository.favoriteQueries.last().favoritePeople)

        // 切回电影再切回演员：本次访问内已缓存，不再重复请求。
        holder.selectTab(FavoritesTab.Movies)
        holder.selectTab(FavoritesTab.Actors)
        assertEquals(2, repository.favoriteQueries.size)
    }

    @Test
    fun holderExposesFailureFromRepository() {
        val holder = FavoritesStateHolder(
            mediaRepo = FailingFavoritesRepository(),
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dataChangeBus = TestDataChangeBus(),
        )

        val error = assertIs<FavoritesTabState.Error>(holder.state.value.currentTabState)
        assertEquals("boom", error.message)
    }

    private fun sampleMediaResults(): List<SearchResult> = listOf(
        SearchResult.Media(
            MediaItem(
                ref = MediaRef(serverId, MediaId("movie-z")),
                title = "Movie Z",
                type = MediaType.Movie,
                productionYear = 2024,
                watchedState = watched("movie-z", WatchStatus.Unwatched),
                contentRating = "PG-13",
                genres = listOf("Sci-Fi", "Drama"),
                tags = listOf("Sci-Fi", "Drama"),
                isFavorite = true,
            ),
        ),
        SearchResult.Media(
            MediaItem(
                ref = MediaRef(serverId, MediaId("series-a")),
                title = "Breaking Bad",
                type = MediaType.Series,
                productionYear = 2008,
                watchedState = watched("series-a", WatchStatus.InProgress),
                contentRating = "TV-MA",
                genres = listOf("Crime", "Drama"),
                tags = listOf("Crime", "Drama"),
                isFavorite = true,
            ),
        ),
    )

    private fun watched(mediaId: String, status: WatchStatus): WatchedState = WatchedState(
        serverId = serverId,
        userId = UserId("user-1"),
        mediaId = MediaId(mediaId),
        status = status,
        position = if (status == WatchStatus.InProgress) PlaybackPosition(10.minutes, 50.minutes) else null,
    )

    private fun List<SearchResult>.mapTitle(): List<String> = map {
        when (it) {
            is SearchResult.Media -> it.item.title
            is SearchResult.Person -> it.person.name
        }
    }

    private open class StubMediaRepository : MediaRepository {
        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(emptyList())

        override suspend fun latest(query: MediaQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
            DomainResult.Success(emptyList())

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
            DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))

        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> =
            DomainResult.Success(PersonDetail(ref = ref, name = ref.name))

        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
            DomainResult.Success(Unit)
    }

    private class RecordingFavoritesRepository(
        private val mediaResults: List<SearchResult>,
    ) : StubMediaRepository() {
        val favoriteQueries = mutableListOf<MediaQuery>()

        override suspend fun favorites(query: MediaQuery): DomainResult<List<SearchResult>> {
            favoriteQueries.add(query)
            val results = if (query.favoritePeople) {
                listOf(
                    SearchResult.Person(
                        PersonSearchItem(
                            ref = PersonRef(query.serverId, PersonId("person-1"), "Bryan Cranston"),
                            name = "Bryan Cranston",
                        ),
                    ),
                )
            } else {
                mediaResults
            }
            return DomainResult.Success(results)
        }
    }

    private class FailingFavoritesRepository : StubMediaRepository() {
        override suspend fun favorites(query: MediaQuery): DomainResult<List<SearchResult>> =
            DomainResult.Failure(DomainError.ExternalFailure("boom"))
    }

    private class TestDataChangeBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>()
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}

package me.paxton.yanamix.feature.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonSearchItem
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

@OptIn(ExperimentalCoroutinesApi::class)
class SearchStateTest {
    private val serverId = ServerId("server-1")

    @Test
    fun searchOptionsKeepAtLeastOneScopeEnabled() {
        val onlyMovies = SearchOptions(includeMovies = true, includeSeries = false, includeActors = false)

        assertNull(onlyMovies.withOption(SearchScopeOption.Movies, checked = false))
        assertEquals(SearchOptions(includeMovies = true, includeSeries = true, includeActors = false), onlyMovies.withOption(SearchScopeOption.Series, checked = true))
    }

    @Test
    fun availableFiltersDeriveFromCurrentResults() {
        val filters = sampleResults().availableFilters()

        assertEquals(listOf(SearchResultType.Movie, SearchResultType.Series, SearchResultType.Actor), filters.types)
        assertEquals(listOf("Crime", "Drama", "Sci-Fi"), filters.genres)
        assertEquals(listOf("Crime", "Drama", "Sci-Fi"), filters.tags)
        assertEquals(listOf(2024, 2008), filters.years)
        assertEquals(listOf("PG-13", "TV-MA"), filters.ratings)
    }

    @Test
    fun serverFilterOptionsMapToAvailableFilters() {
        val filters = SearchFilterOptions(
            mediaTypes = listOf(MediaType.Series, MediaType.Movie, MediaType.Episode),
            genres = listOf("Sci-Fi", "Drama", "Drama"),
            tags = listOf("Sci-Fi", "Drama", "Drama"),
            years = listOf(2008, 2024, 2008),
            officialRatings = listOf("TV-MA", "", "PG-13"),
        ).toAvailableSearchFilters(SearchOptions(includeActors = true))

        assertEquals(listOf(SearchResultType.Series, SearchResultType.Movie, SearchResultType.Actor), filters.types)
        assertEquals(listOf("Drama", "Sci-Fi"), filters.genres)
        assertEquals(listOf("Drama", "Sci-Fi"), filters.tags)
        assertEquals(listOf(2024, 2008), filters.years)
        assertEquals(listOf(2020, 2000), filters.yearDecades)
        assertEquals(listOf("PG-13", "TV-MA"), filters.ratings)
    }

    @Test
    fun yearDecadesDeriveFromAvailableYearsAndFilterResults() {
        val filters = SearchFilterOptions(
            mediaTypes = listOf(MediaType.Movie),
            years = listOf(1967, 1969, 2024),
        ).toAvailableSearchFilters(SearchOptions())

        assertEquals(listOf(2020, 1960), filters.yearDecades)

        val filtered = applySearchResultView(
            results = listOf(
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("movie-1967")),
                        title = "Movie 1967",
                        type = MediaType.Movie,
                        productionYear = 1967,
                    ),
                ),
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("movie-2024")),
                        title = "Movie 2024",
                        type = MediaType.Movie,
                        productionYear = 2024,
                    ),
                ),
            ),
            filter = SearchFilterState(selectedYearDecades = setOf(1960)),
            sortOption = SearchSortOption.Relevance,
            sortDirection = SearchSortDirection.Ascending,
        )

        assertEquals(listOf("Movie 1967"), filtered.mapTitle())
    }

    @Test
    fun filtersByTagRatingTypeYearFavoriteAndPlayback() {
        val filtered = applySearchResultView(
            results = sampleResults(),
            filter = SearchFilterState(
                selectedTypes = setOf(SearchResultType.Series),
                selectedGenres = setOf("Crime"),
                selectedTags = setOf("Crime"),
                selectedYears = setOf(2008),
                selectedRatings = setOf("TV-MA"),
                playback = SearchPlaybackFilter.InProgress,
                favoriteOnly = true,
            ),
            sortOption = SearchSortOption.Relevance,
            sortDirection = SearchSortDirection.Ascending,
        )

        assertEquals(listOf("Breaking Bad"), filtered.map { (it as SearchResult.Media).item.title })
    }

    @Test
    fun sortsByTitleAndPlaybackState() {
        val byTitle = applySearchResultView(
            results = sampleResults(),
            filter = SearchFilterState(),
            sortOption = SearchSortOption.Title,
            sortDirection = SearchSortDirection.Descending,
        )

        assertEquals(listOf("Movie Z", "Bryan Cranston", "Breaking Bad"), byTitle.mapTitle())

        val byPlayback = applySearchResultView(
            results = sampleResults(),
            filter = SearchFilterState(),
            sortOption = SearchSortOption.Playback,
            sortDirection = SearchSortDirection.Descending,
        )

        assertEquals(listOf("Breaking Bad", "Movie Z", "Bryan Cranston"), byPlayback.mapTitle())
    }

    @Test
    fun displayStyleStorageRoundTrips() {
        SearchDisplayStyle.values().forEach { style ->
            assertEquals(style, SearchDisplayStyle.fromStorageValue(style.storageValue))
        }
        assertNull(SearchDisplayStyle.fromStorageValue("unknown"))
    }

    @Test
    fun mediaSearchYearLabelUsesRangeAndPresentForSeries() {
        assertEquals(
            "2008-2013",
            MediaItem(
                ref = MediaRef(serverId, MediaId("series-ended")),
                title = "Ended Series",
                type = MediaType.Series,
                productionYear = 2008,
                productionEndYear = 2013,
            ).searchYearRangeLabel(AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals(
            "2008-至今",
            MediaItem(
                ref = MediaRef(serverId, MediaId("series-ongoing")),
                title = "Ongoing Series",
                type = MediaType.Series,
                productionYear = 2008,
            ).searchYearRangeLabel(AppDisplayLanguage.SimplifiedChinese),
        )
    }

    @Test
    fun holderLoadsSearchSuggestionsOnInit() {
        val holder = SearchStateHolder(
            mediaRepo = RecordingSearchRepository(suggestions = listOf("Inception", "Breaking Bad")),
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )

        val state = assertIs<SearchUiState.Idle>(holder.state.value)
        val suggestions = assertIs<SearchSuggestionUiState.Content>(state.suggestions)
        assertEquals(listOf("Inception", "Breaking Bad"), suggestions.suggestions)
    }

    @Test
    fun holderSearchesWhenSuggestionIsSelected() {
        val repository = RecordingSearchRepository(suggestions = listOf("Inception"))
        val holder = SearchStateHolder(
            mediaRepo = repository,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )

        holder.selectSuggestion("Inception")

        val state = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals("Inception", state.query)
        assertEquals("Inception", repository.lastSearchQuery?.keyword)
    }

    @Test
    fun forceRefreshShowsRefreshingWhileReloadingThenClearsOnSuccess() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableSearchRepository()
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )
        // 先经建议进入 Content 态（搜索为实时端点，Content 才走 isRefreshing 覆盖层）。
        holder.selectSuggestion("Inception")
        scope.advanceUntilIdle()
        assertIs<SearchUiState.Content>(holder.state.value)
        val callsBefore = repo.searchCount

        // 门闩挂住重读，观察刷新进行中：Content 保留、isRefreshing 置真、不闪 Loading。
        val gate = CompletableDeferred<Unit>()
        repo.gate = gate
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val mid = assertIs<SearchUiState.Content>(holder.state.value)
        assertTrue(mid.isRefreshing)
        assertEquals(callsBefore + 1, repo.searchCount)

        gate.complete(Unit)
        scope.advanceUntilIdle()

        val done = assertIs<SearchUiState.Content>(holder.state.value)
        assertFalse(done.isRefreshing)
    }

    @Test
    fun forceRefreshFailureKeepsOldContentAndClearsRefreshing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableSearchRepository()
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )
        holder.selectSuggestion("Inception")
        scope.advanceUntilIdle()
        val before = assertIs<SearchUiState.Content>(holder.state.value)

        // ADR-0041 §4.5：重读失败保留旧结果、仅清 isRefreshing，不覆盖为 Error、不伪造成功。
        repo.failNext = true
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val after = assertIs<SearchUiState.Content>(holder.state.value)
        assertFalse(after.isRefreshing)
        assertEquals(before.query, after.query)
        assertEquals(before.rawResults.mapTitle(), after.rawResults.mapTitle())
    }

    @Test
    fun forceRefreshFromNonContentStateFallsBackToRetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableSearchRepository()
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )
        scope.advanceUntilIdle()
        // 初始为 Idle（无关键词）：forceRefresh 退化为 retry，无关键词时重取建议，仍停留在 Idle。
        assertIs<SearchUiState.Idle>(holder.state.value)

        holder.forceRefresh()
        scope.advanceUntilIdle()

        val state = assertIs<SearchUiState.Idle>(holder.state.value)
        assertIs<SearchSuggestionUiState.Content>(state.suggestions)
    }

    @Test
    fun searchResultsExcludeMediaFromHiddenLibraries() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val libVisible = LibraryId("lib-visible")
        val libHidden = LibraryId("lib-hidden")
        val repo = FilteringSearchRepository(
            libraries = listOf(
                LibrarySummary(libVisible, serverId, "Visible", setOf(MediaType.Movie)),
                LibrarySummary(libHidden, serverId, "Hidden", setOf(MediaType.Movie)),
            ),
            searchResults = listOf(
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("m-visible")),
                        title = "Visible Movie",
                        type = MediaType.Movie,
                        libraryId = libVisible,
                    ),
                ),
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("m-hidden")),
                        title = "Hidden Movie",
                        type = MediaType.Movie,
                        libraryId = libHidden,
                    ),
                ),
                SearchResult.Person(
                    PersonSearchItem(
                        ref = PersonRef(serverId, PersonId("p1"), "Actor"),
                        name = "Actor",
                    ),
                ),
            ),
            suggestions = listOf(
                SearchSuggestion(text = "Visible Hint", libraryId = libVisible),
                SearchSuggestion(text = "Hidden Hint", libraryId = libHidden),
            ),
        )
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(
                LibraryCategoryPreference(
                    entries = listOf(
                        LibraryCategoryVisibility(libVisible, visible = true),
                        LibraryCategoryVisibility(libHidden, visible = false),
                    ),
                ),
            ),
            serverId = serverId,
            scope = scope,
        )
        scope.advanceUntilIdle()

        val idle = assertIs<SearchUiState.Idle>(holder.state.value)
        val suggestions = assertIs<SearchSuggestionUiState.Content>(idle.suggestions)
        assertEquals(listOf("Visible Hint"), suggestions.suggestions)

        holder.updateQuery("movie")
        holder.search()
        scope.advanceUntilIdle()

        val content = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(
            listOf("Visible Movie", "Actor"),
            content.rawResults.mapTitle(),
        )
    }

    @Test
    fun searchEmitsContentBeforeFilterOptionsCompleteAndUpdatesWhenReady() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableSearchRepository()
        val filterGate = CompletableDeferred<DomainResult<SearchFilterOptions>>()
        repo.filterOptionsProvider = { filterGate.await() }
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )

        holder.updateQuery("Inception")
        holder.search()
        scope.advanceUntilIdle()

        val initialContent = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(listOf("Inception"), initialContent.rawResults.mapTitle())
        assertEquals(SearchFilterOptionsUiState.Loading, initialContent.filterOptions)

        filterGate.complete(
            DomainResult.Success(
                SearchFilterOptions(
                    genres = listOf("Sci-Fi"),
                    tags = listOf("Dream"),
                    years = listOf(2010),
                    officialRatings = listOf("PG-13"),
                ),
            ),
        )
        scope.advanceUntilIdle()

        val updatedContent = assertIs<SearchUiState.Content>(holder.state.value)
        val filterOptions = assertIs<SearchFilterOptionsUiState.Content>(updatedContent.filterOptions)
        assertEquals(listOf("Sci-Fi"), filterOptions.options.genres)
        assertEquals(listOf("Dream"), filterOptions.options.tags)
        assertEquals(listOf(2010), filterOptions.options.years)
        assertEquals(listOf("PG-13"), filterOptions.options.ratings)
    }

    @Test
    fun newSearchCancelsAndIgnoresDelayedFilterOptionsFromEarlierSearch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableSearchRepository()
        val firstFilterGate = CompletableDeferred<DomainResult<SearchFilterOptions>>()
        val secondFilterGate = CompletableDeferred<DomainResult<SearchFilterOptions>>()
        var filterCallIndex = 0
        repo.filterOptionsProvider = {
            when (filterCallIndex++) {
                0 -> firstFilterGate.await()
                else -> secondFilterGate.await()
            }
        }
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )

        holder.updateQuery("First")
        holder.search()
        scope.advanceUntilIdle()
        assertEquals("First", assertIs<SearchUiState.Content>(holder.state.value).query)

        holder.updateQuery("Second")
        holder.search()
        scope.advanceUntilIdle()
        val secondContent = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals("Second", secondContent.query)
        assertEquals(SearchFilterOptionsUiState.Loading, secondContent.filterOptions)

        // Complete the earlier search's filter gate first; it must be cancelled/ignored.
        firstFilterGate.complete(DomainResult.Success(SearchFilterOptions(genres = listOf("StaleGenre"))))
        scope.advanceUntilIdle()
        assertEquals(SearchFilterOptionsUiState.Loading, assertIs<SearchUiState.Content>(holder.state.value).filterOptions)

        secondFilterGate.complete(DomainResult.Success(SearchFilterOptions(genres = listOf("FreshGenre"))))
        scope.advanceUntilIdle()
        val finalContent = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals("Second", finalContent.query)
        assertEquals(
            listOf("FreshGenre"),
            assertIs<SearchFilterOptionsUiState.Content>(finalContent.filterOptions).options.genres,
        )
    }

    @Test
    fun blankQueryCancelsDelayedFilterOptionsAndStaysIdle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableSearchRepository()
        val filterGate = CompletableDeferred<DomainResult<SearchFilterOptions>>()
        repo.filterOptionsProvider = { filterGate.await() }
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )

        holder.updateQuery("Inception")
        holder.search()
        scope.advanceUntilIdle()
        assertIs<SearchUiState.Content>(holder.state.value)

        holder.updateQuery("")
        scope.advanceUntilIdle()
        assertIs<SearchUiState.Idle>(holder.state.value)

        filterGate.complete(DomainResult.Success(SearchFilterOptions(genres = listOf("Sci-Fi"))))
        scope.advanceUntilIdle()
        assertIs<SearchUiState.Idle>(holder.state.value)
    }

    @Test
    fun forceRefreshClearsRefreshingWithoutBlockingOnSlowFilterOptions() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableSearchRepository()
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )
        holder.selectSuggestion("Inception")
        scope.advanceUntilIdle()
        assertIs<SearchUiState.Content>(holder.state.value)

        val slowFilterGate = CompletableDeferred<DomainResult<SearchFilterOptions>>()
        repo.filterOptionsProvider = { slowFilterGate.await() }

        holder.forceRefresh()
        scope.advanceUntilIdle()

        val refreshed = assertIs<SearchUiState.Content>(holder.state.value)
        assertFalse(refreshed.isRefreshing)
        assertEquals(SearchFilterOptionsUiState.Loading, refreshed.filterOptions)

        slowFilterGate.complete(DomainResult.Success(SearchFilterOptions(genres = listOf("Action"))))
        scope.advanceUntilIdle()
        val settled = assertIs<SearchUiState.Content>(holder.state.value)
        assertFalse(settled.isRefreshing)
        assertEquals(
            listOf("Action"),
            assertIs<SearchFilterOptionsUiState.Content>(settled.filterOptions).options.genres,
        )
    }

    @Test
    fun forceRefreshFailureWhileFilterOptionsLoadingDoesNotLeaveRestoredContentStuckInLoading() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableSearchRepository()
        val initialFilterGate = CompletableDeferred<DomainResult<SearchFilterOptions>>()
        repo.filterOptionsProvider = { initialFilterGate.await() }
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )

        holder.updateQuery("Inception")
        holder.search()
        scope.advanceUntilIdle()

        val initial = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(SearchFilterOptionsUiState.Loading, initial.filterOptions)

        // Trigger forceRefresh while initial filter options are still loading, and fail the refresh search.
        repo.failNext = true
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val restored = assertIs<SearchUiState.Content>(holder.state.value)
        assertFalse(restored.isRefreshing)
        assertEquals("Inception", restored.query)
        assertEquals(listOf("Inception"), restored.rawResults.mapTitle())
        assertEquals(SearchFilterOptionsUiState.Loading, restored.filterOptions)

        // Completing the in-flight filter options must update the restored content instead of leaving it stuck in Loading.
        initialFilterGate.complete(
            DomainResult.Success(
                SearchFilterOptions(
                    genres = listOf("Sci-Fi"),
                    years = listOf(2010),
                ),
            ),
        )
        scope.advanceUntilIdle()

        val recovered = assertIs<SearchUiState.Content>(holder.state.value)
        assertFalse(recovered.isRefreshing)
        val filterOptions = assertIs<SearchFilterOptionsUiState.Content>(recovered.filterOptions)
        assertEquals(listOf("Sci-Fi"), filterOptions.options.genres)
        assertEquals(listOf(2010), filterOptions.options.years)
    }

    @Test
    fun forceRefreshFailurePreservesFilterOptionsThatCompletedDuringInFlightRefresh() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableSearchRepository()
        val initialFilterGate = CompletableDeferred<DomainResult<SearchFilterOptions>>()
        repo.filterOptionsProvider = { initialFilterGate.await() }
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )

        holder.updateQuery("Inception")
        holder.search()
        scope.advanceUntilIdle()
        assertEquals(SearchFilterOptionsUiState.Loading, assertIs<SearchUiState.Content>(holder.state.value).filterOptions)

        val refreshSearchGate = CompletableDeferred<Unit>()
        repo.gate = refreshSearchGate
        repo.failNext = true
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val refreshing = assertIs<SearchUiState.Content>(holder.state.value)
        assertTrue(refreshing.isRefreshing)
        assertEquals(SearchFilterOptionsUiState.Loading, refreshing.filterOptions)

        // Initial filter options resolve while forceRefresh search is still in flight.
        initialFilterGate.complete(DomainResult.Success(SearchFilterOptions(genres = listOf("Thriller"))))
        scope.advanceUntilIdle()

        val refreshingWithFilters = assertIs<SearchUiState.Content>(holder.state.value)
        assertTrue(refreshingWithFilters.isRefreshing)
        assertEquals(
            listOf("Thriller"),
            assertIs<SearchFilterOptionsUiState.Content>(refreshingWithFilters.filterOptions).options.genres,
        )

        // Now forceRefresh search fails: restored Content must clear isRefreshing without reverting filterOptions to Loading.
        refreshSearchGate.complete(Unit)
        scope.advanceUntilIdle()

        val restored = assertIs<SearchUiState.Content>(holder.state.value)
        assertFalse(restored.isRefreshing)
        assertEquals(
            listOf("Thriller"),
            assertIs<SearchFilterOptionsUiState.Content>(restored.filterOptions).options.genres,
        )
    }

    @Test
    fun virtualTimeSearchRendersResultsInSingleRoundTripWithoutWaitingForFilterOptions() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableSearchRepository()
        repo.searchDelayMs = 100L
        repo.filterOptionsProvider = {
            delay(400L)
            DomainResult.Success(SearchFilterOptions(genres = listOf("Drama")))
        }
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )
        scope.advanceUntilIdle()

        holder.updateQuery("Inception")
        holder.search()
        scope.advanceTimeBy(100L)
        scope.runCurrent()

        val rendered = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(listOf("Inception"), rendered.rawResults.mapTitle())
        assertEquals(SearchFilterOptionsUiState.Loading, rendered.filterOptions)

        scope.advanceUntilIdle()
        val completed = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(
            listOf("Drama"),
            assertIs<SearchFilterOptionsUiState.Content>(completed.filterOptions).options.genres,
        )
    }

    private fun sampleResults(): List<SearchResult> = listOf(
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
        SearchResult.Person(
            PersonSearchItem(
                ref = PersonRef(serverId, PersonId("person-1"), "Bryan Cranston"),
                name = "Bryan Cranston",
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

    private class RecordingSearchRepository(
        private val suggestions: List<String>,
    ) : MediaRepository {
        var lastSearchQuery: SearchQuery? = null

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(emptyList())

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
            DomainResult.Success(emptyList())

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> {
            lastSearchQuery = query
            return DomainResult.Success(
                listOf(
                    SearchResult.Media(
                        MediaItem(
                            ref = MediaRef(query.serverId, MediaId("suggested-media")),
                            title = query.keyword,
                            type = MediaType.Movie,
                        ),
                    ),
                ),
            )
        }

        override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
            DomainResult.Success(suggestions.map { SearchSuggestion(text = it) })

        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
            DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))

        override suspend fun personDetails(ref: PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
            DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))

        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
            DomainResult.Success(Unit)
    }

    /**
     * 可门闩 / 可失败的搜索仓库：用于 forceRefresh 手动刷新测试。
     * - [gate] 非空时 searchResults 会挂起等待，暴露刷新进行中的中间态（isRefreshing==true）。
     * - [failNext] 为真时下一次 searchResults 返回失败，验证「保留旧结果、仅清刷新态」（ADR-0041 §4.5）。
     * - [searchCount] 记录重读实际发生的次数。
     */
    private class MutableSearchRepository : MediaRepository {
        var failNext: Boolean = false
        var gate: CompletableDeferred<Unit>? = null
        var searchDelayMs: Long = 0L
        var searchCount: Int = 0
        var filterOptionsProvider: suspend () -> DomainResult<SearchFilterOptions> = {
            DomainResult.Success(SearchFilterOptions())
        }

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(emptyList())

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
            DomainResult.Success(emptyList())

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> {
            searchCount++
            if (searchDelayMs > 0L) delay(searchDelayMs)
            gate?.await()
            return if (failNext) {
                DomainResult.Failure(DomainError.ExternalFailure("refresh failed"))
            } else {
                DomainResult.Success(
                    listOf(
                        SearchResult.Media(
                            MediaItem(
                                ref = MediaRef(query.serverId, MediaId("suggested-media")),
                                title = query.keyword,
                                type = MediaType.Movie,
                            ),
                        ),
                    ),
                )
            }
        }

        override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
            DomainResult.Success(listOf(SearchSuggestion(text = "Inception")))

        override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> =
            filterOptionsProvider()

        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
            DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))

        override suspend fun personDetails(ref: PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
            DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))

        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
            DomainResult.Success(Unit)
    }

    /** 空偏好仓库：本套件测试的搜索均不涉及分类过滤，读取始终返回空偏好（全部可见）。 */
    private class EmptyCategoryPreferenceRepository : LibraryCategoryPreferenceRepository {
        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(LibraryCategoryPreference.Empty)

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> = DomainResult.Success(Unit)
    }

    private class MemoryCategoryPreferenceRepository(
        private val preference: LibraryCategoryPreference,
    ) : LibraryCategoryPreferenceRepository {
        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(preference)

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> = DomainResult.Success(Unit)
    }

    private class FilteringSearchRepository(
        private val libraries: List<LibrarySummary>,
        private val searchResults: List<SearchResult>,
        private val suggestions: List<SearchSuggestion>,
    ) : MediaRepository {
        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(libraries)

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
            DomainResult.Success(emptyList())

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> =
            DomainResult.Success(searchResults)

        override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
            DomainResult.Success(suggestions)

        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
            DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))

        override suspend fun personDetails(ref: PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
            DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))

        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
            DomainResult.Success(Unit)
    }
}

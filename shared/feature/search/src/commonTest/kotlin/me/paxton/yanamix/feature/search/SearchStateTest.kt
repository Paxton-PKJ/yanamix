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
import kotlinx.coroutines.launch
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
import me.paxton.yanamix.domain.repository.SessionIdentity
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaPlaybackFilter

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
                playback = MediaPlaybackFilter.InProgress,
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
    fun playbackFilterPreservesUnwatchedVsNullParityAndPersonHandling() {
        val noRecord = SearchResult.Media(
            MediaItem(
                ref = MediaRef(serverId, MediaId("no-record")),
                title = "No Record",
                type = MediaType.Movie,
                watchedState = null,
                isFavorite = true,
            ),
        )
        val explicitUnwatched = SearchResult.Media(
            MediaItem(
                ref = MediaRef(serverId, MediaId("unwatched")),
                title = "Explicit Unwatched",
                type = MediaType.Movie,
                watchedState = watched("unwatched", WatchStatus.Unwatched),
                isFavorite = false,
            ),
        )
        val inProgress = SearchResult.Media(
            MediaItem(
                ref = MediaRef(serverId, MediaId("in-progress")),
                title = "In Progress",
                type = MediaType.Movie,
                watchedState = watched("in-progress", WatchStatus.InProgress),
            ),
        )
        val watchedItem = SearchResult.Media(
            MediaItem(
                ref = MediaRef(serverId, MediaId("watched")),
                title = "Watched",
                type = MediaType.Movie,
                watchedState = watched("watched", WatchStatus.Watched),
            ),
        )
        val person = SearchResult.Person(
            PersonSearchItem(
                ref = PersonRef(serverId, PersonId("actor-1"), "Bryan Cranston"),
                name = "Bryan Cranston",
            ),
        )
        val all = listOf(noRecord, explicitUnwatched, inProgress, watchedItem, person)

        assertEquals(
            listOf("No Record", "Explicit Unwatched", "In Progress", "Watched", "Bryan Cranston"),
            applySearchResultView(
                results = all,
                filter = SearchFilterState(playback = MediaPlaybackFilter.All),
                sortOption = SearchSortOption.Relevance,
                sortDirection = SearchSortDirection.Ascending,
            ).mapTitle(),
        )
        assertEquals(
            listOf("No Record", "Explicit Unwatched", "Bryan Cranston"),
            applySearchResultView(
                results = all,
                filter = SearchFilterState(playback = MediaPlaybackFilter.Unwatched),
                sortOption = SearchSortOption.Relevance,
                sortDirection = SearchSortDirection.Ascending,
            ).mapTitle(),
        )
        assertEquals(
            listOf("No Record"),
            applySearchResultView(
                results = all,
                filter = SearchFilterState(playback = MediaPlaybackFilter.Unwatched, favoriteOnly = true),
                sortOption = SearchSortOption.Relevance,
                sortDirection = SearchSortDirection.Ascending,
            ).mapTitle(),
        )
        assertEquals(
            listOf("In Progress"),
            applySearchResultView(
                results = all,
                filter = SearchFilterState(playback = MediaPlaybackFilter.InProgress),
                sortOption = SearchSortOption.Relevance,
                sortDirection = SearchSortDirection.Ascending,
            ).mapTitle(),
        )
        assertEquals(
            listOf("Watched"),
            applySearchResultView(
                results = all,
                filter = SearchFilterState(playback = MediaPlaybackFilter.Watched),
                sortOption = SearchSortOption.Relevance,
                sortDirection = SearchSortDirection.Ascending,
            ).mapTitle(),
        )
    }

    @Test
    fun displayStyleStorageRoundTripsAndPersists() {
        assertEquals(
            listOf("list", "poster_grid", "backdrop_cards", "banner_cards"),
            MediaCardDisplayStyle.entries.map { it.storageValue },
        )
        MediaCardDisplayStyle.entries.forEach { style ->
            assertEquals(style, MediaCardDisplayStyle.fromStorageValue(style.storageValue))
        }
        assertNull(MediaCardDisplayStyle.fromStorageValue("unknown"))

        val stored = mutableMapOf("search.results.displayStyle" to "backdrop_cards")
        val holder = SearchStateHolder(
            mediaRepo = RecordingSearchRepository(suggestions = emptyList()),
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            readSetting = { key -> stored[key] },
            writeSetting = { key, value ->
                if (value == null) stored.remove(key) else stored[key] = value
            },
        )

        assertEquals(MediaCardDisplayStyle.BackdropCards, holder.state.value.displayStyle)

        holder.updateDisplayStyle(MediaCardDisplayStyle.BannerCards)
        assertEquals("banner_cards", stored["search.results.displayStyle"])
        assertEquals(MediaCardDisplayStyle.BannerCards, holder.state.value.displayStyle)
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
            ).searchYearRangeLabel(ongoingPresent = "至今"),
        )
        assertEquals(
            "2008-至今",
            MediaItem(
                ref = MediaRef(serverId, MediaId("series-ongoing")),
                title = "Ongoing Series",
                type = MediaType.Series,
                productionYear = 2008,
            ).searchYearRangeLabel(ongoingPresent = "至今"),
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

    @Test
    fun searchResultsAndSuggestionsUseSingleBatchAttributionCallPerList() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val libVisible = LibraryId("lib-visible")
        val libHidden = LibraryId("lib-hidden")
        val subFolder = LibraryId("subfolder-1")
        val repo = BatchAttributionSearchRepository(
            libraries = listOf(
                LibrarySummary(libVisible, serverId, "Visible", setOf(MediaType.Movie, MediaType.Series)),
                LibrarySummary(libHidden, serverId, "Hidden", setOf(MediaType.Movie, MediaType.Series)),
            ),
            searchResults = listOf(
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("m-direct-visible")),
                        title = "Direct Visible Movie",
                        type = MediaType.Movie,
                        libraryId = libVisible,
                    ),
                ),
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("m-sub-visible")),
                        title = "Subfolder Visible Movie",
                        type = MediaType.Movie,
                        libraryId = subFolder,
                    ),
                ),
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("m-sub-hidden")),
                        title = "Subfolder Hidden Movie",
                        type = MediaType.Movie,
                        libraryId = subFolder,
                    ),
                ),
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("ep-visible-1")),
                        title = "Visible Episode 1",
                        type = MediaType.Episode,
                        libraryId = subFolder,
                        seriesRef = MediaRef(serverId, MediaId("series-visible")),
                    ),
                ),
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("ep-visible-2")),
                        title = "Visible Episode 2",
                        type = MediaType.Episode,
                        libraryId = subFolder,
                        seriesRef = MediaRef(serverId, MediaId("series-visible")),
                    ),
                ),
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("ep-hidden")),
                        title = "Hidden Episode",
                        type = MediaType.Episode,
                        libraryId = subFolder,
                        seriesRef = MediaRef(serverId, MediaId("series-hidden")),
                    ),
                ),
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("m-unresolvable")),
                        title = "Unresolvable Movie",
                        type = MediaType.Movie,
                        libraryId = null,
                    ),
                ),
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("m-failed")),
                        title = "Failed Lookup Movie",
                        type = MediaType.Movie,
                        libraryId = null,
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
                SearchSuggestion(text = "Direct Visible Hint", libraryId = libVisible, mediaId = MediaId("s-direct")),
                SearchSuggestion(text = "Resolved Visible Hint", libraryId = subFolder, mediaId = MediaId("s-vis")),
                SearchSuggestion(text = "Resolved Hidden Hint", libraryId = subFolder, mediaId = MediaId("s-hid")),
                SearchSuggestion(text = "Unresolvable Hint", libraryId = null, mediaId = MediaId("s-null")),
                SearchSuggestion(text = "Failed Hint", libraryId = null, mediaId = MediaId("s-fail")),
                SearchSuggestion(text = "No Id Hint", libraryId = null, mediaId = null),
            ),
            attribution = mapOf(
                MediaId("m-sub-visible") to DomainResult.Success(libVisible),
                MediaId("m-sub-hidden") to DomainResult.Success(libHidden),
                MediaId("series-visible") to DomainResult.Success(libVisible),
                MediaId("series-hidden") to DomainResult.Success(libHidden),
                MediaId("m-unresolvable") to DomainResult.Success(null),
                MediaId("m-failed") to DomainResult.Failure(DomainError.ExternalFailure("lookup failed")),
                MediaId("s-vis") to DomainResult.Success(libVisible),
                MediaId("s-hid") to DomainResult.Success(libHidden),
                MediaId("s-null") to DomainResult.Success(null),
                MediaId("s-fail") to DomainResult.Failure(DomainError.ExternalFailure("suggestion lookup failed")),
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
        assertEquals(
            listOf("Direct Visible Hint", "Resolved Visible Hint", "Unresolvable Hint", "Failed Hint", "No Id Hint"),
            suggestions.suggestions,
        )
        assertEquals(0, repo.singleResolveCalls, "suggestions must not use sequential resolveItemLibraryId")
        assertEquals(
            listOf(setOf(MediaId("s-vis"), MediaId("s-hid"), MediaId("s-null"), MediaId("s-fail"))),
            repo.batchResolveCalls,
        )

        holder.updateQuery("test")
        holder.search()
        scope.advanceUntilIdle()

        val content = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(
            listOf(
                "Direct Visible Movie",
                "Subfolder Visible Movie",
                "Visible Episode 1",
                "Visible Episode 2",
                "Unresolvable Movie",
                "Failed Lookup Movie",
                "Actor",
            ),
            content.rawResults.mapTitle(),
        )
        assertEquals(0, repo.singleResolveCalls, "search results must not use sequential resolveItemLibraryId")
        assertEquals(2, repo.batchResolveCalls.size)
        assertEquals(
            setOf(
                MediaId("m-sub-visible"),
                MediaId("m-sub-hidden"),
                MediaId("series-visible"),
                MediaId("series-hidden"),
                MediaId("m-unresolvable"),
                MediaId("m-failed"),
            ),
            repo.batchResolveCalls[1],
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededBatchAttributionDoesNotPublishAccountASearchResultsOrOverwriteAccountB() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libVisible = LibraryId("lib-visible")
        val libHidden = LibraryId("lib-hidden")
        val libraries = listOf(
            LibrarySummary(libVisible, serverId, "Movies"),
            LibrarySummary(libHidden, serverId, "Hidden"),
        )
        var activeAccount = "A"
        val accountAEntered = CompletableDeferred<Unit>()
        val releaseAccountA = CompletableDeferred<Unit>()
        var secondAEntered: CompletableDeferred<Unit>? = null
        var releaseSecondA: CompletableDeferred<Unit>? = null

        val repo = object : MediaRepository {
            override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
                DomainResult.Success(libraries)

            override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
                DomainResult.Success(emptyList())

            override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
                DomainResult.Success(emptyList())

            override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> {
                val item = if (activeAccount == "A") {
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("movie-only-a")),
                        title = "Only For A Movie",
                        type = MediaType.Movie,
                        libraryId = null,
                    )
                } else {
                    MediaItem(
                        ref = MediaRef(serverId, MediaId("movie-only-b")),
                        title = "Only For B Movie",
                        type = MediaType.Movie,
                        libraryId = null,
                    )
                }
                return DomainResult.Success(listOf(SearchResult.Media(item)))
            }

            override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
                DomainResult.Success(emptyList())

            override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
                DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))

            override suspend fun personDetails(ref: PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
                DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))

            override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
                DomainResult.Success(Unit)

            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                val originAccount = activeAccount
                if (originAccount == "A" && MediaId("movie-only-a") in itemIds) {
                    if (!accountAEntered.isCompleted) {
                        accountAEntered.complete(Unit)
                        releaseAccountA.await()
                    } else {
                        secondAEntered?.complete(Unit)
                        releaseSecondA?.await()
                    }
                }
                if (originAccount != activeAccount) {
                    // Deliberately use a non-English message to prove detection does not match English strings.
                    return DomainResult.Failure(DomainError.ExternalFailure("会话已切换", superseded = true))
                }
                return DomainResult.Success(itemIds.associateWith { DomainResult.Success(libVisible) })
            }
        }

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

        // 1. Account A searches and suspends inside batch attribution.
        holder.updateQuery("secret")
        holder.search()
        scope.testScheduler.runCurrent()
        assertTrue(accountAEntered.isCompleted)

        // 2. Switch same server to Account B; B searches and receives B's Content before A resumes.
        activeAccount = "B"
        holder.updateQuery("secret")
        holder.search()
        scope.advanceUntilIdle()
        val bContent = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(listOf("Only For B Movie"), bContent.rawResults.mapTitle())

        // 3. Release Account A; superseded failure must NOT publish A's results or overwrite B's Content.
        releaseAccountA.complete(Unit)
        scope.advanceUntilIdle()
        val afterRelease = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(
            listOf("Only For B Movie"),
            afterRelease.rawResults.mapTitle(),
            "Superseded Account A search results must not overwrite Account B's Content",
        )

        // 4. Also verify when B has NOT searched yet: releasing A's superseded attribution must not publish A.
        activeAccount = "A"
        secondAEntered = CompletableDeferred()
        releaseSecondA = CompletableDeferred()
        holder.updateQuery("second")
        holder.search()
        scope.testScheduler.runCurrent()
        assertTrue(secondAEntered.isCompleted)

        activeAccount = "B"
        releaseSecondA.complete(Unit)
        scope.advanceUntilIdle()
        val stateAfterStaleOnly = holder.state.value
        assertFalse(
            stateAfterStaleOnly is SearchUiState.Content &&
                stateAfterStaleOnly.rawResults.mapTitle().contains("Only For A Movie"),
            "Superseded Account A search results must not be published as Content after switching to B",
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededBatchAttributionDoesNotPublishAccountASuggestionsOrOverwriteAccountB() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libVisible = LibraryId("lib-visible")
        val libHidden = LibraryId("lib-hidden")
        val libraries = listOf(
            LibrarySummary(libVisible, serverId, "Movies"),
            LibrarySummary(libHidden, serverId, "Hidden"),
        )
        var activeAccount = "A"
        var returnPerItemSuperseded = false
        val accountAEntered = CompletableDeferred<Unit>()
        val releaseAccountA = CompletableDeferred<Unit>()

        val repo = object : MediaRepository {
            override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
                DomainResult.Success(libraries)

            override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
                DomainResult.Success(emptyList())

            override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
                DomainResult.Success(emptyList())

            override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> =
                DomainResult.Success(emptyList())

            override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> {
                val suggestion = if (activeAccount == "A") {
                    SearchSuggestion(text = "Only For A Suggestion", libraryId = null, mediaId = MediaId("s-only-a"))
                } else {
                    SearchSuggestion(text = "Only For B Suggestion", libraryId = null, mediaId = MediaId("s-only-b"))
                }
                return DomainResult.Success(listOf(suggestion))
            }

            override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
                DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))

            override suspend fun personDetails(ref: PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
                DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))

            override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
                DomainResult.Success(Unit)

            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                val originAccount = activeAccount
                if (originAccount == "A" && MediaId("s-only-a") in itemIds && !accountAEntered.isCompleted) {
                    accountAEntered.complete(Unit)
                    releaseAccountA.await()
                }
                if (originAccount != activeAccount) {
                    val failure = DomainResult.Failure(DomainError.ExternalFailure("会话已切换", superseded = true))
                    return if (returnPerItemSuperseded) {
                        DomainResult.Success(itemIds.associateWith { failure })
                    } else {
                        failure
                    }
                }
                return DomainResult.Success(itemIds.associateWith { DomainResult.Success(libVisible) })
            }
        }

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
        scope.testScheduler.runCurrent()
        assertTrue(accountAEntered.isCompleted)

        // Switch to Account B and load B's suggestions before A's attribution resumes.
        activeAccount = "B"
        holder.retry()
        scope.advanceUntilIdle()
        val bSuggestions = assertIs<SearchSuggestionUiState.Content>(holder.state.value.suggestions)
        assertEquals(listOf("Only For B Suggestion"), bSuggestions.suggestions)

        // Release Account A; superseded failure must NOT overwrite B's suggestions.
        releaseAccountA.complete(Unit)
        scope.advanceUntilIdle()
        val afterRelease = assertIs<SearchSuggestionUiState.Content>(holder.state.value.suggestions)
        assertEquals(
            listOf("Only For B Suggestion"),
            afterRelease.suggestions,
            "Superseded Account A suggestions must not overwrite Account B's suggestions",
        )

        // Also verify per-item superseded failure (e.g. default resolveItemLibraryIds delegation) blocks stale suggestions.
        returnPerItemSuperseded = true
        activeAccount = "A"
        val perItemEntered = CompletableDeferred<Unit>()
        val releasePerItem = CompletableDeferred<Unit>()
        val perItemHolder = SearchStateHolder(
            mediaRepo = object : MediaRepository by repo {
                override suspend fun resolveItemLibraryIds(
                    serverId: ServerId,
                    itemIds: Set<MediaId>,
                ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                    val originAccount = activeAccount
                    if (originAccount == "A" && MediaId("s-only-a") in itemIds && !perItemEntered.isCompleted) {
                        perItemEntered.complete(Unit)
                        releasePerItem.await()
                    }
                    if (originAccount != activeAccount) {
                        val failure = DomainResult.Failure(DomainError.ExternalFailure("会话已切换", superseded = true))
                        return DomainResult.Success(itemIds.associateWith { failure })
                    }
                    return DomainResult.Success(itemIds.associateWith { DomainResult.Success(libVisible) })
                }
            },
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
        scope.testScheduler.runCurrent()
        assertTrue(perItemEntered.isCompleted)
        activeAccount = "B"
        releasePerItem.complete(Unit)
        scope.advanceUntilIdle()
        assertFalse(
            perItemHolder.state.value.suggestions is SearchSuggestionUiState.Content,
            "Per-item superseded failure must also prevent publishing Account A suggestions",
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun sameSessionOrdinaryOuterAttributionFailureStillPreservesResultsAndSuggestions() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libVisible = LibraryId("lib-visible")
        val libHidden = LibraryId("lib-hidden")
        val libraries = listOf(
            LibrarySummary(libVisible, serverId, "Movies"),
            LibrarySummary(libHidden, serverId, "Hidden"),
        )
        val repo = object : MediaRepository {
            override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
                DomainResult.Success(libraries)

            override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
                DomainResult.Success(emptyList())

            override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
                DomainResult.Success(emptyList())

            override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> =
                DomainResult.Success(
                    listOf(
                        SearchResult.Media(
                            MediaItem(
                                ref = MediaRef(serverId, MediaId("m-keep")),
                                title = "Keep On Ordinary Failure",
                                type = MediaType.Movie,
                                libraryId = null,
                            ),
                        ),
                    ),
                )

            override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
                DomainResult.Success(
                    listOf(SearchSuggestion(text = "Keep Suggestion", libraryId = null, mediaId = MediaId("s-keep"))),
                )

            override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
                DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))

            override suspend fun personDetails(ref: PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
                DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))

            override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
                DomainResult.Success(Unit)

            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> =
                // Even if the English message text looks similar, superseded = false is an ordinary failure.
                DomainResult.Failure(
                    DomainError.ExternalFailure(
                        message = "Item library attribution result was superseded before commit.",
                        superseded = false,
                    ),
                )
        }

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

        val suggestions = assertIs<SearchSuggestionUiState.Content>(holder.state.value.suggestions)
        assertEquals(listOf("Keep Suggestion"), suggestions.suggestions)

        holder.updateQuery("keep")
        holder.search()
        scope.advanceUntilIdle()
        val content = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(listOf("Keep On Ordinary Failure"), content.rawResults.mapTitle())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forceRefreshSupersededWithoutAccountBRequestEndsRefreshingAndClearsAccountAContent() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libVisible = LibraryId("lib-visible")
        val libHidden = LibraryId("lib-hidden")
        val libraries = listOf(
            LibrarySummary(libVisible, serverId, "Movies"),
            LibrarySummary(libHidden, serverId, "Hidden"),
        )
        var activeAccount = "A"
        var pauseNextAttribution = false
        val attributionEntered = CompletableDeferred<Unit>()
        val releaseAccountA = CompletableDeferred<Unit>()
        val movieA = MediaItem(
            ref = MediaRef(serverId, MediaId("m-refresh-a")),
            title = "Account A Movie",
            type = MediaType.Movie,
            libraryId = null,
        )
        val movieB = MediaItem(
            ref = MediaRef(serverId, MediaId("m-refresh-b")),
            title = "Account B Movie",
            type = MediaType.Movie,
            libraryId = null,
        )

        val repo = object : MediaRepository {
            override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
                DomainResult.Success(libraries)
            override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
                DomainResult.Success(emptyList())
            override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
                DomainResult.Success(emptyList())
            override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> =
                DomainResult.Success(listOf(SearchResult.Media(if (activeAccount == "A") movieA else movieB)))
            override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
                DomainResult.Success(emptyList())
            override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> =
                DomainResult.Success(SearchFilterOptions())
            override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
                DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))
            override suspend fun personDetails(ref: PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
                DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))
            override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
                DomainResult.Success(Unit)
            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                val originAccount = activeAccount
                if (originAccount == "A" && pauseNextAttribution && !attributionEntered.isCompleted) {
                    attributionEntered.complete(Unit)
                    releaseAccountA.await()
                }
                if (originAccount != activeAccount) {
                    return DomainResult.Failure(DomainError.ExternalFailure("会话已切换", superseded = true))
                }
                return DomainResult.Success(itemIds.associateWith { DomainResult.Success(libVisible) })
            }
        }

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

        // 1. Account A searches and gets Content.
        holder.updateQuery("film")
        holder.search()
        scope.advanceUntilIdle()
        val initialA = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(listOf("Account A Movie"), initialA.rawResults.mapTitle())

        // 2. Account A triggers forceRefresh (isRefreshing = true), suspends in attribution.
        pauseNextAttribution = true
        holder.forceRefresh()
        scope.testScheduler.runCurrent()
        assertTrue(attributionEntered.isCompleted)
        assertTrue((holder.state.value as SearchUiState.Content).isRefreshing)

        // 3. Switch to B and release A WITHOUT B issuing any request.
        activeAccount = "B"
        releaseAccountA.complete(Unit)
        scope.advanceUntilIdle()

        val afterSuperseded = holder.state.value
        assertFalse(afterSuperseded is SearchUiState.Loading, "Superseded forceRefresh must not stay in Loading")
        assertFalse(afterSuperseded is SearchUiState.Content, "Superseded forceRefresh must not retain Account A Content")
        assertIs<SearchUiState.Error>(afterSuperseded)

        // 4. B can now refresh cleanly.
        holder.forceRefresh()
        scope.advanceUntilIdle()
        val bContent = assertIs<SearchUiState.Content>(holder.state.value)
        assertFalse(bContent.isRefreshing)
        assertEquals(listOf("Account B Movie"), bContent.rawResults.mapTitle())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun accountSwitchDuringPausedFilterOptionsDoesNotCommitAccountARawResults() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val filterEntered = CompletableDeferred<Unit>()
        val releaseFilter = CompletableDeferred<Unit>()
        var activeAccount = "A"
        val movieA = MediaItem(
            ref = MediaRef(serverId, MediaId("m-filter-a")),
            title = "Only For A Filter",
            type = MediaType.Movie,
            libraryId = LibraryId("lib-visible"),
        )
        val movieB = MediaItem(
            ref = MediaRef(serverId, MediaId("m-filter-b")),
            title = "Only For B Filter",
            type = MediaType.Movie,
            libraryId = LibraryId("lib-visible"),
        )

        val repo = object : MediaRepository {
            override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
                DomainResult.Success(listOf(LibrarySummary(LibraryId("lib-visible"), serverId, "Movies")))
            override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
                DomainResult.Success(emptyList())
            override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
                DomainResult.Success(emptyList())
            override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> =
                DomainResult.Success(listOf(SearchResult.Media(if (activeAccount == "A") movieA else movieB)))
            override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
                DomainResult.Success(emptyList())
            override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> {
                val originAccount = activeAccount
                if (originAccount == "A" && !filterEntered.isCompleted) {
                    filterEntered.complete(Unit)
                    releaseFilter.await()
                }
                if (originAccount != activeAccount) {
                    return DomainResult.Failure(DomainError.ExternalFailure("会话已切换", superseded = true))
                }
                return DomainResult.Success(SearchFilterOptions(genres = listOf("Drama")))
            }
            override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
                DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))
            override suspend fun personDetails(ref: PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
                DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))
            override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
                DomainResult.Success(Unit)
        }

        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(LibraryCategoryPreference.Empty),
            serverId = serverId,
            scope = scope,
        )
        scope.advanceUntilIdle()

        holder.updateQuery("drama")
        holder.search()
        scope.testScheduler.runCurrent()
        assertTrue(filterEntered.isCompleted)

        activeAccount = "B"
        releaseFilter.complete(Unit)
        scope.advanceUntilIdle()

        val afterSuperseded = holder.state.value
        assertFalse(
            afterSuperseded is SearchUiState.Content,
            "Superseded filterOptions must prevent committing Account A rawResults",
        )
        assertIs<SearchUiState.Error>(afterSuperseded)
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

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededInitialSearchAndSuggestionsEndInRecoverableErrorNotLoading() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libVisible = LibraryId("lib-visible")
        val libHidden = LibraryId("lib-hidden")
        var activeAccount = "A"
        val sugEntered = CompletableDeferred<Unit>()
        val releaseSug = CompletableDeferred<Unit>()
        val searchEntered = CompletableDeferred<Unit>()
        val releaseSearch = CompletableDeferred<Unit>()
        val movieA = MediaItem(MediaRef(serverId, MediaId("m-init-a")), "Account A", MediaType.Movie, libraryId = null)
        val movieB = MediaItem(MediaRef(serverId, MediaId("m-init-b")), "Account B", MediaType.Movie, libraryId = null)

        val repo = object : MediaRepository {
            override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
                DomainResult.Success(
                    listOf(
                        LibrarySummary(libVisible, serverId, "Movies"),
                        LibrarySummary(libHidden, serverId, "Hidden"),
                    ),
                )
            override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = DomainResult.Success(emptyList())
            override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = DomainResult.Success(emptyList())
            override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> =
                DomainResult.Success(listOf(SearchResult.Media(if (activeAccount == "A") movieA else movieB)))
            override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
                DomainResult.Success(
                    listOf(
                        SearchSuggestion(
                            text = if (activeAccount == "A") "Sug A" else "Sug B",
                            libraryId = null,
                            mediaId = MediaId(if (activeAccount == "A") "sug-a" else "sug-b"),
                        ),
                    ),
                )
            override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> =
                DomainResult.Success(SearchFilterOptions())
            override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
                DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))
            override suspend fun personDetails(ref: PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
                DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))
            override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
                DomainResult.Success(Unit)
            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                val origin = activeAccount
                if (origin == "A" && MediaId("sug-a") in itemIds) {
                    sugEntered.complete(Unit)
                    releaseSug.await()
                }
                if (origin == "A" && MediaId("m-init-a") in itemIds) {
                    searchEntered.complete(Unit)
                    releaseSearch.await()
                }
                if (origin != activeAccount) {
                    return DomainResult.Failure(DomainError.ExternalFailure("会话已切换", superseded = true))
                }
                return DomainResult.Success(itemIds.associateWith { DomainResult.Success(libVisible) })
            }
        }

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
        scope.testScheduler.runCurrent()
        assertTrue(sugEntered.isCompleted)

        // Start initial search as Account A too.
        holder.updateQuery("film")
        holder.search()
        scope.testScheduler.runCurrent()
        assertTrue(searchEntered.isCompleted)

        // Switch to Account B and release BOTH without B issuing a new request.
        activeAccount = "B"
        releaseSug.complete(Unit)
        releaseSearch.complete(Unit)
        scope.advanceUntilIdle()

        assertIs<SearchUiState.Error>(holder.state.value, "Superseded initial search must not stay stuck in Loading")
        assertIs<SearchSuggestionUiState.Error>(
            holder.state.value.suggestions,
            "Superseded suggestions must not stay stuck in Loading",
        )

        // Account B can retry search and suggestions cleanly.
        holder.retry()
        scope.advanceUntilIdle()
        val contentB = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(listOf("Account B"), contentB.rawResults.mapTitle())

        holder.updateQuery("")
        holder.retry()
        scope.advanceUntilIdle()
        val sugB = assertIs<SearchSuggestionUiState.Content>(holder.state.value.suggestions)
        assertEquals(listOf("Sug B"), sugB.suggestions)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reviewForceRefreshEndsRefreshingWithoutUncaughtExceptionWhenSessionIdentityThrows() = runTest {
        val uncaught = mutableListOf<Throwable>()
        val handler = kotlinx.coroutines.CoroutineExceptionHandler { _, error -> uncaught += error }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher + handler)
        val delegate = MutableSearchRepository()
        var failMode: String? = null
        val repo = object : MediaRepository by delegate {
            override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<SessionIdentity> = when (failMode) {
                "throw" -> throw IllegalStateException("{\"secret\":\"raw-config-throw\"}")
                "failure" -> DomainResult.Failure(
                    DomainError.StorageFailure("raw storage detail {\"secret\":\"raw-config-fail\"}"),
                )
                else -> DomainResult.Success(SessionIdentity.Active("session-A"))
            }
        }

        // 1. Initial suggestions load with StorageFailure ends in recoverable Error without leaking raw config.
        failMode = "failure"
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )
        testScheduler.advanceUntilIdle()
        assertEquals(0, uncaught.size, "Initial suggestions session failure must not escape: $uncaught")
        val initialSugErr = assertIs<SearchSuggestionUiState.Error>(holder.state.value.suggestions)
        assertFalse("raw-config-fail" in (initialSugErr.error?.message ?: ""), "Suggestions error must not leak raw config")

        // Retry suggestions once storage recovers.
        failMode = null
        holder.retry()
        testScheduler.advanceUntilIdle()
        assertIs<SearchSuggestionUiState.Content>(holder.state.value.suggestions)

        // 2. Normal search succeeds.
        holder.updateQuery("Movie")
        holder.search()
        testScheduler.advanceUntilIdle()
        assertIs<SearchUiState.Content>(holder.state.value)

        // 3. Manual forceRefresh when currentSessionIdentity throws ends refreshing cleanly.
        failMode = "throw"
        holder.forceRefresh()
        testScheduler.advanceUntilIdle()
        assertEquals(0, uncaught.size, "Session identity failure must not escape as uncaught exception: $uncaught")
        val after = assertIs<SearchUiState.Content>(holder.state.value)
        assertFalse(after.isRefreshing, "forceRefresh must end with isRefreshing=false when session identity fails")

        // 4. Fresh search when currentSessionIdentity throws enters recoverable Error without leaking raw config.
        holder.updateQuery("Other")
        holder.search()
        testScheduler.advanceUntilIdle()
        assertEquals(0, uncaught.size)
        val searchErr = assertIs<SearchUiState.Error>(holder.state.value)
        assertFalse("raw-config-throw" in (searchErr.error?.message ?: ""), "Error must not leak raw config: ${searchErr.error}")

        // 5. Retryable once failure clears.
        failMode = null
        holder.retry()
        testScheduler.advanceUntilIdle()
        val recovered = assertIs<SearchUiState.Content>(holder.state.value)
        assertFalse(recovered.isRefreshing)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reviewSessionIdentityCancellationPropagatesAndOlderFailureDoesNotOverwriteSuccessor() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        var callCount = 0
        val delegate = MutableSearchRepository()
        val repo = object : MediaRepository by delegate {
            override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<SessionIdentity> =
                DomainResult.Success(SessionIdentity.Active("session-A"))

            override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> {
                callCount++
                if (query.keyword == "first") {
                    firstEntered.complete(Unit)
                    try {
                        releaseFirst.await()
                    } catch (_: kotlinx.coroutines.CancellationException) {
                        // Simulate non-cancellable return after successor started
                    }
                    return DomainResult.Failure(DomainError.StorageFailure("late failure"))
                }
                if (query.keyword == "second") {
                    secondEntered.complete(Unit)
                    releaseSecond.await()
                }
                return delegate.searchResults(query)
            }
        }
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )
        scope.advanceUntilIdle()

        holder.updateQuery("first")
        holder.search()
        scope.testScheduler.runCurrent()
        assertTrue(firstEntered.isCompleted)

        holder.updateQuery("second")
        holder.search()
        scope.testScheduler.runCurrent()
        assertTrue(secondEntered.isCompleted)

        releaseFirst.complete(Unit)
        scope.testScheduler.runCurrent()
        assertIs<SearchUiState.Loading>(holder.state.value, "Older failed search must not overwrite successor Loading")

        releaseSecond.complete(Unit)
        scope.advanceUntilIdle()
        assertIs<SearchUiState.Content>(holder.state.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reviewAccountASuggestionsAreNotReusedByAccountBAfterSearchAndClearQuery() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        var activeAccount = "A"
        val delegate = MutableSearchRepository()
        val repo = object : MediaRepository by delegate {
            override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<SessionIdentity> =
                DomainResult.Success(SessionIdentity.Active("session-$activeAccount"))
            override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
                DomainResult.Success(listOf(SearchSuggestion(text = "suggestion-$activeAccount")))
            override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> =
                DomainResult.Success(
                    listOf(
                        SearchResult.Media(
                            MediaItem(
                                ref = MediaRef(serverId, MediaId("m-$activeAccount")),
                                title = "result-$activeAccount",
                                type = MediaType.Movie,
                            ),
                        ),
                    ),
                )
        }
        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )
        scope.advanceUntilIdle()
        val initialIdle = assertIs<SearchUiState.Idle>(holder.state.value)
        assertEquals(listOf("suggestion-A"), assertIs<SearchSuggestionUiState.Content>(initialIdle.suggestions).suggestions)

        // Switch same server to B without A ever searching, and record EVERY emitted state after search starts.
        activeAccount = "B"
        val emittedAfterBSearch = mutableListOf<SearchUiState>()
        holder.updateQuery("hello")
        val collectJob = scope.backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            holder.state.collect { emittedAfterBSearch += it }
        }
        // Drop the pre-search Idle snapshot captured on subscription before B's search begins.
        emittedAfterBSearch.clear()

        holder.search()
        scope.advanceUntilIdle()

        val bContent = assertIs<SearchUiState.Content>(holder.state.value)
        assertFalse(
            bContent.suggestions is SearchSuggestionUiState.Content &&
                (bContent.suggestions as SearchSuggestionUiState.Content).suggestions.contains("suggestion-A"),
            "Account B's Content state must not carry Account A's suggestions",
        )

        // Clear query and inspect Idle BEFORE next dispatch!
        holder.updateQuery("")
        val idleBeforeDispatch = assertIs<SearchUiState.Idle>(holder.state.value)
        assertFalse(
            idleBeforeDispatch.suggestions is SearchSuggestionUiState.Content &&
                (idleBeforeDispatch.suggestions as SearchSuggestionUiState.Content).suggestions.contains("suggestion-A"),
            "Idle state immediately after updateQuery(\"\") must not contain Account A's suggestions: ${idleBeforeDispatch.suggestions}",
        )
        scope.advanceUntilIdle()

        // Verify ZERO states emitted after switching to B ever contained suggestion-A.
        assertTrue(emittedAfterBSearch.isNotEmpty())
        emittedAfterBSearch.forEach { state ->
            val sug = state.suggestions
            assertFalse(
                sug is SearchSuggestionUiState.Content && sug.suggestions.contains("suggestion-A"),
                "No emitted state after Account B takes over may contain Account A's suggestions: $state",
            )
        }
        val finalIdle = assertIs<SearchUiState.Idle>(holder.state.value)
        assertEquals(listOf("suggestion-B"), assertIs<SearchSuggestionUiState.Content>(finalIdle.suggestions).suggestions)
        collectJob.cancel()
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededSearchDoesNotClearAccountBInFlightRefreshingAndSameAccountQueryReplacesSilently() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        var activeAccount = "A"
        val alphaEntered = CompletableDeferred<Unit>()
        val releaseAlpha = CompletableDeferred<Unit>()
        val betaEntered = CompletableDeferred<Unit>()
        val releaseBeta = CompletableDeferred<Unit>()

        val repo = object : MediaRepository {
            override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<SessionIdentity> =
                DomainResult.Success(SessionIdentity.Active("session-$activeAccount"))
            override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = DomainResult.Success(emptyList())
            override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = DomainResult.Success(emptyList())
            override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = DomainResult.Success(emptyList())
            override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> {
                if (query.keyword == "alpha") {
                    alphaEntered.complete(Unit)
                    releaseAlpha.await()
                }
                if (query.keyword == "beta") {
                    betaEntered.complete(Unit)
                    releaseBeta.await()
                }
                return DomainResult.Success(
                    listOf(
                        SearchResult.Media(
                            MediaItem(
                                ref = MediaRef(serverId, MediaId("m-${query.keyword}-$activeAccount")),
                                title = "${query.keyword}-$activeAccount",
                                type = MediaType.Movie,
                            ),
                        ),
                    ),
                )
            }
            override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
                DomainResult.Success(emptyList())
            override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> =
                DomainResult.Success(SearchFilterOptions())
            override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
                DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))
            override suspend fun personDetails(ref: PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
                DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))
            override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
                DomainResult.Success(Unit)
        }

        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )
        scope.advanceUntilIdle()

        // 1. Same-account query replacement: "alpha" is replaced by "beta" silently (no session Error).
        holder.updateQuery("alpha")
        holder.search()
        scope.testScheduler.runCurrent()
        assertTrue(alphaEntered.isCompleted)

        holder.updateQuery("beta")
        holder.search()
        scope.testScheduler.runCurrent()
        assertTrue(betaEntered.isCompleted)
        releaseAlpha.complete(Unit)
        scope.testScheduler.runCurrent()
        assertIs<SearchUiState.Loading>(holder.state.value, "Replaced same-account query must not overwrite successor Loading")

        releaseBeta.complete(Unit)
        scope.advanceUntilIdle()
        val afterBeta = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(listOf("beta-A"), afterBeta.rawResults.mapTitle())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun accountSwitchDuringPausedSearchOrSuggestionsWithNoHiddenLibrariesRejectsAccountAResults() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        var activeAccount = "A"
        val sugEntered = CompletableDeferred<Unit>()
        val releaseSug = CompletableDeferred<Unit>()
        val searchEntered = CompletableDeferred<Unit>()
        val releaseSearch = CompletableDeferred<Unit>()

        // Note: NO hidden libraries, and fake searchResults/searchSuggestions return DomainResult.Success
        // (not hardcoded isSuperseded). Protection comes from SearchStateHolder binding to currentSessionIdentity.
        val repo = object : MediaRepository {
            override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<SessionIdentity> =
                DomainResult.Success(SessionIdentity.Active("session-$activeAccount"))
            override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = DomainResult.Success(emptyList())
            override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = DomainResult.Success(emptyList())
            override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = DomainResult.Success(emptyList())
            override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> {
                val origin = activeAccount
                if (origin == "A" && !searchEntered.isCompleted) {
                    searchEntered.complete(Unit)
                    releaseSearch.await()
                }
                return DomainResult.Success(
                    listOf(
                        SearchResult.Media(
                            MediaItem(
                                ref = MediaRef(serverId, MediaId("m-no-hidden-$origin")),
                                title = "Result $origin",
                                type = MediaType.Movie,
                            ),
                        ),
                    ),
                )
            }
            override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> {
                val origin = activeAccount
                if (origin == "A" && !sugEntered.isCompleted) {
                    sugEntered.complete(Unit)
                    releaseSug.await()
                }
                return DomainResult.Success(listOf(SearchSuggestion(text = "Sug $origin")))
            }
            override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> =
                DomainResult.Success(SearchFilterOptions())
            override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
                DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))
            override suspend fun personDetails(ref: PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
                DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))
            override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
                DomainResult.Success(Unit)
        }

        val holder = SearchStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = EmptyCategoryPreferenceRepository(),
            serverId = serverId,
            scope = scope,
        )
        scope.testScheduler.runCurrent()
        assertTrue(sugEntered.isCompleted)

        holder.updateQuery("matrix")
        holder.search()
        scope.testScheduler.runCurrent()
        assertTrue(searchEntered.isCompleted)

        // Switch to Account B while BOTH searchResults and searchSuggestions are suspended (no hidden libraries!).
        activeAccount = "B"
        releaseSug.complete(Unit)
        releaseSearch.complete(Unit)
        scope.advanceUntilIdle()

        assertIs<SearchUiState.Error>(
            holder.state.value,
            "Paused searchResults with no hidden libraries must reject Account A result after account switch",
        )
        assertIs<SearchSuggestionUiState.Error>(
            holder.state.value.suggestions,
            "Paused searchSuggestions with no hidden libraries must reject Account A result after account switch",
        )

        // Account B can now search and load suggestions cleanly.
        holder.retry()
        scope.advanceUntilIdle()
        val contentB = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals(listOf("Result B"), contentB.rawResults.mapTitle())

        holder.updateQuery("")
        holder.retry()
        scope.advanceUntilIdle()
        val sugB = assertIs<SearchSuggestionUiState.Content>(holder.state.value.suggestions)
        assertEquals(listOf("Sug B"), sugB.suggestions)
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

    private class BatchAttributionSearchRepository(
        private val libraries: List<LibrarySummary>,
        private val searchResults: List<SearchResult>,
        private val suggestions: List<SearchSuggestion>,
        private val attribution: Map<MediaId, DomainResult<LibraryId?>>,
    ) : MediaRepository {
        var singleResolveCalls = 0
        val batchResolveCalls = mutableListOf<Set<MediaId>>()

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

        override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> {
            singleResolveCalls++
            return attribution[ref.mediaId] ?: DomainResult.Success(null)
        }

        override suspend fun resolveItemLibraryIds(
            serverId: ServerId,
            itemIds: Set<MediaId>,
        ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
            batchResolveCalls += itemIds.toSet()
            return DomainResult.Success(itemIds.associateWith { attribution[it] ?: DomainResult.Success(null) })
        }
    }
}

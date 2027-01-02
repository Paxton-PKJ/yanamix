package me.paxton.yanamix.feature.favorites

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.CachePolicy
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
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import me.paxton.yanamix.ui.foundation.component.MediaPlaybackFilter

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
            filter = MediaItemFilterState(
                selectedGenres = setOf("Crime"),
                selectedTags = setOf("Crime"),
                selectedYears = setOf(2008),
                selectedRatings = setOf("TV-MA"),
                playback = MediaPlaybackFilter.InProgress,
            ),
        )

        assertEquals(listOf("Breaking Bad"), filtered.mapTitle())
    }

    @Test
    fun yearDecadeFilterMatchesByDecade() {
        val filtered = applyFavoritesResultView(
            results = sampleMediaResults(),
            filter = MediaItemFilterState(selectedYearDecades = setOf(2000)),
        )

        assertEquals(listOf("Breaking Bad"), filtered.mapTitle())
    }

    @Test
    fun playbackFilterPreservesUnwatchedVsNullParityAndPersonHandling() {
        val noRecord = SearchResult.Media(
            MediaItem(
                ref = MediaRef(serverId, MediaId("no-record")),
                title = "No Record",
                type = MediaType.Movie,
                watchedState = null,
            ),
        )
        val explicitUnwatched = SearchResult.Media(
            MediaItem(
                ref = MediaRef(serverId, MediaId("unwatched")),
                title = "Explicit Unwatched",
                type = MediaType.Movie,
                watchedState = watched("unwatched", WatchStatus.Unwatched),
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
            applyFavoritesResultView(all, MediaItemFilterState(playback = MediaPlaybackFilter.All)).mapTitle(),
        )
        assertEquals(
            listOf("No Record", "Explicit Unwatched", "Bryan Cranston"),
            applyFavoritesResultView(all, MediaItemFilterState(playback = MediaPlaybackFilter.Unwatched)).mapTitle(),
        )
        assertEquals(
            listOf("In Progress"),
            applyFavoritesResultView(all, MediaItemFilterState(playback = MediaPlaybackFilter.InProgress)).mapTitle(),
        )
        assertEquals(
            listOf("Watched"),
            applyFavoritesResultView(all, MediaItemFilterState(playback = MediaPlaybackFilter.Watched)).mapTitle(),
        )
    }

    @Test
    fun defaultFilterReturnsSameFavoritesListInstanceWhileActiveFiltersStillExcludePeople() {
        val person = SearchResult.Person(
            PersonSearchItem(
                ref = PersonRef(serverId, PersonId("actor-1"), "Bryan Cranston"),
                name = "Bryan Cranston",
            ),
        )
        val mixed = sampleMediaResults() + person

        val unfiltered = applyFavoritesResultView(mixed, MediaItemFilterState())
        assertSame(mixed, unfiltered)

        val unwatched = applyFavoritesResultView(
            mixed,
            MediaItemFilterState(playback = MediaPlaybackFilter.Unwatched),
        )
        assertNotSame(mixed, unwatched)
        assertTrue(unwatched.any { it is SearchResult.Person })

        val genreFiltered = applyFavoritesResultView(
            mixed,
            MediaItemFilterState(selectedGenres = setOf("Crime")),
        )
        assertEquals(listOf("Breaking Bad"), genreFiltered.mapTitle())
    }

    @Test
    fun displayStyleStorageRoundTripsAndPersistsPerTab() {
        assertEquals(
            listOf("list", "poster_grid", "backdrop_cards", "banner_cards"),
            MediaCardDisplayStyle.entries.map { it.storageValue },
        )
        MediaCardDisplayStyle.entries.forEach { style ->
            assertEquals(style, MediaCardDisplayStyle.fromStorageValue(style.storageValue))
        }
        assertNull(MediaCardDisplayStyle.fromStorageValue("unknown"))

        val stored = mutableMapOf(
            "favorites.movies.displayStyle" to "backdrop_cards",
            "favorites.series.displayStyle" to "banner_cards",
        )
        val holder = FavoritesStateHolder(
            mediaRepo = RecordingFavoritesRepository(sampleMediaResults()),
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
            readSetting = { key -> stored[key] },
            writeSetting = { key, value ->
                if (value == null) stored.remove(key) else stored[key] = value
            },
        )

        assertEquals(MediaCardDisplayStyle.BackdropCards, holder.state.value.displayStyleFor(FavoritesTab.Movies))
        assertEquals(MediaCardDisplayStyle.BannerCards, holder.state.value.displayStyleFor(FavoritesTab.Series))
        assertEquals(MediaCardDisplayStyle.PosterGrid, holder.state.value.displayStyleFor(FavoritesTab.Actors))

        holder.updateDisplayStyle(MediaCardDisplayStyle.List)
        assertEquals("list", stored["favorites.movies.displayStyle"])
        assertEquals(MediaCardDisplayStyle.List, holder.state.value.displayStyleFor(FavoritesTab.Movies))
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
    @OptIn(ExperimentalCoroutinesApi::class)
    fun neverLoadedAndLoadedEmptyFavoritesProduceDifferentUi() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = ReactiveFavoritesRepository(
            favoritesResource(value = null, isRevalidating = true),
        )
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = scope,
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )
        scope.advanceUntilIdle()

        assertIs<FavoritesTabState.Loading>(holder.state.value.currentTabState)

        repo.resources.value = favoritesResource(value = emptyList(), loadedAt = 1_000L)
        scope.advanceUntilIdle()

        val content = assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(emptyList(), content.rawResults)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun databaseEmissionUpdatesFavoritesWithoutSettingUserRefreshing() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = ReactiveFavoritesRepository(
            favoritesResource(value = listOf(named("cached")), loadedAt = 1_000L, isRevalidating = true),
        )
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = scope,
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )
        scope.advanceUntilIdle()

        assertEquals(listOf("cached"), assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState).rawResults.mapTitle())
        assertFalse(holder.state.value.isRefreshing)

        repo.resources.value = favoritesResource(value = listOf(named("updated")), loadedAt = 2_000L)
        scope.advanceUntilIdle()

        assertEquals(listOf("updated"), assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState).rawResults.mapTitle())
        assertFalse(holder.state.value.isRefreshing)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun revalidationFailureKeepsFavoriteContentVisible() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val cached = listOf(named("cached"))
        val repo = ReactiveFavoritesRepository(
            favoritesResource(value = cached, loadedAt = 1_000L, isRevalidating = true),
        )
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = scope,
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )
        scope.advanceUntilIdle()

        repo.resources.value = favoritesResource(
            value = cached,
            loadedAt = 1_000L,
            failure = DomainError.ExternalFailure("offline"),
        )
        scope.advanceUntilIdle()

        assertEquals(cached, assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState).rawResults)
        assertFalse(holder.state.value.isRefreshing)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun switchingToLoadedTabDuringRefreshClearsPageRefreshing() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val loaded = favoritesResource(value = listOf(named("cached")), loadedAt = 1_000L)
        val repo = ReactiveFavoritesRepository(
            initial = loaded,
            forceInitial = loaded.copy(isRevalidating = true),
        )
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = scope,
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )
        scope.advanceUntilIdle()
        holder.selectTab(FavoritesTab.Actors)
        scope.advanceUntilIdle()
        holder.selectTab(FavoritesTab.Movies)
        scope.advanceUntilIdle()

        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertTrue(holder.state.value.isRefreshing)

        holder.selectTab(FavoritesTab.Actors)
        scope.advanceUntilIdle()

        assertEquals(FavoritesTab.Actors, holder.state.value.selectedTab)
        assertFalse(holder.state.value.isRefreshing)
    }

    @Test
    fun holderLoadsSelectedTabOnInit() {
        val holder = FavoritesStateHolder(
            mediaRepo = RecordingFavoritesRepository(sampleMediaResults()),
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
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
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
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
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )

        val error = assertIs<FavoritesTabState.Error>(holder.state.value.currentTabState)
        assertEquals("boom", error.error.message)
    }

    // region forceRefresh 手动刷新（ADR-0043 / ADR-0041 §5，页级 isRefreshing）

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forceRefreshShowsPageRefreshingWhileReloadingThenClearsOnSuccess() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = GateableFavoritesRepository(sampleMediaResults())
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = scope,
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )
        advanceUntilIdle()
        assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
        val callsBefore = repo.favoriteCallCount

        // 门闩挂住重读，观察刷新进行中：Content 保留、页级 isRefreshing 置真、不闪整页 Loading。
        val gate = CompletableDeferred<Unit>()
        repo.gate = gate
        holder.forceRefresh()
        advanceUntilIdle()

        assertTrue(holder.state.value.isRefreshing)
        assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(callsBefore + 1, repo.favoriteCallCount)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(holder.state.value.isRefreshing)
        assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forceRefreshFailureKeepsOldContentAndClearsRefreshing() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = GateableFavoritesRepository(sampleMediaResults())
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = scope,
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )
        advanceUntilIdle()
        val before = assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)

        // ADR-0041 §4.5：重读失败保留旧结果、仅清 isRefreshing，不覆盖为 Error、不伪造成功。
        repo.failNext = true
        holder.forceRefresh()
        advanceUntilIdle()

        assertFalse(holder.state.value.isRefreshing)
        val after = assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(before.rawResults.size, after.rawResults.size)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forceRefreshFromErrorStateFallsBackToFullLoad() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = GateableFavoritesRepository(sampleMediaResults())
        repo.failNext = true
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = scope,
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )
        advanceUntilIdle()
        assertIs<FavoritesTabState.Error>(holder.state.value.currentTabState)

        // 非 Content 态（Error）退化为整页 load，可从错误恢复到 Content。
        repo.failNext = false
        holder.forceRefresh()
        advanceUntilIdle()

        assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
    }

    @Test
    fun holderFiltersHiddenLibraryMediaAndKeepsPeople() {
        val visibleLibrary = LibraryId("visible-library")
        val hiddenLibrary = LibraryId("hidden-library")
        val visible = SearchResult.Media(
            MediaItem(MediaRef(serverId, MediaId("visible")), "Visible", MediaType.Movie, libraryId = visibleLibrary),
        )
        val hidden = SearchResult.Media(
            MediaItem(MediaRef(serverId, MediaId("hidden")), "Hidden", MediaType.Movie, libraryId = hiddenLibrary),
        )
        val person = SearchResult.Person(
            PersonSearchItem(
                PersonRef(serverId, PersonId("person"), "Person"),
                name = "Person",
            ),
        )
        val holder = FavoritesStateHolder(
            mediaRepo = VisibilityFavoritesRepository(
                results = listOf(visible, hidden, person),
                libraries = listOf(
                    LibrarySummary(visibleLibrary, serverId, "Visible", setOf(MediaType.Movie)),
                    LibrarySummary(hiddenLibrary, serverId, "Hidden", setOf(MediaType.Movie)),
                ),
            ),
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(
                LibraryCategoryPreference(
                    listOf(
                        LibraryCategoryVisibility(visibleLibrary, visible = true),
                        LibraryCategoryVisibility(hiddenLibrary, visible = false),
                    ),
                ),
            ),
        )

        val content = assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(listOf(visible, person), content.rawResults)
    }

    @Test
    fun holderExposesCategoryPreferenceFailureOnInitialLoad() {
        val preferences = RecordingCategoryPreferenceRepository().apply { failNext = true }

        val holder = FavoritesStateHolder(
            mediaRepo = RecordingFavoritesRepository(sampleMediaResults()),
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = preferences,
        )

        assertIs<FavoritesTabState.Error>(holder.state.value.currentTabState)
    }

    @Test
    fun holderUsesSeriesRefForEpisodesAndResolvesDuplicateRefOnce() {
        val visibleLibrary = LibraryId("visible-library")
        val hiddenLibrary = LibraryId("hidden-library")
        val seriesRef = MediaRef(serverId, MediaId("hidden-series"))
        val repo = VisibilityFavoritesRepository(
            results = listOf("episode-1", "episode-2").map { id ->
                SearchResult.Media(
                    MediaItem(
                        ref = MediaRef(serverId, MediaId(id)),
                        title = id,
                        type = MediaType.Episode,
                        libraryId = visibleLibrary,
                        seriesRef = seriesRef,
                    ),
                )
            },
            libraries = listOf(
                LibrarySummary(visibleLibrary, serverId, "Visible", setOf(MediaType.Movie)),
                LibrarySummary(hiddenLibrary, serverId, "Hidden", setOf(MediaType.Series)),
            ),
            attribution = mapOf(seriesRef.mediaId to hiddenLibrary),
        )
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(
                LibraryCategoryPreference(
                    listOf(
                        LibraryCategoryVisibility(visibleLibrary, visible = true),
                        LibraryCategoryVisibility(hiddenLibrary, visible = false),
                    ),
                ),
            ),
        )

        val content = assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
        assertTrue(content.rawResults.isEmpty())
        assertEquals(listOf(seriesRef), repo.attributionRequests)
    }

    @Test
    fun offlineLocalFavoriteAppearsEvenWhenLibraryRefreshWouldFail() {
        val visibleLibrary = LibraryId("visible-library")
        val hiddenLibrary = LibraryId("hidden-library")
        val newFavorite = SearchResult.Media(
            MediaItem(MediaRef(serverId, MediaId("new-favorite")), "New Favorite", MediaType.Movie, libraryId = visibleLibrary),
        )
        val repo = PolicyAwareLibraryRepository(
            cacheOnlyLibraries = DomainResult.Success(
                listOf(
                    LibrarySummary(visibleLibrary, serverId, "Visible", setOf(MediaType.Movie)),
                    LibrarySummary(hiddenLibrary, serverId, "Hidden", setOf(MediaType.Movie)),
                ),
            ),
            initial = favoritesResource(value = listOf(newFavorite), loadedAt = 1_000L),
        )
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(
                LibraryCategoryPreference(
                    listOf(
                        LibraryCategoryVisibility(visibleLibrary, visible = true),
                        LibraryCategoryVisibility(hiddenLibrary, visible = false),
                    ),
                ),
            ),
        )

        val content = assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(listOf("New Favorite"), content.rawResults.mapTitle())
        assertEquals<CachePolicy>(CachePolicy.CacheOnly, repo.libraryQueries.single().cachePolicy)
    }

    @Test
    fun hiddenCategoryStillFilteredOffline() {
        val visibleLibrary = LibraryId("visible-library")
        val hiddenLibrary = LibraryId("hidden-library")
        val visible = SearchResult.Media(
            MediaItem(MediaRef(serverId, MediaId("visible")), "Visible", MediaType.Movie, libraryId = visibleLibrary),
        )
        val hidden = SearchResult.Media(
            MediaItem(MediaRef(serverId, MediaId("hidden")), "Hidden", MediaType.Movie, libraryId = hiddenLibrary),
        )
        val repo = PolicyAwareLibraryRepository(
            cacheOnlyLibraries = DomainResult.Success(
                listOf(
                    LibrarySummary(visibleLibrary, serverId, "Visible", setOf(MediaType.Movie)),
                    LibrarySummary(hiddenLibrary, serverId, "Hidden", setOf(MediaType.Movie)),
                ),
            ),
            initial = favoritesResource(value = listOf(visible, hidden), loadedAt = 1_000L),
        )
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(
                LibraryCategoryPreference(
                    listOf(
                        LibraryCategoryVisibility(visibleLibrary, visible = true),
                        LibraryCategoryVisibility(hiddenLibrary, visible = false),
                    ),
                ),
            ),
        )

        val content = assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(listOf("Visible"), content.rawResults.mapTitle())
        assertEquals<CachePolicy>(CachePolicy.CacheOnly, repo.libraryQueries.single().cachePolicy)
    }

    @Test
    fun libraryCacheMissStillFailsExplicitly() {
        val repo = PolicyAwareLibraryRepository(
            cacheOnlyLibraries = DomainResult.Failure(DomainError.NotFound("no cached libraries")),
            initial = favoritesResource(value = listOf(named("cached-favorite")), loadedAt = 1_000L),
        )
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = CoroutineScope(Dispatchers.Unconfined),
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )

        assertIs<FavoritesTabState.Error>(holder.state.value.currentTabState)
        assertEquals<CachePolicy>(CachePolicy.CacheOnly, repo.libraryQueries.single().cachePolicy)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun categoryPreferenceChangeReloadsOnlyAtVisibleBoundary() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = RecordingFavoritesRepository(sampleMediaResults())
        val bus = TestDataChangeBus()
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = scope,
            dataChangeBus = bus,
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )
        advanceUntilIdle()
        val callsBefore = repo.favoriteQueries.size

        bus.emit(DataChangeEvent.LibraryCategoryPreferenceChanged(serverId))
        advanceUntilIdle()
        assertEquals(callsBefore, repo.favoriteQueries.size)

        holder.onVisible()
        advanceUntilIdle()
        assertEquals(callsBefore + 1, repo.favoriteQueries.size)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun categoryPreferenceRefreshFailureKeepsOldContent() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val preferences = RecordingCategoryPreferenceRepository()
        val holder = FavoritesStateHolder(
            mediaRepo = RecordingFavoritesRepository(sampleMediaResults()),
            serverId = serverId,
            scope = scope,
            dataChangeBus = TestDataChangeBus(),
            categoryPreferenceRepo = preferences,
        )
        advanceUntilIdle()
        val before = assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)

        preferences.failNext = true
        holder.forceRefresh()
        advanceUntilIdle()

        assertFalse(holder.state.value.isRefreshing)
        val after = assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(before.rawResults, after.rawResults)
    }

    // endregion

    // region ADR-0054 收藏入缓存后的首屏 / 静默重读 / 刷新语义

    // 原 actorsTabIgnoresMediaFavoritesEventsBecauseTheyAreADifferentCacheIdentity 与
    // otherCachedKindsDoNotTriggerAFavoritesReread 随 CachedContentRefreshed 一并删除（ADR-0066 §7）。
    // 它们断言的是「事件 kind 判定必须精确，否则会去读另一张表」；P2c 起本 holder 已改为按标签
    // 订阅自己的查询，缓存身份的区分落在订阅参数上，不再有可判错的 kind。

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun firstLoadReadsCacheFirstWhileManualRefreshAndDirtyRereadDemandServerTruth() = runTest {
        // ADR-0054：三条路径的 CachePolicy 必须不同，否则语义会互相污染——
        // ① 首屏 Default（cache-first，先画本地快照）；
        // ② 手动刷新 ForceRefresh（否则立刻回填同一份快照，等于拿缓存冒充刷新成功，违反 ADR-0043）；
        // ③ 脏标记重读 ForceRefresh（脏位的契约是「只有取得服务器真值才清」，拿缓存清脏就破了它）。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = SwappableFavoritesRepository(sampleMediaResults())
        val bus = TestDataChangeBus()
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = scope,
            dataChangeBus = bus,
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )
        scope.advanceUntilIdle()
        assertEquals<CachePolicy>(CachePolicy.Default, repo.favoriteQueries.single().cachePolicy, "首屏必须 cache-first")

        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals<CachePolicy>(CachePolicy.ForceRefresh, repo.favoriteQueries.last().cachePolicy)
        assertFalse(holder.state.value.isRefreshing)

        bus.emit(DataChangeEvent.FavoriteChanged(MediaRef(serverId, MediaId("m-1")), favorite = false))
        scope.advanceUntilIdle()
        holder.onVisible()
        scope.advanceUntilIdle()
        assertEquals<CachePolicy>(CachePolicy.ForceRefresh, repo.favoriteQueries.last().cachePolicy)
    }

    // endregion

    private fun named(title: String): SearchResult = SearchResult.Media(
        MediaItem(
            ref = MediaRef(serverId, MediaId(title)),
            title = title,
            type = MediaType.Movie,
        ),
    )

    private fun favoritesResource(
        value: List<SearchResult>?,
        loadedAt: Long? = null,
        isRevalidating: Boolean = false,
        failure: DomainError? = null,
    ) = Resource(
        value = value,
        origin = if (value == null) Resource.Origin.None else Resource.Origin.Cache,
        lastLoadedAt = loadedAt?.let(kotlin.time.Instant::fromEpochMilliseconds),
        isRevalidating = isRevalidating,
        lastFailure = failure,
    )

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

        // P7.1b：接口的 suspend favorites 已删除。替身的录制/门闩语义改经本开放钩子承载
        // ——各子类覆写 loadFavorites，observeFavorites 统一按旧 suspend 语义单发射。
        override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> = flow {
            emit(
                when (val result = loadFavorites(query)) {
                    is DomainResult.Success -> Resource(
                        value = result.value,
                        origin = Resource.Origin.Server,
                        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                        isRevalidating = false,
                        lastFailure = null,
                    )
                    is DomainResult.Failure -> Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = result.error,
                    )
                },
            )
        }

        protected open suspend fun loadFavorites(query: MediaQuery): DomainResult<List<SearchResult>> =
            DomainResult.Success(emptyList())
    }

    private class ReactiveFavoritesRepository(
        initial: Resource<List<SearchResult>>,
        forceInitial: Resource<List<SearchResult>> = initial,
    ) : StubMediaRepository() {
        val resources = MutableStateFlow(initial)
        val forceResources = MutableStateFlow(forceInitial)

        override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> =
            if (query.cachePolicy == CachePolicy.ForceRefresh) forceResources else resources
    }

    private class RecordingFavoritesRepository(
        private val mediaResults: List<SearchResult>,
    ) : StubMediaRepository() {
        val favoriteQueries = mutableListOf<MediaQuery>()

        override suspend fun loadFavorites(query: MediaQuery): DomainResult<List<SearchResult>> {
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
        override suspend fun loadFavorites(query: MediaQuery): DomainResult<List<SearchResult>> =
            DomainResult.Failure(DomainError.ExternalFailure("boom"))
    }

    /**
     * 可换结果、可按 CachePolicy 门闩的收藏仓库（ADR-0054）。
     *
     * - [results] 可在测试中途替换，用来区分「静默重读拿到的新快照」与「旧内容」。
     * - [gateFor] 非空时，只有该策略的读会挂在 [gate] 上——这样能让静默重读（CacheOnly）停住，
     *   而手动刷新（ForceRefresh）照常完成，从而制造出「旧请求晚于新请求返回」的竞态。
     * - [favoriteQueries] 记录每次读的完整查询，供断言 CachePolicy。
     */
    private class SwappableFavoritesRepository(
        var results: List<SearchResult>,
    ) : StubMediaRepository() {
        val favoriteQueries = mutableListOf<MediaQuery>()
        var gate: CompletableDeferred<Unit>? = null
        var gateFor: CachePolicy? = null

        override suspend fun loadFavorites(query: MediaQuery): DomainResult<List<SearchResult>> {
            favoriteQueries += query
            val snapshot = results
            if (gateFor == query.cachePolicy) {
                // request-ownership.md §6：替身须抗取消，否则被取消的旧请求会死在 await 上、
                // 永远走不到代号校验，使本用例即使删掉那道校验也假绿。
                gate?.let { pending -> withContext(NonCancellable) { pending.await() } }
            }
            if (query.favoritePeople) {
                return DomainResult.Success(
                    listOf(
                        SearchResult.Person(
                            PersonSearchItem(
                                ref = PersonRef(query.serverId, PersonId("person-1"), "Bryan Cranston"),
                                name = "Bryan Cranston",
                            ),
                        ),
                    ),
                )
            }
            return DomainResult.Success(snapshot)
        }
    }

    /**
     * 可门闩 / 可失败的收藏仓库：用于 forceRefresh 手动刷新测试（ADR-0043）。
     * - gate 非空时 favorites() 挂起等待，暴露刷新进行中的页级 isRefreshing 中间态。
     * - failNext 为真时下一次 favorites() 返回失败，验证「保留旧结果、仅清刷新态」（ADR-0041 §4.5）。
     * - favoriteCallCount 记录重读实际发生的次数。
     */
    private class GateableFavoritesRepository(
        private val mediaResults: List<SearchResult>,
    ) : StubMediaRepository() {
        var gate: CompletableDeferred<Unit>? = null
        var failNext: Boolean = false
        var favoriteCallCount: Int = 0
            private set

        override suspend fun loadFavorites(query: MediaQuery): DomainResult<List<SearchResult>> {
            favoriteCallCount++
            gate?.await()
            return if (failNext) {
                DomainResult.Failure(DomainError.ExternalFailure("refresh failed"))
            } else {
                DomainResult.Success(mediaResults)
            }
        }
    }

    private class VisibilityFavoritesRepository(
        private val results: List<SearchResult>,
        private val libraries: List<LibrarySummary>,
        private val attribution: Map<MediaId, LibraryId> = emptyMap(),
    ) : StubMediaRepository() {
        val attributionRequests = mutableListOf<MediaRef>()

        override suspend fun loadFavorites(query: MediaQuery): DomainResult<List<SearchResult>> =
            DomainResult.Success(results)

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(libraries)

        override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> {
            attributionRequests += ref
            return DomainResult.Success(attribution[ref.mediaId])
        }
    }

    @Test
    fun hiddenCategoryFilterUsesSingleBatchAttributionCallAndFailsClosed() = runTest {
        val libVisible = LibraryId("lib-visible")
        val libHidden = LibraryId("lib-hidden")
        val subFolder = LibraryId("subfolder-1")
        val libraries = listOf(
            LibrarySummary(libVisible, serverId, "Movies", setOf(MediaType.Movie, MediaType.Series)),
            LibrarySummary(libHidden, serverId, "Anime", setOf(MediaType.Movie, MediaType.Series)),
        )
        val items = listOf(
            SearchResult.Media(MediaItem(MediaRef(serverId, MediaId("m-direct-visible")), "Direct Visible", MediaType.Movie, libraryId = libVisible)),
            SearchResult.Media(MediaItem(MediaRef(serverId, MediaId("m-sub-visible")), "Sub Visible", MediaType.Movie, libraryId = subFolder)),
            SearchResult.Media(MediaItem(MediaRef(serverId, MediaId("m-sub-hidden")), "Sub Hidden", MediaType.Movie, libraryId = subFolder)),
            SearchResult.Media(
                MediaItem(
                    ref = MediaRef(serverId, MediaId("ep-vis-1")),
                    title = "Ep Vis 1",
                    type = MediaType.Episode,
                    libraryId = libVisible, // Episode must still resolve via seriesRef
                    seriesRef = MediaRef(serverId, MediaId("series-vis")),
                ),
            ),
            SearchResult.Media(
                MediaItem(
                    ref = MediaRef(serverId, MediaId("ep-vis-2")),
                    title = "Ep Vis 2",
                    type = MediaType.Episode,
                    libraryId = subFolder,
                    seriesRef = MediaRef(serverId, MediaId("series-vis")),
                ),
            ),
            SearchResult.Media(
                MediaItem(
                    ref = MediaRef(serverId, MediaId("ep-hid")),
                    title = "Ep Hid",
                    type = MediaType.Episode,
                    libraryId = libVisible,
                    seriesRef = MediaRef(serverId, MediaId("series-hid")),
                ),
            ),
            SearchResult.Media(MediaItem(MediaRef(serverId, MediaId("m-null")), "Unresolvable", MediaType.Movie, libraryId = null)),
            SearchResult.Person(PersonSearchItem(PersonRef(serverId, PersonId("p1"), "Actor"), "Actor")),
        )
        val pref = LibraryCategoryPreference(
            entries = listOf(
                LibraryCategoryVisibility(libVisible, visible = true),
                LibraryCategoryVisibility(libHidden, visible = false),
            ),
        )

        val repo = BatchFavoritesRepository(
            results = items,
            libraries = libraries,
            attribution = mapOf(
                MediaId("m-sub-visible") to DomainResult.Success(libVisible),
                MediaId("m-sub-hidden") to DomainResult.Success(libHidden),
                MediaId("series-vis") to DomainResult.Success(libVisible),
                MediaId("series-hid") to DomainResult.Success(libHidden),
                MediaId("m-null") to DomainResult.Success(null),
            ),
        )
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(pref),
            serverId = serverId,
            scope = scope,
            dataChangeBus = TestDataChangeBus(),
        )
        scope.advanceUntilIdle()

        val content = assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(
            listOf("Direct Visible", "Sub Visible", "Ep Vis 1", "Ep Vis 2", "Unresolvable", "Actor"),
            content.rawResults.map {
                when (it) {
                    is SearchResult.Media -> it.item.title
                    is SearchResult.Person -> it.person.name
                }
            },
        )
        assertEquals(0, repo.singleResolveCalls, "Favorites must not call sequential resolveItemLibraryId")
        assertEquals(
            listOf(setOf(MediaId("m-sub-visible"), MediaId("m-sub-hidden"), MediaId("series-vis"), MediaId("series-hid"), MediaId("m-null"))),
            repo.batchResolveCalls,
        )

        // Per-item attribution failure must fail-closed so hidden libraries never leak.
        val failingItemRepo = BatchFavoritesRepository(
            results = items,
            libraries = libraries,
            attribution = mapOf(
                MediaId("m-sub-visible") to DomainResult.Success(libVisible),
                MediaId("m-sub-hidden") to DomainResult.Failure(DomainError.ExternalFailure("item failed")),
                MediaId("series-vis") to DomainResult.Success(libVisible),
                MediaId("series-hid") to DomainResult.Success(libHidden),
                MediaId("m-null") to DomainResult.Success(null),
            ),
        )
        val failingScope = TestScope(StandardTestDispatcher(testScheduler))
        val failingHolder = FavoritesStateHolder(
            mediaRepo = failingItemRepo,
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(pref),
            serverId = serverId,
            scope = failingScope,
            dataChangeBus = TestDataChangeBus(),
        )
        failingScope.advanceUntilIdle()
        val itemError = assertIs<FavoritesTabState.Error>(failingHolder.state.value.currentTabState)
        assertEquals("item failed", itemError.error.message)
        assertEquals(0, failingItemRepo.singleResolveCalls)
        assertEquals(1, failingItemRepo.batchResolveCalls.size)

        // Outer batch failure must also fail-closed.
        val outerFailRepo = BatchFavoritesRepository(
            results = items,
            libraries = libraries,
            outerFailure = DomainError.StorageFailure("storage down"),
        )
        val outerScope = TestScope(StandardTestDispatcher(testScheduler))
        val outerHolder = FavoritesStateHolder(
            mediaRepo = outerFailRepo,
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(pref),
            serverId = serverId,
            scope = outerScope,
            dataChangeBus = TestDataChangeBus(),
        )
        outerScope.advanceUntilIdle()
        val outerError = assertIs<FavoritesTabState.Error>(outerHolder.state.value.currentTabState)
        assertEquals("storage down", outerError.error.message)
        assertEquals(0, outerFailRepo.singleResolveCalls)
        assertEquals(1, outerFailRepo.batchResolveCalls.size)
    }

    private class BatchFavoritesRepository(
        private val results: List<SearchResult>,
        private val libraries: List<LibrarySummary>,
        private val attribution: Map<MediaId, DomainResult<LibraryId?>> = emptyMap(),
        private val outerFailure: DomainError? = null,
    ) : StubMediaRepository() {
        var singleResolveCalls = 0
        val batchResolveCalls = mutableListOf<Set<MediaId>>()

        override suspend fun loadFavorites(query: MediaQuery): DomainResult<List<SearchResult>> =
            DomainResult.Success(results)

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(libraries)

        override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> {
            singleResolveCalls++
            return attribution[ref.mediaId] ?: DomainResult.Success(null)
        }

        override suspend fun resolveItemLibraryIds(
            serverId: ServerId,
            itemIds: Set<MediaId>,
        ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
            batchResolveCalls += itemIds.toSet()
            outerFailure?.let { return DomainResult.Failure(it) }
            return DomainResult.Success(itemIds.associateWith { attribution[it] ?: DomainResult.Success(null) })
        }
    }

    /**
     * P5p.7（缺陷 3）：按 CachePolicy 分流的库列表仓库。联网策略（Default/ForceRefresh）返回
     * NetworkFailure（模拟离线——库列表刷新必然失败），CacheOnly 返回传入结果（模拟登录时已
     * 缓存的库清单）。收藏结果经 [resources] 发射，模拟离线下本地 SQL 订阅照常送出本地收藏。
     */
    private class PolicyAwareLibraryRepository(
        private val cacheOnlyLibraries: DomainResult<List<LibrarySummary>>,
        private val networkedLibraries: DomainResult<List<LibrarySummary>> =
            DomainResult.Failure(DomainError.NetworkFailure("offline")),
        initial: Resource<List<SearchResult>>,
    ) : StubMediaRepository() {
        val resources = MutableStateFlow(initial)
        val libraryQueries = mutableListOf<LibraryQuery>()

        override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> = resources

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> {
            libraryQueries += query
            return if (query.cachePolicy == CachePolicy.CacheOnly) cacheOnlyLibraries else networkedLibraries
        }
    }

    private class RecordingCategoryPreferenceRepository(
        private val preference: LibraryCategoryPreference = LibraryCategoryPreference.Empty,
    ) : LibraryCategoryPreferenceRepository {
        var failNext = false

        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            if (failNext) {
                failNext = false
                DomainResult.Failure(DomainError.ExternalFailure("preference failed"))
            } else {
                DomainResult.Success(preference)
            }

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> = DomainResult.Success(Unit)
    }

    private class TestDataChangeBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 1)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}

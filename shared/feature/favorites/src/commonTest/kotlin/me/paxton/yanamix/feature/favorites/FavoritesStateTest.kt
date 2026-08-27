package me.paxton.yanamix.feature.favorites

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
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
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility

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
        assertEquals("boom", error.message)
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

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cachedContentRefreshedSilentlyReplacesResultsWithoutLoadingOrNetwork() = runTest {
        // ADR-0054 Decision 3：媒体收藏成为「缓存 + 永远重新校验」端点后，后台刷新落库会广播
        // CachedContentRefreshed(Favorites)。本页收到即以 CacheOnly 静默重读——这正是主诉后半句
        // 「刷新完成后更新页面」。断言四点：① 结果换成新快照；② 状态**始终停在 Content**
        // （不回 Loading、isRefreshing 仍为 false）；③ 重读走的是 CacheOnly（零网络）；
        // ④ 用户当前的筛选选择被保留。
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
        val filter = FavoritesFilterState(playback = FavoritesPlaybackFilter.Watched)
        holder.updateFilter(filter)
        scope.advanceUntilIdle()

        repo.results = listOf(
            SearchResult.Media(
                MediaItem(
                    ref = MediaRef(serverId, MediaId("refreshed")),
                    title = "Refreshed Favorite",
                    type = MediaType.Movie,
                ),
            ),
        )
        bus.emit(DataChangeEvent.CachedContentRefreshed(serverId, CachedContentKind.Favorites))
        scope.advanceUntilIdle()

        val content = assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(listOf("Refreshed Favorite"), content.rawResults.mapTitle())
        assertFalse(holder.state.value.isRefreshing, "静默重读不得点亮刷新指示")
        assertEquals(filter, content.filter, "静默重读必须保留用户当前的筛选选择")
        assertEquals<CachePolicy>(CachePolicy.CacheOnly, repo.favoriteQueries.last().cachePolicy, "静默重读必须零网络")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cachedRefreshIgnoresAnotherUserButAcceptsLegacyNullUserId() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = SwappableFavoritesRepository(sampleMediaResults())
        val bus = TestDataChangeBus()
        val holder = FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = scope,
            dataChangeBus = bus,
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
            currentUserId = UserId("user-1"),
        )
        scope.advanceUntilIdle()
        val before = repo.favoriteQueries.size

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverId, CachedContentKind.Favorites, UserId("user-2")))
        scope.advanceUntilIdle()
        assertEquals(before, repo.favoriteQueries.size)

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverId, CachedContentKind.Favorites))
        scope.advanceUntilIdle()
        assertTrue(repo.favoriteQueries.size > before)
        assertEquals(CachePolicy.CacheOnly, repo.favoriteQueries.last().cachePolicy)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun actorsTabIgnoresMediaFavoritesEventsBecauseTheyAreADifferentCacheIdentity() = runTest {
        // ADR-0059：演员收藏现在也有缓存，但它与媒体收藏是**两个不同的缓存身份**——不同的键
        // （favoritesCacheKey 编了 favoritePeople）、不同的表（CachedPersonList vs
        // CachedMediaItem + CachedQueryResult）。所以 Favorites 事件到达时演员标签仍不该重读：
        // 那会去读另一张表，白读一次。
        // 本例取代旧的 actorsTabIgnoresCacheRefreshEventsBecauseItIsNotCached——行为相同、理由已变。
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
        holder.selectTab(FavoritesTab.Actors)
        scope.advanceUntilIdle()
        val callsBefore = repo.favoriteQueries.size

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverId, CachedContentKind.Favorites))
        scope.advanceUntilIdle()

        assertEquals(callsBefore, repo.favoriteQueries.size, "演员标签不该响应媒体收藏的刷新事件")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun actorsTabSilentlyRereadsOnFavoritePeopleRefreshBecauseItIsNowCached() = runTest {
        // ADR-0059 §5：演员收藏入缓存后，它的后台刷新广播 CachedContentRefreshed(FavoritePeople)。
        // 演员标签收到即以 CacheOnly 静默重读——「加载后更新」这后半句对该页签也成立。
        // 断言三点：① 真的重读了；② 走的是 CacheOnly（零网络）；③ 查询仍带 favoritePeople。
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
        holder.selectTab(FavoritesTab.Actors)
        scope.advanceUntilIdle()
        val callsBefore = repo.favoriteQueries.size

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverId, CachedContentKind.FavoritePeople))
        scope.advanceUntilIdle()

        assertTrue(repo.favoriteQueries.size > callsBefore, "演员标签必须响应 FavoritePeople 刷新事件")
        val lastQuery = repo.favoriteQueries.last()
        assertEquals<CachePolicy>(CachePolicy.CacheOnly, lastQuery.cachePolicy, "静默重读必须零网络")
        assertTrue(lastQuery.favoritePeople, "重读的必须还是演员路径")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun otherCachedKindsDoNotTriggerAFavoritesReread() = runTest {
        // kind 判定必须精确：媒体库页那几类（browse/latest/watchHistory）的刷新与收藏页无关。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = SwappableFavoritesRepository(sampleMediaResults())
        val bus = TestDataChangeBus()
        FavoritesStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            scope = scope,
            dataChangeBus = bus,
            categoryPreferenceRepo = RecordingCategoryPreferenceRepository(),
        )
        scope.advanceUntilIdle()
        val callsBefore = repo.favoriteQueries.size

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverId, CachedContentKind.Browse))
        bus.emit(DataChangeEvent.CachedContentRefreshed(ServerId("other-server"), CachedContentKind.Favorites))
        scope.advanceUntilIdle()

        assertEquals(callsBefore, repo.favoriteQueries.size)
    }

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

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededSilentRereadDoesNotOverwriteANewerIntent() = runTest {
        // request-ownership.md §3（本轮为 FavoritesStateHolder 补齐）：静默重读不是新意图，
        // 若期间手动刷新接管，它拿的是网络新值，本次静默结果就是旧的、不得覆盖。
        // 装置：让静默重读的那次读挂在闸门上，期间 forceRefresh 提交新内容，再放闸。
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

        val gate = CompletableDeferred<Unit>()
        repo.gateFor = CachePolicy.CacheOnly
        repo.gate = gate
        repo.results = listOf(named("stale-from-cache"))
        bus.emit(DataChangeEvent.CachedContentRefreshed(serverId, CachedContentKind.Favorites))
        scope.advanceUntilIdle()

        repo.gateFor = null
        repo.results = listOf(named("fresh-from-network"))
        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals(
            listOf("fresh-from-network"),
            assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState).rawResults.mapTitle(),
        )

        gate.complete(Unit)
        scope.advanceUntilIdle()

        assertEquals(
            listOf("fresh-from-network"),
            assertIs<FavoritesTabState.Content>(holder.state.value.currentTabState).rawResults.mapTitle(),
            "被取代的静默重读不得把页面推回旧内容",
        )
    }

    // endregion

    private fun named(title: String): SearchResult = SearchResult.Media(
        MediaItem(
            ref = MediaRef(serverId, MediaId(title)),
            title = title,
            type = MediaType.Movie,
        ),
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

        override suspend fun favorites(query: MediaQuery): DomainResult<List<SearchResult>> {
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

        override suspend fun favorites(query: MediaQuery): DomainResult<List<SearchResult>> {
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

        override suspend fun favorites(query: MediaQuery): DomainResult<List<SearchResult>> =
            DomainResult.Success(results)

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(libraries)

        override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> {
            attributionRequests += ref
            return DomainResult.Success(attribution[ref.mediaId])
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

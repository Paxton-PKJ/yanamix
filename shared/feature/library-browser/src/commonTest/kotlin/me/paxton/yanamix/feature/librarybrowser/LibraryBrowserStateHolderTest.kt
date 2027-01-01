package me.paxton.yanamix.feature.librarybrowser

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreId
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
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import me.paxton.yanamix.ui.foundation.component.MediaPlaybackFilter

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryBrowserStateHolderTest {
    @Test
    fun resourceTransformConstraintViolationIsValidationAndNotRetryable() = runTest {
        val source = MutableStateFlow(
            Resource(
                value = listOf(1),
                origin = Resource.Origin.Cache,
                lastLoadedAt = Instant.fromEpochMilliseconds(1_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )

        val result = source.mapResourceValue<List<Int>, List<String>> {
            throw IllegalArgumentException("invalid cached payload")
        }.first()

        assertIs<DomainError.Validation>(result.lastFailure)
    }

    @Test
    fun applyBrowserFilterReturnsSameInstanceOnDefaultFilterAndMatchesActiveFilters() {
        val sciFi = MediaItem(
            ref = MediaRef(serverId, MediaId("sci-fi")),
            title = "Dune",
            type = MediaType.Movie,
            productionYear = 2024,
            genres = listOf("Sci-Fi"),
            tags = listOf("IMAX"),
            contentRating = "PG-13",
            watchedState = WatchedState(
                serverId = serverId,
                userId = UserId("user-1"),
                mediaId = MediaId("sci-fi"),
                status = WatchStatus.Watched,
            ),
        )
        val drama = MediaItem(
            ref = MediaRef(serverId, MediaId("drama")),
            title = "Breaking Bad",
            type = MediaType.Series,
            productionYear = 2008,
            genres = listOf("Crime", "Drama"),
            tags = listOf("Award"),
            contentRating = "TV-MA",
            watchedState = WatchedState(
                serverId = serverId,
                userId = UserId("user-1"),
                mediaId = MediaId("drama"),
                status = WatchStatus.InProgress,
            ),
        )
        val items = listOf(sciFi, drama)

        val unfiltered = items.applyBrowserFilter(MediaItemFilterState())
        assertSame(items, unfiltered)

        val filtered = items.applyBrowserFilter(
            MediaItemFilterState(
                selectedGenres = setOf("Crime"),
                selectedTags = setOf("Award"),
                selectedYears = setOf(2008),
                selectedRatings = setOf("TV-MA"),
                playback = MediaPlaybackFilter.InProgress,
            ),
        )
        assertEquals(listOf(drama), filtered)
    }

    @Test
    fun neverLoadedAndLoadedEmptyAllProduceDifferentUi() = runTest {
        val repository = FakeMediaRepository(
            defaultGenres = resource(value = emptyList(), loadedAt = 1_000L),
            defaultBrowse = itemResource(value = null, isRevalidating = true),
        )
        val holder = holder(repository)
        runCurrent()

        val neverLoaded = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(LibraryBrowserTab.All, neverLoaded.loadingTab)
        assertEquals(null, neverLoaded.allItems)

        repository.defaultBrowse.value = itemResource(value = emptyList(), loadedAt = 1_000L)
        runCurrent()

        val loadedEmpty = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(null, loadedEmpty.loadingTab)
        assertEquals(emptyList(), loadedEmpty.allItems)
    }

    @Test
    fun allDatabaseEmissionUpdatesContentWithoutSettingUserRefreshing() = runTest {
        val cached = item("cached", "Cached")
        val refreshed = item("refreshed", "Refreshed")
        val repository = FakeMediaRepository(
            defaultGenres = resource(value = emptyList(), loadedAt = 1_000L),
            defaultBrowse = itemResource(value = listOf(cached), loadedAt = 1_000L, isRevalidating = true),
        )
        val holder = holder(repository)
        runCurrent()

        val revalidating = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(listOf(cached), revalidating.allItems)
        assertFalse(revalidating.isRefreshing)

        repository.defaultBrowse.value = itemResource(value = listOf(refreshed), loadedAt = 2_000L)
        runCurrent()

        val completed = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(listOf(refreshed), completed.allItems)
        assertFalse(completed.isRefreshing)
    }

    @Test
    fun allRevalidationFailureKeepsContentVisible() = runTest {
        val cached = item("cached", "Cached")
        val repository = FakeMediaRepository(
            defaultGenres = resource(value = emptyList(), loadedAt = 1_000L),
            defaultBrowse = itemResource(value = listOf(cached), loadedAt = 1_000L, isRevalidating = true),
        )
        val holder = holder(repository)
        runCurrent()

        repository.defaultBrowse.value = itemResource(
            value = listOf(cached),
            loadedAt = 1_000L,
            failure = DomainError.ExternalFailure("offline"),
        )
        runCurrent()

        val failed = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(listOf(cached), failed.allItems)
        assertFalse(failed.isRefreshing)
    }

    @Test
    fun manualAllRefreshOwnsUiRefreshingUntilForceFlowTerminates() = runTest {
        val cached = item("cached", "Cached")
        val refreshed = item("refreshed", "Refreshed")
        val repository = FakeMediaRepository(
            defaultGenres = resource(value = emptyList(), loadedAt = 1_000L),
            defaultBrowse = itemResource(value = listOf(cached), loadedAt = 1_000L),
            forceBrowse = itemResource(value = listOf(cached), loadedAt = 1_000L, isRevalidating = true),
        )
        val holder = holder(repository)
        runCurrent()

        holder.forceRefresh()
        runCurrent()

        val refreshing = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertTrue(refreshing.isRefreshing)
        assertEquals(CachePolicy.ForceRefresh, repository.observedBrowsePolicies.last())

        repository.forceBrowse.value = itemResource(value = listOf(refreshed), loadedAt = 2_000L)
        runCurrent()

        val completed = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(listOf(refreshed), completed.allItems)
        assertFalse(completed.isRefreshing)
    }

    @Test
    fun continueWatchingAndFavoritesUseTheirDedicatedReactiveMethods() = runTest {
        val repository = FakeMediaRepository(
            defaultGenres = resource(value = emptyList(), loadedAt = 1_000L),
            defaultBrowse = itemResource(value = emptyList(), loadedAt = 1_000L),
        )
        val holder = holder(repository)
        runCurrent()

        holder.selectTab(LibraryBrowserTab.ContinueWatching)
        runCurrent()
        holder.selectTab(LibraryBrowserTab.Favorites)
        runCurrent()

        assertEquals(1, repository.observedWatchHistoryPolicies.size)
        assertEquals(1, repository.observedFavoritesPolicies.size)
    }

    @Test
    fun neverLoadedAndLoadedEmptyGenresProduceDifferentUi() = runTest {
        val repository = FakeMediaRepository(
            defaultGenres = resource(value = null, isRevalidating = true),
        )
        val holder = holder(repository)
        runCurrent()

        holder.selectTab(LibraryBrowserTab.Genres)
        runCurrent()

        val neverLoaded = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(LibraryBrowserTab.Genres, neverLoaded.loadingTab)
        assertEquals(null, neverLoaded.genres)

        repository.defaultGenres.value = resource(value = emptyList(), loadedAt = 1_000L)
        runCurrent()

        val loadedEmpty = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(null, loadedEmpty.loadingTab)
        assertEquals(emptyList(), loadedEmpty.genres)
    }

    @Test
    fun backgroundGenreRevalidationUpdatesContentWithoutSettingUserRefreshing() = runTest {
        val cached = genre("genre-1", "Cached")
        val refreshed = genre("genre-2", "Refreshed")
        val repository = FakeMediaRepository(
            defaultGenres = resource(value = listOf(cached), loadedAt = 1_000L, isRevalidating = true),
        )
        val holder = holder(repository)
        runCurrent()

        holder.selectTab(LibraryBrowserTab.Genres)
        runCurrent()

        val revalidating = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(listOf(cached), revalidating.genres)
        assertFalse(revalidating.isRefreshing)

        repository.defaultGenres.value = resource(value = listOf(refreshed), loadedAt = 2_000L)
        runCurrent()

        val completed = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(listOf(refreshed), completed.genres)
        assertFalse(completed.isRefreshing)
    }

    @Test
    fun genreRevalidationFailureKeepsContentVisible() = runTest {
        val cached = genre("genre-1", "Cached")
        val repository = FakeMediaRepository(
            defaultGenres = resource(value = listOf(cached), loadedAt = 1_000L, isRevalidating = true),
        )
        val holder = holder(repository)
        runCurrent()
        holder.selectTab(LibraryBrowserTab.Genres)
        runCurrent()

        repository.defaultGenres.value = resource(
            value = listOf(cached),
            loadedAt = 1_000L,
            failure = DomainError.ExternalFailure("offline"),
        )
        runCurrent()

        val failed = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(listOf(cached), failed.genres)
        assertFalse(failed.isRefreshing)
    }

    @Test
    fun manualGenreRefreshOwnsUiRefreshingUntilTerminalResource() = runTest {
        val cached = genre("genre-1", "Cached")
        val refreshed = genre("genre-2", "Refreshed")
        val repository = FakeMediaRepository(
            defaultGenres = resource(value = listOf(cached), loadedAt = 1_000L),
            forceGenres = resource(value = listOf(cached), loadedAt = 1_000L, isRevalidating = true),
        )
        val holder = holder(repository)
        runCurrent()
        holder.selectTab(LibraryBrowserTab.Genres)
        runCurrent()

        holder.forceRefresh()
        runCurrent()

        val refreshing = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertTrue(refreshing.isRefreshing)
        assertEquals(listOf(cached), refreshing.genres)

        repository.forceGenres.value = resource(value = listOf(refreshed), loadedAt = 2_000L)
        runCurrent()

        val completed = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertFalse(completed.isRefreshing)
        assertEquals(listOf(refreshed), completed.genres)
    }

    @Test
    fun lateAllLoadCannotReplaceSelectedGenres() = runTest {
        val browseGate = CompletableDeferred<DomainResult<List<MediaItem>>>()
        val cached = genre("genre-1", "Cached")
        val repository = FakeMediaRepository(
            defaultGenres = resource(value = listOf(cached), loadedAt = 1_000L),
            browseGate = browseGate,
        )
        val holder = holder(repository)
        runCurrent()

        holder.selectTab(LibraryBrowserTab.Genres)
        runCurrent()
        assertEquals(
            LibraryBrowserTab.Genres,
            assertIs<LibraryBrowserUiState.Content>(holder.state.value).content.selectedTab,
        )

        browseGate.complete(DomainResult.Success(emptyList()))
        runCurrent()

        val final = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(LibraryBrowserTab.Genres, final.selectedTab)
        assertEquals(listOf(cached), final.genres)
    }

    @Test
    fun genresErrorRecoversFromLaterResourceEmission() = runTest {
        val repository = FakeMediaRepository(
            defaultGenres = resource(
                value = null,
                failure = DomainError.ExternalFailure("offline"),
            ),
        )
        val holder = holder(repository)
        runCurrent()
        holder.selectTab(LibraryBrowserTab.Genres)
        runCurrent()
        assertIs<LibraryBrowserUiState.Error>(holder.state.value)

        val recovered = genre("genre-1", "Recovered")
        repository.defaultGenres.value = resource(value = listOf(recovered), loadedAt = 2_000L)
        runCurrent()

        val content = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(LibraryBrowserTab.Genres, content.selectedTab)
        assertEquals(listOf(recovered), content.genres)
    }

    @Test
    fun genresRetryUsesForceRefreshFlow() = runTest {
        val repository = FakeMediaRepository(
            defaultGenres = resource(
                value = null,
                failure = DomainError.ExternalFailure("offline"),
            ),
        )
        val holder = holder(repository)
        runCurrent()
        holder.selectTab(LibraryBrowserTab.Genres)
        runCurrent()

        holder.retry()
        runCurrent()

        assertEquals(CachePolicy.ForceRefresh, repository.observedGenrePolicies.last())
    }

    @Test
    fun switchingTabsDuringGenreRefreshClearsUserRefreshing() = runTest {
        val cached = genre("genre-1", "Cached")
        val repository = FakeMediaRepository(
            defaultGenres = resource(value = listOf(cached), loadedAt = 1_000L),
            forceGenres = resource(value = listOf(cached), loadedAt = 1_000L, isRevalidating = true),
        )
        val holder = holder(repository)
        runCurrent()
        holder.selectTab(LibraryBrowserTab.Genres)
        runCurrent()
        holder.forceRefresh()
        runCurrent()
        assertTrue(assertIs<LibraryBrowserUiState.Content>(holder.state.value).content.isRefreshing)

        holder.selectTab(LibraryBrowserTab.All)
        runCurrent()

        val all = assertIs<LibraryBrowserUiState.Content>(holder.state.value).content
        assertEquals(LibraryBrowserTab.All, all.selectedTab)
        assertFalse(all.isRefreshing)
    }

    private fun kotlinx.coroutines.test.TestScope.holder(repository: MediaRepository) =
        LibraryBrowserStateHolder(
            mediaRepo = repository,
            serverId = serverId,
            libraryId = libraryId,
            libraryName = "Library",
            scope = backgroundScope,
        )

    private class FakeMediaRepository(
        defaultGenres: Resource<List<Genre>>,
        forceGenres: Resource<List<Genre>> = defaultGenres,
        defaultBrowse: Resource<List<MediaItem>> = itemResource(value = emptyList(), loadedAt = 1_000L),
        forceBrowse: Resource<List<MediaItem>> = defaultBrowse,
        private val browseGate: CompletableDeferred<DomainResult<List<MediaItem>>>? = null,
    ) : MediaRepository {
        val defaultGenres = MutableStateFlow(defaultGenres)
        val forceGenres = MutableStateFlow(forceGenres)
        val defaultBrowse = MutableStateFlow(defaultBrowse)
        val forceBrowse = MutableStateFlow(forceBrowse)
        val observedGenrePolicies = mutableListOf<CachePolicy>()
        val observedBrowsePolicies = mutableListOf<CachePolicy>()
        val observedWatchHistoryPolicies = mutableListOf<CachePolicy>()
        val observedFavoritesPolicies = mutableListOf<CachePolicy>()

        override fun observeGenres(query: GenreQuery): Flow<Resource<List<Genre>>> {
            observedGenrePolicies += query.cachePolicy
            return if (query.cachePolicy == CachePolicy.ForceRefresh) forceGenres else defaultGenres
        }

        override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> {
            observedBrowsePolicies += query.cachePolicy
            return browseGate?.let { gate ->
                flow {
                    emit(
                        when (val result = gate.await()) {
                            is DomainResult.Success -> itemResource(result.value, loadedAt = 1_000L)
                            is DomainResult.Failure -> itemResource(value = null, failure = result.error)
                        },
                    )
                }
            } ?: if (query.cachePolicy == CachePolicy.ForceRefresh) forceBrowse else defaultBrowse
        }

        override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> {
            observedWatchHistoryPolicies += query.cachePolicy
            return defaultBrowse
        }

        override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> {
            observedFavoritesPolicies += query.cachePolicy
            return defaultBrowse.map { resource ->
                Resource(
                    value = resource.value?.map(SearchResult::Media),
                    origin = resource.origin,
                    lastLoadedAt = resource.lastLoadedAt,
                    isRevalidating = resource.isRevalidating,
                    lastFailure = resource.lastFailure,
                )
            }
        }

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(emptyList())

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
            error("Genres must use observeGenres after P2a migration")

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("not needed")

        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("not needed")

        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> =
            DomainResult.Success(PersonDetail(ref, ref.name))

        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
            error("not needed")
    }

    private companion object {
        val serverId = ServerId("server-1")
        val libraryId = LibraryId("library-1")

        fun genre(id: String, name: String) = Genre(
            id = GenreId(id),
            serverId = serverId,
            libraryId = libraryId,
            name = name,
        )

        fun item(id: String, title: String) = MediaItem(
            ref = MediaRef(serverId, MediaId(id)),
            title = title,
            type = MediaType.Movie,
            isFavorite = true,
        )

        fun resource(
            value: List<Genre>?,
            loadedAt: Long? = null,
            isRevalidating: Boolean = false,
            failure: DomainError? = null,
        ) = Resource(
            value = value,
            origin = if (value == null) Resource.Origin.None else Resource.Origin.Cache,
            lastLoadedAt = loadedAt?.let(Instant::fromEpochMilliseconds),
            isRevalidating = isRevalidating,
            lastFailure = failure,
        )

        fun itemResource(
            value: List<MediaItem>?,
            loadedAt: Long? = null,
            isRevalidating: Boolean = false,
            failure: DomainError? = null,
        ) = Resource(
            value = value,
            origin = if (value == null) Resource.Origin.None else Resource.Origin.Cache,
            lastLoadedAt = loadedAt?.let(Instant::fromEpochMilliseconds),
            isRevalidating = isRevalidating,
            lastFailure = failure,
        )
    }
}

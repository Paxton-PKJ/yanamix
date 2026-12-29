package me.paxton.yanamix.feature.librarybrowser

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreId
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.GenreRef
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState

class MediaListStateHolderTest {
    @Test
    fun neverLoadedAndLoadedEmptyProduceDifferentUi() = runTest {
        val repository = ReactiveBrowseRepository()
        repository.resources.tryEmit(
            Resource(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = true,
                lastFailure = null,
            ),
        )
        val holder = holder(repository)

        runCurrent()

        assertIs<MediaListUiState.Loading>(holder.state.value)

        repository.resources.emit(
            Resource(
                value = emptyList(),
                origin = Resource.Origin.Cache,
                lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
        runCurrent()

        val content = assertIs<MediaListUiState.Content>(holder.state.value)
        assertEquals(emptyList(), content.items)
    }

    @Test
    fun databaseEmissionUpdatesVisibleItems() = runTest {
        val repository = ReactiveBrowseRepository()
        val cached = item("cached", "Cached")
        repository.resources.tryEmit(resource(value = listOf(cached)))
        val holder = holder(repository)
        runCurrent()
        assertEquals(listOf(cached), assertIs<MediaListUiState.Content>(holder.state.value).items)

        val updated = item("updated", "Updated")
        repository.resources.emit(resource(value = listOf(updated)))
        runCurrent()

        assertEquals(listOf(updated), assertIs<MediaListUiState.Content>(holder.state.value).items)
    }

    @Test
    fun contentSurvivesRevalidationFailure() = runTest {
        val repository = ReactiveBrowseRepository()
        val cached = item("cached", "Cached")
        repository.resources.tryEmit(resource(value = listOf(cached), isRevalidating = true))
        val holder = holder(repository)
        runCurrent()

        repository.resources.emit(
            resource(
                value = listOf(cached),
                lastFailure = DomainError.ExternalFailure("offline"),
            ),
        )
        runCurrent()

        val content = assertIs<MediaListUiState.Content>(holder.state.value)
        assertEquals(listOf(cached), content.items)
        assertEquals(false, content.isRefreshing)
    }

    @Test
    fun backgroundRevalidationDoesNotSetUserRefreshing() = runTest {
        val repository = ReactiveBrowseRepository()
        repository.resources.tryEmit(
            resource(
                value = listOf(item("cached", "Cached")),
                isRevalidating = true,
            ),
        )
        val holder = holder(repository)

        runCurrent()

        val content = assertIs<MediaListUiState.Content>(holder.state.value)
        assertEquals(false, content.isRefreshing)
    }

    @Test
    fun manualRefreshKeepsViewPreferencesUntilForceFlowTerminates() = runTest {
        val repository = ReactiveBrowseRepository()
        repository.resources.tryEmit(resource(value = listOf(item("cached", "Cached"))))
        repository.forceResources.tryEmit(
            resource(value = listOf(item("cached", "Cached")), isRevalidating = true),
        )
        val holder = holder(repository)
        runCurrent()
        val filter = MediaItemFilterState(selectedGenres = setOf("Drama"))
        holder.updateDisplayStyle(MediaCardDisplayStyle.List)
        holder.updateFilter(filter)

        holder.forceRefresh()
        runCurrent()

        val refreshing = assertIs<MediaListUiState.Content>(holder.state.value)
        assertTrue(refreshing.isRefreshing)
        assertEquals(MediaCardDisplayStyle.List, refreshing.displayStyle)
        assertEquals(filter, refreshing.filter)
        assertEquals(CachePolicy.ForceRefresh, repository.observedPolicies.last())

        val updated = item("updated", "Updated")
        repository.forceResources.emit(resource(value = listOf(updated)))
        runCurrent()

        val completed = assertIs<MediaListUiState.Content>(holder.state.value)
        assertEquals(listOf(updated), completed.items)
        assertEquals(false, completed.isRefreshing)
        assertEquals(MediaCardDisplayStyle.List, completed.displayStyle)
        assertEquals(filter, completed.filter)
    }

    private fun item(id: String, title: String) = MediaItem(
        ref = MediaRef(ServerId("server-1"), MediaId(id)),
        title = title,
        type = MediaType.Movie,
        isFavorite = true,
    )

    private fun resource(
        value: List<MediaItem>?,
        isRevalidating: Boolean = false,
        lastFailure: DomainError? = null,
    ) = Resource(
        value = value,
        origin = if (value == null) Resource.Origin.None else Resource.Origin.Cache,
        lastLoadedAt = value?.let { kotlin.time.Instant.fromEpochMilliseconds(1_000L) },
        isRevalidating = isRevalidating,
        lastFailure = lastFailure,
    )

    private fun kotlinx.coroutines.test.TestScope.holder(repository: MediaRepository) =
        MediaListStateHolder(
            mediaRepo = repository,
            serverId = ServerId("server-1"),
            libraryId = LibraryId("library-1"),
            title = "Action",
            filter = MediaListFilter.Genre(
                GenreRef(ServerId("server-1"), GenreId("genre-1"), "Action"),
            ),
            scope = backgroundScope,
        )

    private class ReactiveBrowseRepository : MediaRepository {
        val resources = MutableSharedFlow<Resource<List<MediaItem>>>(replay = 1)
        val forceResources = MutableSharedFlow<Resource<List<MediaItem>>>(replay = 1)
        val observedPolicies = mutableListOf<CachePolicy>()

        override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> {
            observedPolicies += query.cachePolicy
            return if (query.cachePolicy == CachePolicy.ForceRefresh) forceResources else resources
        }

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = unsupported()
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = unsupported()
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = unsupported()
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = unsupported()
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = unsupported()
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = unsupported()

        private fun <T> unsupported(): DomainResult<T> =
            DomainResult.Failure(DomainError.Unsupported("Not used by this test"))
    }
}

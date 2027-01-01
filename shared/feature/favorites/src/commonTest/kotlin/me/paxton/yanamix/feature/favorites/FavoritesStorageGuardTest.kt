package me.paxton.yanamix.feature.favorites

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle

@OptIn(ExperimentalCoroutinesApi::class)
class FavoritesStorageGuardTest {

    private val serverId = ServerId("server-1")

    private data class FailFastScope(
        val scope: CoroutineScope,
        val uncaught: MutableList<Throwable>,
    )

    private fun TestScope.failFastHolderScope(): FailFastScope {
        val job = SupervisorJob()
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, failure ->
            if (failure !is CancellationException) {
                job.cancel(CancellationException("Holder failed", failure))
                uncaught += failure
            }
        }
        return FailFastScope(
            scope = CoroutineScope(StandardTestDispatcher(testScheduler) + job + handler),
            uncaught = uncaught,
        )
    }

    @Test
    fun readSettingFailureFallsBackToPosterGridDoesNotWriteBackAndKeepsScopeActive() = runTest {
        val failFast = failFastHolderScope()
        val readErrors = mutableListOf<Pair<String, Throwable>>()
        val writeErrors = mutableListOf<Pair<String, Throwable>>()
        var writeCount = 0

        val holder = FavoritesStateHolder(
            mediaRepo = StubFavoritesMediaRepository(serverId),
            serverId = serverId,
            scope = failFast.scope,
            dataChangeBus = EmptyDataChangeBus(),
            categoryPreferenceRepo = EmptyCategoryPreferenceRepo(),
            readSetting = { throw IllegalArgumentException("corrupt /tmp/settings.properties") },
            writeSetting = { _, _ -> writeCount++ },
            onSettingsReadFailure = { op, error -> readErrors += op to error },
            onSettingsWriteFailure = { op, error -> writeErrors += op to error },
        )

        advanceUntilIdle()

        val expectedTabs = FavoritesTab.entries.filter { it.supportsDisplayStyle }
        expectedTabs.forEach { tab ->
            assertEquals(MediaCardDisplayStyle.PosterGrid, holder.state.value.displayStyles[tab])
        }
        assertEquals(expectedTabs.map { "readFavoritesDisplayStyle:${it.name}" }, readErrors.map { it.first })
        assertTrue(writeErrors.isEmpty())
        assertEquals(0, writeCount)
        assertTrue(failFast.uncaught.isEmpty())
        assertTrue(failFast.scope.isActive)

        // Subsequent tab switch and refresh still execute on the active scope.
        holder.selectTab(FavoritesTab.Series)
        advanceUntilIdle()
        assertIs<FavoritesTabState.Content>(holder.state.value.tabStates[FavoritesTab.Series])
        holder.forceRefresh()
        advanceUntilIdle()
        assertIs<FavoritesTabState.Content>(holder.state.value.tabStates[FavoritesTab.Series])
        failFast.scope.cancel()
    }

    @Test
    fun writeSettingFailureUpdatesUiReportsErrorAndKeepsScopeActive() = runTest {
        val failFast = failFastHolderScope()
        val writeErrors = mutableListOf<Pair<String, Throwable>>()

        val holder = FavoritesStateHolder(
            mediaRepo = StubFavoritesMediaRepository(serverId),
            serverId = serverId,
            scope = failFast.scope,
            dataChangeBus = EmptyDataChangeBus(),
            categoryPreferenceRepo = EmptyCategoryPreferenceRepo(),
            readSetting = { null },
            writeSetting = { _, _ -> throw IllegalStateException("read-only /tmp/settings.properties") },
            onSettingsWriteFailure = { op, error -> writeErrors += op to error },
        )

        advanceUntilIdle()

        holder.updateDisplayStyle(MediaCardDisplayStyle.BackdropCards)
        advanceUntilIdle()

        assertEquals(
            MediaCardDisplayStyle.BackdropCards,
            holder.state.value.displayStyles[FavoritesTab.Movies],
        )
        assertEquals(listOf("writeFavoritesDisplayStyle:Movies"), writeErrors.map { it.first })
        assertTrue(failFast.uncaught.isEmpty())
        assertTrue(failFast.scope.isActive)

        // Subsequent tab switch still runs on the active scope.
        holder.selectTab(FavoritesTab.Series)
        advanceUntilIdle()
        assertIs<FavoritesTabState.Content>(holder.state.value.tabStates[FavoritesTab.Series])
        failFast.scope.cancel()
    }

    @Test
    fun cancellationExceptionPropagatesWithoutReportingStorageFailure() = runTest {
        val failFast = failFastHolderScope()
        val readErrors = mutableListOf<Pair<String, Throwable>>()
        val writeErrors = mutableListOf<Pair<String, Throwable>>()

        val holder = FavoritesStateHolder(
            mediaRepo = StubFavoritesMediaRepository(serverId),
            serverId = serverId,
            scope = failFast.scope,
            dataChangeBus = EmptyDataChangeBus(),
            categoryPreferenceRepo = EmptyCategoryPreferenceRepo(),
            readSetting = { throw CancellationException("read cancelled") },
            writeSetting = { _, _ -> throw CancellationException("write cancelled") },
            onSettingsReadFailure = { op, error -> readErrors += op to error },
            onSettingsWriteFailure = { op, error -> writeErrors += op to error },
        )

        advanceUntilIdle()
        holder.updateDisplayStyle(MediaCardDisplayStyle.BackdropCards)
        advanceUntilIdle()

        assertTrue(readErrors.isEmpty())
        assertTrue(writeErrors.isEmpty())
        assertTrue(failFast.uncaught.isEmpty())
        assertTrue(failFast.scope.isActive)
        failFast.scope.cancel()
    }

    private class StubFavoritesMediaRepository(
        private val serverId: ServerId,
    ) : MediaRepository {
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

        override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> = flowOf(
            Resource(
                value = listOf(
                    SearchResult.Media(
                        MediaItem(
                            ref = MediaRef(serverId, MediaId("fav-1")),
                            title = "Favorite Item",
                            type = MediaType.Movie,
                        ),
                    ),
                ),
                origin = Resource.Origin.Server,
                lastLoadedAt = Instant.fromEpochMilliseconds(1_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
    }

    private class EmptyCategoryPreferenceRepo : LibraryCategoryPreferenceRepository {
        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(LibraryCategoryPreference.Empty)

        override suspend fun set(serverId: ServerId, preference: LibraryCategoryPreference): DomainResult<Unit> =
            DomainResult.Success(Unit)
    }

    private class EmptyDataChangeBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 1)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}

package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.sync.FailedOperationsStore
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationRecord
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.EpisodeSummary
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
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource

@OptIn(ExperimentalCoroutinesApi::class)
class DetailsUserDataMutatorTest {
    private val serverId = ServerId("srv-1")
    private val seriesRef = MediaRef(serverId, MediaId("series-1"))
    private val seasonOneId = MediaId("season-1")
    private val episodeOneId = MediaId("ep-1")

    private fun baseContent(): DetailsUiState.Content {
        val detail = MediaDetail(
            ref = seriesRef,
            title = "Show",
            type = MediaType.Series,
            isFavorite = false,
            seasons = listOf(SeasonSummary(seasonOneId, "Season 1", seasonNumber = 1)),
            episodes = listOf(EpisodeSummary(episodeOneId, "Ep 1", seasonNumber = 1, episodeNumber = 1)),
        )
        return DetailsUiState.Content(
            detail = detail,
            selectedSeasonNumber = 1,
            seasonEpisodes = detail.episodes,
        )
    }

    @Test
    fun inFlightSeasonWatchedIgnoresConcurrentCallsAndAppliesOverrideOnSuccess() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val gate = CompletableDeferred<DomainResult<Unit>>()
        var calls = 0
        val state = MutableStateFlow<DetailsUiState>(baseContent())
        val mutator = DetailsUserDataMutator(
            ref = seriesRef,
            scope = scope,
            mediaRepo = StubMediaRepository(),
            mediaUserDataUseCase = object : MediaUserDataUseCase {
                override suspend fun markWatched(ref: MediaRef): DomainResult<Unit> {
                    calls++
                    return gate.await()
                }

                override suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit> = DomainResult.Success(Unit)
            },
            state = state,
        )

        mutator.toggleSeasonWatched(seasonOneId)
        mutator.toggleSeasonWatched(seasonOneId)
        scope.runCurrent()

        assertEquals(1, calls)
        assertEquals(seasonOneId, (state.value as DetailsUiState.Content).seasonWatchedInFlightId)

        gate.complete(DomainResult.Success(Unit))
        scope.advanceUntilIdle()

        val updated = state.value as DetailsUiState.Content
        assertNull(updated.seasonWatchedInFlightId)
        assertEquals(true, updated.seasonWatchedOverrides[seasonOneId])
    }

    @Test
    fun favoriteFailureExposesErrorWithoutMutatingOptimisticFlag() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val state = MutableStateFlow<DetailsUiState>(baseContent())
        val mutator = DetailsUserDataMutator(
            ref = seriesRef,
            scope = scope,
            mediaRepo = StubMediaRepository(
                setFavoriteResult = DomainResult.Failure(DomainError.NetworkFailure("offline")),
            ),
            mediaUserDataUseCase = NoOpUserDataUseCase,
            state = state,
        )

        mutator.toggleFavorite()
        scope.advanceUntilIdle()

        val updated = state.value as DetailsUiState.Content
        assertFalse(updated.detail.isFavorite)
        assertEquals(DomainError.NetworkFailure("offline"), updated.favoriteError)

        mutator.clearFavoriteError()
        assertNull((state.value as DetailsUiState.Content).favoriteError)
    }

    @Test
    fun failedOperationsStoreFiltersToCurrentMediaAndDelegatesRetryDiscard() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val state = MutableStateFlow<DetailsUiState>(baseContent())
        val store = FakeFailedOperationsStore(
            records = listOf(
                record(id = 1L, serverId = serverId.value, entityId = seriesRef.mediaId.value),
                record(id = 2L, serverId = serverId.value, entityId = episodeOneId.value),
                record(id = 3L, serverId = serverId.value, entityId = "unrelated-id"),
                record(id = 4L, serverId = "other-srv", entityId = seriesRef.mediaId.value),
            ),
        )
        val mutator = DetailsUserDataMutator(
            ref = seriesRef,
            scope = scope,
            mediaRepo = StubMediaRepository(),
            mediaUserDataUseCase = NoOpUserDataUseCase,
            pendingOperationStore = store,
            state = state,
        )

        mutator.start()
        scope.runCurrent()

        val filtered = (state.value as DetailsUiState.Content).failedOperations
        assertEquals(listOf(1L, 2L), filtered.map { it.id })

        mutator.retryFailed(1L)
        mutator.discardFailed(2L)
        scope.advanceUntilIdle()

        assertEquals(listOf(1L), store.retriedIds)
        assertEquals(listOf(2L), store.discardedIds)
        assertTrue((state.value as DetailsUiState.Content).failedOperations.isEmpty())
    }

    private fun record(id: Long, serverId: String, entityId: String) = PendingOperationRecord(
        id = id,
        serverId = serverId,
        userId = "user-1",
        entityId = entityId,
        kind = PendingOperationKind.SetWatched,
        payload = "{}",
        coalesceKey = "$serverId:$entityId",
        state = PendingOperationState.Failed,
        createdAtEpochMs = 1L,
        updatedAtEpochMs = 1L,
        attemptCount = 1L,
        nextAttemptAtEpochMs = null,
        responseReceivedAtEpochMs = null,
        lastErrorKind = "network",
        lastErrorDetail = "failed",
    )

    private class FakeFailedOperationsStore(
        private var records: List<PendingOperationRecord>,
    ) : FailedOperationsStore {
        private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        override val stateChanges: SharedFlow<Unit> = _changes
        val retriedIds = mutableListOf<Long>()
        val discardedIds = mutableListOf<Long>()

        override suspend fun failedOperations(): DomainResult<List<PendingOperationRecord>> =
            DomainResult.Success(records)

        override suspend fun retryFailedOperation(id: Long): DomainResult<Unit> {
            retriedIds += id
            records = records.filterNot { it.id == id }
            _changes.tryEmit(Unit)
            return DomainResult.Success(Unit)
        }

        override suspend fun discardFailedOperation(id: Long): DomainResult<Unit> {
            discardedIds += id
            records = records.filterNot { it.id == id }
            _changes.tryEmit(Unit)
            return DomainResult.Success(Unit)
        }
    }

    private class StubMediaRepository(
        private val setFavoriteResult: DomainResult<Unit> = DomainResult.Success(Unit),
    ) : MediaRepository {
        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = DomainResult.Success(emptyList())
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = DomainResult.Success(emptyList())
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = DomainResult.Success(emptyList())
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("unused")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = error("unused")
        override fun observeLibraries(query: LibraryQuery): Flow<Resource<List<LibrarySummary>>> = emptyFlow()
        override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> = emptyFlow()
        override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = emptyFlow()
        override fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> = emptyFlow()
        override suspend fun setFavorite(ref: MediaRef, isFavorite: Boolean): DomainResult<Unit> = setFavoriteResult
    }

    private object NoOpUserDataUseCase : MediaUserDataUseCase {
        override suspend fun markWatched(ref: MediaRef): DomainResult<Unit> = DomainResult.Success(Unit)
        override suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit> = DomainResult.Success(Unit)
    }
}

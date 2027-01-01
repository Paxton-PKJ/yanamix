package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.sync.FailedOperationsStore
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationRecord
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

@OptIn(ExperimentalCoroutinesApi::class)
class DetailsFailedOperationsErrorBoundaryTest {

    private val serverId = ServerId("server-1")
    private val movieRef = MediaRef(serverId, MediaId("movie-1"))

    @Test
    fun failedOperationsErrorIsSurfacedAndStateChangesListenerSurvivesToRecover() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val failedStore = FaultyFailedOperationsStore(
            readResult = DomainResult.Failure(
                DomainError.StorageFailure(
                    message = "SQLITE_BUSY: database locked",
                    code = DomainErrorCode.SyncQueueReadFailed,
                ),
            ),
        )
        val holder = createHolder(scope, failedStore)

        scope.advanceUntilIdle()

        val initial = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(DomainErrorCode.SyncQueueReadFailed, initial.failedOperationsError?.code)
        assertTrue(scope.coroutineContext[Job]?.isActive == true)

        // Recover store and emit a stateChanges event: collector must still be alive and clear the error.
        val recoveredRecord = sampleFailedRecord(id = 7L)
        failedStore.readResult = DomainResult.Success(listOf(recoveredRecord))
        failedStore.changes.emit(Unit)
        scope.advanceUntilIdle()

        val recovered = assertIs<DetailsUiState.Content>(holder.state.value)
        assertNull(recovered.failedOperationsError)
        assertEquals(listOf(7L), recovered.failedOperations.map { it.id })
    }

    @Test
    fun retryAndDiscardFailuresSurfaceFailedOperationsErrorWithoutCrashingScope() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val failedStore = FaultyFailedOperationsStore(
            readResult = DomainResult.Success(listOf(sampleFailedRecord(id = 9L))),
            retryResult = DomainResult.Failure(
                DomainError.StorageFailure(
                    message = "SQLITE_IOERR",
                    code = DomainErrorCode.SyncQueueActionFailed,
                ),
            ),
            discardThrows = true,
        )
        val holder = createHolder(scope, failedStore)
        scope.advanceUntilIdle()

        assertNull(assertIs<DetailsUiState.Content>(holder.state.value).failedOperationsError)

        holder.retryFailed(9L)
        scope.advanceUntilIdle()
        assertEquals(
            DomainErrorCode.SyncQueueActionFailed,
            assertIs<DetailsUiState.Content>(holder.state.value).failedOperationsError?.code,
        )

        holder.discardFailed(9L)
        scope.advanceUntilIdle()
        assertEquals(
            DomainErrorCode.SyncQueueActionFailed,
            assertIs<DetailsUiState.Content>(holder.state.value).failedOperationsError?.code,
        )
        assertTrue(scope.coroutineContext[Job]?.isActive == true)
    }

    private fun createHolder(
        scope: TestScope,
        failedStore: FailedOperationsStore,
    ): DetailsStateHolder {
        val detail = MediaDetail(
            ref = movieRef,
            title = "Sample Movie",
            type = MediaType.Movie,
            watchedState = WatchedState(
                serverId = serverId,
                userId = UserId("user-1"),
                mediaId = movieRef.mediaId,
                status = WatchStatus.Unwatched,
            ),
        )
        return DetailsStateHolder(
            mediaRepo = SingleMovieMediaRepository(detail),
            playbackUseCase = SimplePlaybackUseCase(),
            resolvePlaybackTargetUseCase = SimpleResolveTargetUseCase(movieRef),
            trackSelectionRepository = SimpleTrackSelectionRepository(),
            mediaUserDataUseCase = SimpleMediaUserDataUseCase(),
            dataChangeBus = SimpleDataChangeBus(),
            ref = movieRef,
            scope = scope,
            pendingOperationStore = failedStore,
        )
    }

    private fun sampleFailedRecord(id: Long): PendingOperationRecord = PendingOperationRecord(
        id = id,
        serverId = serverId.value,
        userId = "user-1",
        entityId = movieRef.mediaId.value,
        kind = PendingOperationKind.SetFavorite,
        payload = "{}",
        coalesceKey = "ck-$id",
        state = PendingOperationState.Failed,
        createdAtEpochMs = 1_000L,
        updatedAtEpochMs = 2_000L,
        attemptCount = 3,
        nextAttemptAtEpochMs = null,
        responseReceivedAtEpochMs = null,
        lastErrorKind = "StorageFailure",
        lastErrorDetail = "disk full",
    )

    private class FaultyFailedOperationsStore(
        var readResult: DomainResult<List<PendingOperationRecord>>,
        var retryResult: DomainResult<Unit> = DomainResult.Success(Unit),
        var discardResult: DomainResult<Unit> = DomainResult.Success(Unit),
        var discardThrows: Boolean = false,
    ) : FailedOperationsStore {
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        override val stateChanges: SharedFlow<Unit> = changes

        override suspend fun failedOperations(): DomainResult<List<PendingOperationRecord>> = readResult

        override suspend fun retryFailedOperation(id: Long): DomainResult<Unit> = retryResult

        override suspend fun discardFailedOperation(id: Long): DomainResult<Unit> {
            if (discardThrows) throw IllegalStateException("SQLITE_CORRUPT")
            return discardResult
        }
    }

    private class SingleMovieMediaRepository(
        private val detail: MediaDetail,
    ) : MediaRepository {
        override suspend fun libraries(query: LibraryQuery) = error("unused")
        override suspend fun genres(query: GenreQuery) = error("unused")
        override suspend fun search(query: SearchQuery) = error("unused")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = DomainResult.Success(detail)
        override fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> = flow {
            emit(Resource(detail, Resource.Origin.Server, Instant.fromEpochMilliseconds(1_000L), false, null))
        }
        override suspend fun personDetails(ref: PersonRef) = error("unused")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = DomainResult.Success(Unit)
    }

    private class SimpleResolveTargetUseCase(
        private val target: MediaRef,
    ) : ResolvePlaybackTargetUseCase {
        override suspend fun resolve(ref: MediaRef): DomainResult<MediaRef> = DomainResult.Success(target)
        override fun resolve(detail: MediaDetail, seriesRef: MediaRef): MediaRef = target
    }

    private class SimplePlaybackUseCase : PlaybackUseCase {
        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("unused")
        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> {
            val tracks = PlayerTracks(audio = listOf(PlayerAudioTrack("a1", "aac", "eng")))
            return DomainResult.Success(
                PlayerMedia(
                    id = ref.mediaId.value,
                    tracks = tracks,
                    sources = listOf(
                        PlayerMediaSource(
                            id = "src",
                            uri = "fake://x",
                            tracks = tracks,
                            selectedTracks = SelectedTrackState(audioTrackId = "a1", sourceId = "src"),
                        ),
                    ),
                ),
            )
        }
        override suspend fun reportStarted(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("unused")
        override suspend fun reportProgress(session: PlaybackSessionRef, position: kotlin.time.Duration, reason: PlaybackProgressReason, isPaused: Boolean) = error("unused")
        override suspend fun reportCompleted(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("unused")
        override suspend fun reportStopped(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("unused")
        override suspend fun close(session: PlaybackSessionRef) = error("unused")
    }

    private class SimpleTrackSelectionRepository : TrackSelectionRepository {
        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = DomainResult.Success(null)
        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> = DomainResult.Success(Unit)
        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = flow { emit(null) }
    }

    private class SimpleMediaUserDataUseCase : MediaUserDataUseCase {
        override suspend fun markWatched(ref: MediaRef): DomainResult<Unit> = DomainResult.Success(Unit)
        override suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit> = DomainResult.Success(Unit)
    }

    private class SimpleDataChangeBus : DataChangeBus {
        override val events: SharedFlow<DataChangeEvent> = MutableSharedFlow(extraBufferCapacity = 1)
        override fun emit(event: DataChangeEvent) = Unit
    }
}

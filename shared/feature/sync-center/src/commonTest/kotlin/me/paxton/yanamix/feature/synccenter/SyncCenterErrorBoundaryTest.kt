package me.paxton.yanamix.feature.synccenter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.data.sync.SyncAttention
import me.paxton.yanamix.data.sync.SyncQueueObservation
import me.paxton.yanamix.data.sync.SyncQueueRow
import me.paxton.yanamix.data.sync.SyncQueueSnapshot
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerProfile

@OptIn(ExperimentalCoroutinesApi::class)
class SyncCenterErrorBoundaryTest {

    @Test
    fun observationErrorIsDistinctFromLoadingAndEmptyAndRecoversViaRetryLoad() = runTest {
        val observations = MutableStateFlow<SyncQueueObservation>(SyncQueueObservation.Loading)
        var refreshCalls = 0
        val holder = SyncCenterStateHolder(
            observations = observations,
            actions = FailingSyncQueueActions(),
            serverRepository = StubServerRepository(),
            scope = TestScope(UnconfinedTestDispatcher(testScheduler)).backgroundScope,
            onRefreshQueue = {
                refreshCalls += 1
                observations.value = SyncQueueObservation.Loading
            },
        )

        assertIs<SyncCenterUiState.Loading>(holder.state.value)

        val storageError = DomainError.StorageFailure(
            message = "SQLITE_CORRUPT: /secret/yanamix.db",
            code = DomainErrorCode.SyncQueueReadFailed,
        )
        observations.value = SyncQueueObservation.Error(storageError)

        val errorState = assertIs<SyncCenterUiState.Error>(holder.state.value)
        assertEquals(DomainErrorCode.SyncQueueReadFailed, errorState.error.code)

        holder.retryLoad()
        assertEquals(1, refreshCalls)
        assertIs<SyncCenterUiState.Loading>(holder.state.value)

        observations.value = SyncQueueObservation.Ready(sampleSnapshot(rows = listOf(sampleRow(id = 1L))))
        val content = assertIs<SyncCenterUiState.Content>(holder.state.value)
        assertEquals(1, content.groups.size)
        assertNull(content.actionError)
    }

    @Test
    fun failedActionsSurfaceActionErrorWithoutMutatingGroupsAndCanBeDismissed() = runTest {
        val observations = MutableStateFlow<SyncQueueObservation>(
            SyncQueueObservation.Ready(sampleSnapshot(rows = listOf(sampleRow(id = 42L)))),
        )
        val actions = FailingSyncQueueActions(
            failure = DomainResult.Failure(
                DomainError.StorageFailure(
                    message = "SQLITE_BUSY: locked",
                    code = DomainErrorCode.SyncQueueActionFailed,
                ),
            ),
        )
        val holder = SyncCenterStateHolder(
            observations = observations,
            actions = actions,
            serverRepository = StubServerRepository(),
            scope = TestScope(UnconfinedTestDispatcher(testScheduler)).backgroundScope,
        )

        val initial = assertIs<SyncCenterUiState.Content>(holder.state.value)
        assertEquals(listOf(42L), initial.groups.flatMap { it.rows }.map { it.id })
        assertNull(initial.actionError)

        holder.cancel(42L)
        val afterCancel = assertIs<SyncCenterUiState.Content>(holder.state.value)
        assertEquals(DomainErrorCode.SyncQueueActionFailed, afterCancel.actionError?.code)
        assertEquals(listOf(42L), afterCancel.groups.flatMap { it.rows }.map { it.id })

        holder.dismissActionError()
        assertNull(assertIs<SyncCenterUiState.Content>(holder.state.value).actionError)

        holder.retry(42L)
        assertEquals(DomainErrorCode.SyncQueueActionFailed, assertIs<SyncCenterUiState.Content>(holder.state.value).actionError?.code)

        holder.dismissActionError()
        holder.discard(42L)
        assertEquals(DomainErrorCode.SyncQueueActionFailed, assertIs<SyncCenterUiState.Content>(holder.state.value).actionError?.code)

        holder.dismissActionError()
        holder.clearAll()
        holder.confirmClear()
        val afterClear = assertIs<SyncCenterUiState.Content>(holder.state.value)
        assertEquals(DomainErrorCode.SyncQueueActionFailed, afterClear.actionError?.code)
        assertEquals(listOf(42L), afterClear.groups.flatMap { it.rows }.map { it.id })
    }

    @Test
    fun unexpectedThrowableFromActionOrUpstreamObservationDoesNotCrashScope() = runTest {
        val scope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val explodingObservations: Flow<SyncQueueObservation> = flow {
            throw IllegalStateException("unexpected cursor failure")
        }
        val holder = SyncCenterStateHolder(
            observations = explodingObservations,
            actions = FailingSyncQueueActions(throwException = true),
            serverRepository = StubServerRepository(),
            scope = scope.backgroundScope,
        )

        val errorState = assertIs<SyncCenterUiState.Error>(holder.state.value)
        assertEquals(DomainErrorCode.SyncQueueReadFailed, errorState.error.code)
        assertTrue(scope.backgroundScope.coroutineContext[Job]?.isActive == true)
    }

    private fun sampleSnapshot(rows: List<SyncQueueRow>): SyncQueueSnapshot = SyncQueueSnapshot(
        rows = rows,
        pendingCount = rows.count { it.state == PendingOperationState.Pending },
        inFlightCount = rows.count { it.state == PendingOperationState.InFlight },
        failedCount = rows.count { it.state == PendingOperationState.Failed },
        blockedServerIds = emptySet(),
        isOnline = true,
        attention = if (rows.isEmpty()) SyncAttention.None else SyncAttention.Backlog,
        attentionCount = rows.size,
    )

    private fun sampleRow(id: Long): SyncQueueRow = SyncQueueRow(
        id = id,
        serverId = "server-1",
        userId = "user-1",
        entityId = "media-$id",
        kind = PendingOperationKind.SetFavorite,
        state = PendingOperationState.Pending,
        attemptCount = 0,
        nextAttemptAtEpochMs = null,
        lastErrorKind = null,
        createdAtEpochMs = 1_000L,
        title = "Episode $id",
        type = MediaType.Movie.name,
        seriesTitle = null,
        seasonNumber = null,
        episodeNumber = null,
    )

    private class FailingSyncQueueActions(
        private val failure: DomainResult<Unit> = DomainResult.Success(Unit),
        private val throwException: Boolean = false,
    ) : SyncQueueActions {
        private fun next(): DomainResult<Unit> {
            if (throwException) throw IllegalStateException("SQLITE_IOERR")
            return failure
        }
        override suspend fun cancel(id: Long): DomainResult<Unit> = next()
        override suspend fun retry(id: Long): DomainResult<Unit> = next()
        override suspend fun discard(id: Long): DomainResult<Unit> = next()
        override suspend fun clearQueue(): DomainResult<Unit> = next()
    }

    private class StubServerRepository : ServerRepository {
        private val profile = ServerProfile(
            id = ServerId("server-1"),
            name = "Home Emby",
            baseUrl = "https://emby.local",
        )
        override suspend fun servers(): DomainResult<List<ServerProfile>> = DomainResult.Success(listOf(profile))
        override suspend fun activeServer(): DomainResult<ServerProfile?> = DomainResult.Success(profile)
        override suspend fun server(id: ServerId): DomainResult<ServerProfile> = DomainResult.Success(profile)
        override suspend fun sidebarServers(): DomainResult<List<ServerProfile>> = DomainResult.Success(listOf(profile))
        override suspend fun updateServerPinnedToSidebar(serverId: ServerId, pinned: Boolean): DomainResult<Unit> = unsupported()
        override suspend fun reorderSidebarServers(serverIds: List<ServerId>): DomainResult<Unit> = unsupported()
        override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = unsupported()
        override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> = unsupported()
        override suspend fun testConnection(serverUrl: String): DomainResult<Unit> = unsupported()
        override suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser> = unsupported()
        override suspend fun logout(serverId: ServerId): DomainResult<Unit> = unsupported()
        override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> = unsupported()
        override suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit> = unsupported()
        override suspend fun updateServerCustomIcon(serverId: ServerId, icon: ServerCustomIcon?): DomainResult<Unit> = unsupported()
        override suspend fun updateServerCustomTags(serverId: ServerId, tags: List<String>): DomainResult<Unit> = unsupported()
        override suspend fun updateServerParticipatesInAggregation(serverId: ServerId, participates: Boolean): DomainResult<Unit> = unsupported()

        private fun <T> unsupported(): DomainResult<T> =
            DomainResult.Failure(DomainError.Unsupported("Not used by this test"))
    }
}

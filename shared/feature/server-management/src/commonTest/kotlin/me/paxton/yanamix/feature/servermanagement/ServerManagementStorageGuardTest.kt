package me.paxton.yanamix.feature.servermanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.AuthSessionRef
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.domain.server.UserProfile
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

@OptIn(ExperimentalCoroutinesApi::class)
class ServerManagementStorageGuardTest {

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
    fun initialSettingsReadFailureFallsBackToDefaultsKeepsScopeActiveAndDoesNotWriteBack() = runTest {
        val failFast = failFastHolderScope()
        val readErrors = mutableListOf<Pair<String, Throwable>>()
        val writeErrors = mutableListOf<Pair<String, Throwable>>()
        var writeDisplayModeCalls = 0
        var writeIconPresentationCalls = 0
        val server = loggedInServer("s1")

        val holder = ServerManagementStateHolder(
            serverRepo = StubServerRepository(listOf(server)),
            mediaRepo = StubMediaRepository(),
            categoryPreferenceRepo = StubCategoryPreferenceRepository(),
            cacheStore = FaultyCacheStore(),
            scope = failFast.scope,
            readIconPresentation = { throw IllegalArgumentException("corrupt icon setting /tmp/settings.properties") },
            writeIconPresentation = { writeIconPresentationCalls++ },
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            readDisplayMode = { throw IllegalStateException("unreadable display mode /tmp/settings.properties") },
            writeDisplayMode = { writeDisplayModeCalls++ },
            onSettingsReadFailure = { op, error -> readErrors += op to error },
            onSettingsWriteFailure = { op, error -> writeErrors += op to error },
        )

        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(ServerIconPresentation.Leading, content.iconPresentation)
        assertEquals(ServerDisplayMode.List, content.displayMode)
        assertEquals(listOf("readIconPresentation", "readDisplayMode"), readErrors.map { it.first })
        assertTrue(writeErrors.isEmpty())
        assertEquals(0, writeDisplayModeCalls)
        assertEquals(0, writeIconPresentationCalls)
        assertTrue(failFast.uncaught.isEmpty())
        assertTrue(failFast.scope.isActive)

        // Subsequent actions still run on the active scope.
        holder.setDisplayMode(ServerDisplayMode.Grid)
        advanceUntilIdle()
        assertEquals(ServerDisplayMode.Grid, assertIs<ServerManagementUiState.Content>(holder.state.value).displayMode)
        assertEquals(1, writeDisplayModeCalls)
        failFast.scope.cancel()
    }

    @Test
    fun settingsWriteFailuresUpdateUiReportFailureAndKeepScopeActive() = runTest {
        val failFast = failFastHolderScope()
        val writeErrors = mutableListOf<Pair<String, Throwable>>()
        val server = loggedInServer("s1")

        val holder = ServerManagementStateHolder(
            serverRepo = StubServerRepository(listOf(server)),
            mediaRepo = StubMediaRepository(),
            categoryPreferenceRepo = StubCategoryPreferenceRepository(),
            cacheStore = FaultyCacheStore(),
            scope = failFast.scope,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = { throw IllegalStateException("read-only /home/user/.config/yanamix/settings.properties") },
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            readDisplayMode = { ServerDisplayMode.List },
            writeDisplayMode = { throw IllegalStateException("disk full /home/user/.config/yanamix/settings.properties") },
            onSettingsWriteFailure = { op, error -> writeErrors += op to error },
        )

        advanceUntilIdle()

        holder.setDisplayMode(ServerDisplayMode.Grid)
        holder.setIconPresentation(ServerIconPresentation.Background)
        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(ServerDisplayMode.Grid, content.displayMode)
        assertEquals(ServerIconPresentation.Background, content.iconPresentation)
        assertEquals(listOf("writeDisplayMode", "writeIconPresentation"), writeErrors.map { it.first })
        assertTrue(failFast.uncaught.isEmpty())
        assertTrue(failFast.scope.isActive)
        failFast.scope.cancel()
    }

    @Test
    fun cacheReadFailureInLoadCardDetailsFallsThroughToNetworkRefresh() = runTest {
        val failFast = failFastHolderScope()
        val readErrors = mutableListOf<Pair<String, Throwable>>()
        val server = loggedInServer("s1")
        val lastPlayed = Instant.fromEpochMilliseconds(1_700_000_000_000L)
        val cacheStore = FaultyCacheStore(
            readError = IllegalStateException("corrupt cache /tmp/cache.properties"),
        )

        val holder = ServerManagementStateHolder(
            serverRepo = StubServerRepository(
                servers = listOf(server),
                currentUsers = mapOf(server.id to DomainResult.Success(authenticatedUser(server, "Alice", "10.9.0"))),
            ),
            mediaRepo = StubMediaRepository(
                lastPlayedByServer = mapOf(server.id to DomainResult.Success(lastPlayed)),
                countsByServer = mapOf(server.id to DomainResult.Success(collectionCounts(12, 5))),
            ),
            categoryPreferenceRepo = StubCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = failFast.scope,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            onSettingsReadFailure = { op, error -> readErrors += op to error },
        )

        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        val details = content.cardDetails.getValue(server.id)
        assertEquals(ServerCardFieldState.Ready("Alice"), details.username)
        assertEquals(ServerCardFieldState.Ready(lastPlayed), details.lastPlayedDate)
        assertEquals(ServerCardFieldState.Ready(ServerCardCollectionCounts(12, 5)), details.collectionCounts)
        assertFalse(details.isRefreshing)
        assertEquals(listOf("readServerCardDetailsCache"), readErrors.map { it.first })
        assertTrue(failFast.uncaught.isEmpty())
        assertTrue(failFast.scope.isActive)
        failFast.scope.cancel()
    }

    @Test
    fun cacheReadAndWriteFailuresDuringRefreshStillApplyNetworkFieldsAndResetIsRefreshing() = runTest {
        val failFast = failFastHolderScope()
        val readErrors = mutableListOf<Pair<String, Throwable>>()
        val writeErrors = mutableListOf<Pair<String, Throwable>>()
        val server = loggedInServer("s1")
        val lastPlayed = Instant.fromEpochMilliseconds(1_700_000_000_000L)
        val cacheStore = FaultyCacheStore(
            readError = IllegalStateException("cache read I/O error"),
            writeError = IllegalStateException("cache write I/O error"),
        )
        val serverRepo = StubServerRepository(
            servers = listOf(server),
            currentUsers = mapOf(server.id to DomainResult.Success(authenticatedUser(server, "Alice", "10.9.1"))),
        )
        val mediaRepo = StubMediaRepository(
            lastPlayedByServer = mapOf(server.id to DomainResult.Success(lastPlayed)),
            countsByServer = mapOf(server.id to DomainResult.Success(collectionCounts(42, 7))),
        )

        val holder = ServerManagementStateHolder(
            serverRepo = serverRepo,
            mediaRepo = mediaRepo,
            categoryPreferenceRepo = StubCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = failFast.scope,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            onSettingsReadFailure = { op, error -> readErrors += op to error },
            onSettingsWriteFailure = { op, error -> writeErrors += op to error },
        )

        advanceUntilIdle()

        // All succeeded + cacheStore.write threw: network fields must still be applied and isRefreshing must be false.
        val afterFullRefresh = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(server.id)
        assertEquals(ServerCardFieldState.Ready("Alice"), afterFullRefresh.username)
        assertEquals(ServerCardFieldState.Ready(ServerCardCollectionCounts(42, 7)), afterFullRefresh.collectionCounts)
        assertFalse(afterFullRefresh.isRefreshing)
        assertTrue(writeErrors.any { it.first == "writeServerCardDetailsCache" })

        // Partial network failure + cacheStore.read throws during refreshServerCardDetails:
        // successful network fields still update, isRefreshing resets to false, scope stays active.
        readErrors.clear()
        serverRepo.currentUsers[server.id] = DomainResult.Success(authenticatedUser(server, "Bob", "10.10.0"))
        mediaRepo.countsByServer[server.id] = DomainResult.Failure(DomainError.NetworkFailure("timeout"))

        holder.refreshServerCardDetails(server.id)
        advanceUntilIdle()

        val afterPartialRefresh = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(server.id)
        assertEquals(ServerCardFieldState.Ready("Bob"), afterPartialRefresh.username)
        assertEquals(ServerCardFieldState.Ready(ServerCardCollectionCounts(42, 7)), afterPartialRefresh.collectionCounts)
        assertFalse(afterPartialRefresh.isRefreshing)
        assertEquals(listOf("readServerCardDetailsCache"), readErrors.map { it.first })
        assertTrue(failFast.uncaught.isEmpty())
        assertTrue(failFast.scope.isActive)
        failFast.scope.cancel()
    }

    @Test
    fun refreshServerCardDetailsResetsIsRefreshingOnCancellation() = runTest {
        val failFast = failFastHolderScope()
        val gate = CompletableDeferred<DomainResult<AuthenticatedUser?>>()
        val server = loggedInServer("s1")

        val holder = ServerManagementStateHolder(
            serverRepo = StubServerRepository(
                servers = listOf(server),
                onCurrentUser = { gate.await() },
            ),
            mediaRepo = StubMediaRepository(),
            categoryPreferenceRepo = StubCategoryPreferenceRepository(),
            cacheStore = FaultyCacheStore(),
            scope = failFast.scope,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )

        runCurrent()
        assertTrue(assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(server.id).isRefreshing)

        failFast.scope.cancel()
        runCurrent()

        assertFalse(assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(server.id).isRefreshing)
        assertTrue(failFast.uncaught.isEmpty())
    }

    @Test
    fun cancellationExceptionPropagatesWithoutReportingStorageFailure() = runTest {
        val readErrors = mutableListOf<Pair<String, Throwable>>()
        val writeErrors = mutableListOf<Pair<String, Throwable>>()
        val server = loggedInServer("s1")

        // 1. Cancellation during initial readIconPresentation does not report a read failure.
        val readCancelScope = failFastHolderScope()
        ServerManagementStateHolder(
            serverRepo = StubServerRepository(listOf(server)),
            mediaRepo = StubMediaRepository(),
            categoryPreferenceRepo = StubCategoryPreferenceRepository(),
            cacheStore = FaultyCacheStore(),
            scope = readCancelScope.scope,
            readIconPresentation = { throw CancellationException("read cancelled") },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            onSettingsReadFailure = { op, error -> readErrors += op to error },
            onSettingsWriteFailure = { op, error -> writeErrors += op to error },
        )
        advanceUntilIdle()
        assertTrue(readErrors.isEmpty())
        assertTrue(readCancelScope.uncaught.isEmpty())
        readCancelScope.scope.cancel()

        // 2. Cancellation during writeDisplayMode, writeIconPresentation, cacheStore.read, cacheStore.write
        //    does not report storage failures.
        val writeCancelScope = failFastHolderScope()
        val holder = ServerManagementStateHolder(
            serverRepo = StubServerRepository(
                servers = listOf(server),
                currentUsers = mapOf(server.id to DomainResult.Success(authenticatedUser(server, "Alice", "10.9.0"))),
            ),
            mediaRepo = StubMediaRepository(
                lastPlayedByServer = mapOf(server.id to DomainResult.Success(null)),
                countsByServer = mapOf(server.id to DomainResult.Success(collectionCounts(1, 1))),
            ),
            categoryPreferenceRepo = StubCategoryPreferenceRepository(),
            cacheStore = FaultyCacheStore(
                readError = CancellationException("cache read cancelled"),
                writeError = CancellationException("cache write cancelled"),
            ),
            scope = writeCancelScope.scope,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = { throw CancellationException("icon write cancelled") },
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            writeDisplayMode = { throw CancellationException("display mode write cancelled") },
            onSettingsReadFailure = { op, error -> readErrors += op to error },
            onSettingsWriteFailure = { op, error -> writeErrors += op to error },
        )
        advanceUntilIdle()

        holder.setDisplayMode(ServerDisplayMode.Grid)
        holder.setIconPresentation(ServerIconPresentation.Background)
        holder.refreshServerCardDetails(server.id)
        advanceUntilIdle()

        assertTrue(readErrors.isEmpty())
        assertTrue(writeErrors.isEmpty())
        assertTrue(writeCancelScope.uncaught.isEmpty())
        assertFalse(assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(server.id).isRefreshing)
        writeCancelScope.scope.cancel()
    }

    private fun loggedInServer(id: String) = ServerProfile(
        id = ServerId(id),
        name = "Server $id",
        type = ServerType.Emby,
        baseUrl = "https://example.invalid",
        loggedIn = true,
        loggedInUserId = UserId("u-$id"),
    )

    private fun authenticatedUser(server: ServerProfile, displayName: String, version: String) = AuthenticatedUser(
        server = server.copy(serverVersion = version),
        profile = UserProfile(UserId("u-${server.id.value}"), displayName),
        session = AuthSessionRef("sess-${server.id.value}"),
    )

    private fun collectionCounts(movieCount: Int?, seriesCount: Int?) = MediaCollectionCounts(
        movieCount = movieCount,
        seriesCount = seriesCount,
        episodeCount = null,
        artistCount = null,
        programCount = null,
        trailerCount = null,
        songCount = null,
        albumCount = null,
        musicVideoCount = null,
        boxSetCount = null,
        bookCount = null,
        itemCount = null,
    )

    private class FaultyCacheStore(
        var readError: Throwable? = null,
        var writeError: Throwable? = null,
    ) : ServerCardDetailsCacheStore {
        private val entries = mutableMapOf<String, ServerCardDetailsCache>()

        override suspend fun read(serverId: ServerId, expectedUserId: UserId): ServerCardDetailsCache? {
            readError?.let { throw it }
            return entries[serverId.value]?.takeIf { it.userId != null && it.userId == expectedUserId.value }
        }

        override suspend fun write(cache: ServerCardDetailsCache) {
            writeError?.let { throw it }
            entries[cache.serverId] = cache
        }

        override suspend fun delete(serverId: ServerId) {
            entries.remove(serverId.value)
        }
    }

    private class StubServerRepository(
        private val servers: List<ServerProfile>,
        currentUsers: Map<ServerId, DomainResult<AuthenticatedUser?>> = emptyMap(),
        private val onCurrentUser: (suspend (ServerId) -> DomainResult<AuthenticatedUser?>)? = null,
    ) : ServerRepository {
        val currentUsers = currentUsers.toMutableMap()

        override suspend fun servers(): DomainResult<List<ServerProfile>> = DomainResult.Success(servers)
        override suspend fun server(id: ServerId): DomainResult<ServerProfile> = unsupported()
        override suspend fun activeServer(): DomainResult<ServerProfile?> = unsupported()
        override suspend fun sidebarServers(): DomainResult<List<ServerProfile>> = DomainResult.Success(emptyList())
        override suspend fun updateServerPinnedToSidebar(serverId: ServerId, pinned: Boolean): DomainResult<Unit> = unsupported()
        override suspend fun reorderSidebarServers(serverIds: List<ServerId>): DomainResult<Unit> = unsupported()
        override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = unsupported()
        override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
            onCurrentUser?.let { return it(serverId) }
            return currentUsers[serverId] ?: DomainResult.Success(null)
        }
        override suspend fun testConnection(serverUrl: String): DomainResult<Unit> = unsupported()
        override suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser> = unsupported()
        override suspend fun logout(serverId: ServerId): DomainResult<Unit> = unsupported()
        override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> = unsupported()
        override suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit> = unsupported()
        override suspend fun updateServerCustomIcon(serverId: ServerId, icon: ServerCustomIcon?): DomainResult<Unit> = unsupported()
        override suspend fun updateServerCustomTags(serverId: ServerId, tags: List<String>): DomainResult<Unit> = unsupported()
        override suspend fun updateServerParticipatesInAggregation(serverId: ServerId, participates: Boolean): DomainResult<Unit> = unsupported()
        private fun unsupported(): Nothing = error("not needed")
    }

    private class StubMediaRepository(
        lastPlayedByServer: Map<ServerId, DomainResult<Instant?>> = emptyMap(),
        countsByServer: Map<ServerId, DomainResult<MediaCollectionCounts>> = emptyMap(),
    ) : MediaRepository {
        val lastPlayedByServer = lastPlayedByServer.toMutableMap()
        val countsByServer = countsByServer.toMutableMap()

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = DomainResult.Success(emptyList())
        override suspend fun lastPlayedDate(serverId: ServerId): DomainResult<Instant?> =
            lastPlayedByServer[serverId] ?: DomainResult.Failure(DomainError.Unsupported("not configured"))
        override suspend fun collectionCounts(serverId: ServerId): DomainResult<MediaCollectionCounts> =
            countsByServer[serverId] ?: DomainResult.Failure(DomainError.Unsupported("not configured"))
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = unsupported()
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = unsupported()
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = unsupported()
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = unsupported()
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = unsupported()
        private fun unsupported(): Nothing = error("not needed")
    }

    private class StubCategoryPreferenceRepository : LibraryCategoryPreferenceRepository {
        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(LibraryCategoryPreference.Empty)
        override suspend fun set(serverId: ServerId, preference: LibraryCategoryPreference): DomainResult<Unit> =
            DomainResult.Success(Unit)
    }
}

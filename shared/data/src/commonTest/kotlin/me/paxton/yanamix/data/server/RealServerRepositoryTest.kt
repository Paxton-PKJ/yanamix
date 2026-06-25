package me.paxton.yanamix.data.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class RealServerRepositoryTest {
    @Test
    fun loginPersistsServerAndTokenThenRestoresCurrentUser() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val datasource = FakeAuthDatasource()
        val repository = RealServerRepository(datasource, settingsStore, tokenStore)

        val login = repository.login(
            ServerLoginRequest(
                serverUrl = "https://emby.example.test/",
                username = "demo",
                password = "secret",
                serverName = "家庭服务器",
                alternateLines = listOf(
                    ServerConnectionLine(
                        name = "公网线路",
                        baseUrl = "https://public.example.test/emby/",
                    ),
                ),
            ),
        )

        val authenticated = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(login)
        assertEquals("Demo", authenticated.value.profile.displayName)

        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers())
        assertEquals(1, servers.value.size)
        assertEquals("家庭服务器", servers.value.first().name)
        assertEquals("https://emby.example.test", servers.value.first().baseUrl)
        assertEquals(
            listOf(ServerConnectionLine("公网线路", "https://public.example.test/emby")),
            servers.value.first().alternateLines,
        )
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(servers.value.first().id)))

        val active = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile?>>(repository.activeServer())
        assertEquals(servers.value.first().id, active.value?.id)

        val current = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(repository.currentUser(servers.value.first().id))
        assertEquals("Demo", current.value?.profile?.displayName)
    }

    @Test
    fun activateServerPersistsLastActiveServer() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val repository = RealServerRepository(FakeAuthDatasource(), settingsStore, tokenStore)
        val first = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://first.example.test", "demo", "secret")),
        ).value.server
        val second = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://second.example.test", "demo", "secret")),
        ).value.server

        assertIs<DomainResult.Success<Unit>>(repository.activateServer(first.id))

        val active = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile?>>(repository.activeServer())
        assertEquals(first.id, active.value?.id)
        assertEquals(second.id, assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile>>(repository.server(second.id)).value.id)
    }

    @Test
    fun reorderServersPersistsListOrder() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val datasource = FakeAuthDatasource()
        val repository = RealServerRepository(datasource, settingsStore, tokenStore)
        val first = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://first.example.test", "demo", "secret", serverName = "First")),
        ).value.server
        val second = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://second.example.test", "demo", "secret", serverName = "Second")),
        ).value.server
        val third = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://third.example.test", "demo", "secret", serverName = "Third")),
        ).value.server

        assertIs<DomainResult.Success<Unit>>(repository.reorderServers(listOf(third.id, first.id, second.id)))

        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers())
        assertEquals(listOf(third.id, first.id, second.id), servers.value.map { it.id })
        val restored = RealServerRepository(datasource, settingsStore, tokenStore)
        val restoredServers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(restored.servers())
        assertEquals(listOf("Third", "First", "Second"), restoredServers.value.map { it.name })
    }

    @Test
    fun logoutClearsTokenAndCurrentUser() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val repository = RealServerRepository(FakeAuthDatasource(), settingsStore, tokenStore)
        val login = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret")),
        )

        val logout = repository.logout(login.value.server.id)

        assertIs<DomainResult.Success<Unit>>(logout)
        assertNull(tokenStore.read(RealServerRepository.tokenKey(login.value.server.id)))
        val current = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(repository.currentUser(login.value.server.id))
        assertNull(current.value)
    }

    @Test
    fun loginTokenWriteFailureIncludesCauseAndDoesNotPersistServer() = runTest {
        val tokenStore = MemoryTokenStore(writeFailure = IllegalStateException("credential write denied"))
        val settingsStore = MemorySettingsStore()
        val repository = RealServerRepository(FakeAuthDatasource(), settingsStore, tokenStore)

        val login = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))

        val failure = assertIs<DomainResult.Failure>(login)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertEquals("Failed to store Emby login token.", error.message)
        assertTrue(error.cause?.contains("credential write denied") == true)
        assertEquals(emptyList(), assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers()).value)
    }

    @Test
    fun loginServerRecordWriteFailureRestoresPreviousToken() = runTest {
        val tokenStore = MemoryTokenStore()
        val serverId = RealServerRepository.serverIdFromUrl("https://emby.example.test")
        tokenStore.write(RealServerRepository.tokenKey(serverId), "previous-token")
        val settingsStore = MemorySettingsStore(writeStringFailureKeys = setOf("emby.servers"))
        val repository = RealServerRepository(FakeAuthDatasource(), settingsStore, tokenStore)

        val login = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))

        val failure = assertIs<DomainResult.Failure>(login)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertEquals("Failed to store Emby server session.", error.message)
        assertTrue(error.cause?.contains("write failed for emby.servers") == true)
        assertEquals("previous-token", tokenStore.read(RealServerRepository.tokenKey(serverId)))
    }

    @Test
    fun loginLastActiveWriteFailureRollsBackServerAndToken() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore(writeStringFailureKeys = setOf("emby.lastActiveServer"))
        val repository = RealServerRepository(FakeAuthDatasource(), settingsStore, tokenStore)
        val serverId = RealServerRepository.serverIdFromUrl("https://emby.example.test")

        val login = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))

        val failure = assertIs<DomainResult.Failure>(login)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertEquals("Failed to store active Emby server.", error.message)
        assertTrue(error.cause?.contains("write failed for emby.lastActiveServer") == true)
        assertNull(tokenStore.read(RealServerRepository.tokenKey(serverId)))
        assertEquals(emptyList(), assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers()).value)
    }

    @Test
    fun loginWithoutServerNameUsesDatasourceResolvedName() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val datasource = FakeAuthDatasource(resolvedServerName = "我的影院")
        val repository = RealServerRepository(datasource, settingsStore, tokenStore)

        val login = repository.login(
            ServerLoginRequest(
                serverUrl = "https://emby.example.test",
                username = "demo",
                password = "secret",
                serverName = null,
            ),
        )

        assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(login)
        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers())
        assertEquals("我的影院", servers.value.first().name)
    }

    @Test
    fun loginWithoutServerNameFallsBackToUsernameWhenDatasourceHasNoName() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val datasource = FakeAuthDatasource(resolvedServerName = null)
        val repository = RealServerRepository(datasource, settingsStore, tokenStore)

        val login = repository.login(
            ServerLoginRequest(
                serverUrl = "https://emby.example.test",
                username = "demo",
                password = "secret",
                serverName = null,
            ),
        )

        assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(login)
        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers())
        assertEquals("demo", servers.value.first().name)
    }

    private class FakeAuthDatasource(
        private val restoreFailures: Map<String, DatasourceError> = emptyMap(),
        private val resolvedServerName: String? = null,
    ) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = DatasourceResult.Success(Unit)

        override suspend fun resolveServerName(
            request: me.paxton.yanamix.datasource.api.DatasourceServerNameRequest,
        ): DatasourceResult<String?> = DatasourceResult.Success(resolvedServerName)

        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = DatasourceResult.Success(
            DatasourceAuthSession(
                sessionId = "session-1",
                serverId = request.serverId,
                serverUrl = request.serverUrl,
                user = DatasourceUser(UserId("user-1"), "Demo"),
                authState = DatasourceAuthState.Authenticated,
                accessToken = "token-1",
            ),
        )

        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> {
            val failure = restoreFailures[session.serverUrl]
            return if (failure == null) {
                DatasourceResult.Success(session)
            } else {
                DatasourceResult.Failure(failure)
            }
        }

        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)

        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unsupported()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = unsupported()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> = unsupported()
        override suspend fun personDetails(
            session: DatasourceAuthSession,
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DatasourceResult<me.paxton.yanamix.domain.media.PersonDetail> = unsupported()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> = unsupported()
        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = unsupported()
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun unsupported(): DatasourceResult.Failure = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private class MemoryTokenStore(
        private val writeFailure: Throwable? = null,
    ) : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            writeFailure?.let { throw it }
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class MemorySettingsStore(
        private val writeStringFailureKeys: Set<String> = emptySet(),
    ) : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            if (key in writeStringFailureKeys) {
                error("write failed for $key")
            }
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }
}

package me.paxton.yanamix.data.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceServerInfo
import me.paxton.yanamix.datasource.api.DatasourceServerNameRequest
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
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
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class RealServerRepositoryInfoLoggingTest {

    private data class RecordedLog(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val context: LogContext?,
    )

    private class RecordingLogger : AppLogger {
        val entries = mutableListOf<RecordedLog>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += RecordedLog(level, tag, message, context)
        }
    }

    @Test
    fun serverLifecycleOperationsEmitSanitizedInfoLogs() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = RecordingLogger()
        val repo = RealServerRepository(
            datasource = MinimalAuthDatasource(accessToken = "super-secret-access-token-999"),
            settingsStore = InMemorySettingsStore(),
            tokenStore = InMemoryTokenStore(),
            invalidateServerCache = {},
            cpuDispatcher = dispatcher,
            logger = logger,
        )

        val added = assertIs<DomainResult.Success<*>>(
            repo.login(
                ServerLoginRequest(
                    serverUrl = "https://alice:hunter2@media.example.com:8096/emby?api_key=leak-me",
                    username = "alice",
                    password = "my-plaintext-password-123",
                    serverName = "Home",
                ),
            ),
        )
        val serverId = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repo.servers())
            .value.single().id

        // Re-login to existing server
        assertIs<DomainResult.Success<*>>(
            repo.login(
                ServerLoginRequest(
                    serverUrl = "https://alice:hunter2@media.example.com:8096/emby?api_key=leak-me",
                    username = "alice",
                    password = "my-plaintext-password-123",
                ),
            ),
        )

        assertIs<DomainResult.Success<Unit>>(repo.activateServer(serverId))
        assertIs<DomainResult.Success<Unit>>(repo.updateServerPinnedToSidebar(serverId, true))
        assertIs<DomainResult.Success<Unit>>(repo.updateServerParticipatesInAggregation(serverId, true))
        assertIs<DomainResult.Success<Unit>>(repo.updateServerCustomTags(serverId, listOf("4K", "Anime")))
        assertIs<DomainResult.Success<Unit>>(repo.logout(serverId))
        assertIs<DomainResult.Success<Unit>>(repo.deleteServer(serverId))

        val infos = logger.entries.filter { it.level == LogLevel.Info }
        assertTrue(infos.all { it.context?.domain == LogDomain.Server })
        val ops = infos.mapNotNull { it.context?.operation }
        assertTrue("server_added" in ops)
        assertTrue("server_login" in ops)
        assertTrue("server_activated" in ops)
        assertTrue("server_pinned_updated" in ops)
        assertTrue("server_aggregation_updated" in ops)
        assertTrue("server_tags_updated" in ops)
        assertTrue("server_logout" in ops)
        assertTrue("server_deleted" in ops)

        val addedEntry = infos.first { it.context?.operation == "server_added" }
        assertEquals(
            RealServerRepository.serverIdFromUrl("https://media.example.com:8096").value,
            addedEntry.context?.extras?.get(LogContext.EXTRA_SERVER_ID),
        )
        assertEquals("https://media.example.com:8096", addedEntry.context?.extras?.get(LogContext.EXTRA_SERVER_HOST))

        val allLoggedText = infos.joinToString("\n") { entry ->
            entry.message + " " + entry.context?.extras.orEmpty().entries.joinToString(" ") { "${it.key}=${it.value}" }
        }
        assertFalse(allLoggedText.contains("my-plaintext-password-123"), "Must never log password")
        assertFalse(allLoggedText.contains("super-secret-access-token-999"), "Must never log access token")
        assertFalse(allLoggedText.contains("hunter2"), "Must never log URL userinfo password")
        assertFalse(allLoggedText.contains("leak-me"), "Must never log URL query params")
        assertFalse(allLoggedText.contains("leakme"), "Must never log URL query params via serverId")
    }

    private class MinimalAuthDatasource(private val accessToken: String) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()
        override suspend fun testConnection(request: DatasourceConnectionRequest) = DatasourceResult.Success(Unit)
        override suspend fun authenticate(request: DatasourceAuthRequest) = DatasourceResult.Success(
            DatasourceAuthSession(
                serverId = request.serverId,
                serverUrl = request.serverUrl,
                sessionId = "session-1",
                user = DatasourceUser(UserId("u1"), "Alice"),
                authState = DatasourceAuthState.Authenticated,
                accessToken = accessToken,
            ),
        )
        override suspend fun resolveServerInfo(request: DatasourceServerNameRequest) =
            DatasourceResult.Success(DatasourceServerInfo(serverName = "Home", version = "4.8.0"))
        override suspend fun restoreSession(session: DatasourceAuthSession) =
            DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession) = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> =
            DatasourceResult.Success(emptyList())
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
            DatasourceResult.Success(PagedResult(emptyList(), null))
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
            DatasourceResult.Success(PagedResult(emptyList(), null))
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> =
            error("unused")
        override suspend fun personDetails(
            session: DatasourceAuthSession,
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DatasourceResult<me.paxton.yanamix.domain.media.PersonDetail> = error("unused")
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> =
            error("unused")
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> =
            DatasourceResult.Success(PagedResult(emptyList(), null))
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> =
            DatasourceResult.Success(emptyList())
        override suspend fun playback(session: DatasourceAuthSession, request: DatasourcePlaybackRequest): DatasourceResult<DatasourcePlayback> =
            error("unused")
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null
    }

    private class InMemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }

    private class InMemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
        override suspend fun invalidate(key: String) {
            values.remove(key)
        }
    }
}

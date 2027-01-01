package me.paxton.yanamix.datasource.emby

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.sync.PendingOperationInput
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationRecord
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.sync.PendingOperationSynchronizer
import me.paxton.yanamix.data.sync.enqueueProgress
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.playback.session.DefaultPlaybackSessionManager
import me.paxton.yanamix.playback.session.PlaybackProgressReportReason
import me.paxton.yanamix.playback.session.PlaybackProgressSink
import me.paxton.yanamix.playback.session.PlaybackSessionPrepareRequest
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource

/**
 * Verifies report identity across the durable queue/session boundary. Mock responses are controlled fixtures,
 * not proof that missing identifiers cause Genshin's HTTP 400.
 */
class EmbyQueuedProgressTest {
    @Test
    fun queued400PreservesServerReasonInFailedRowAndLogWithoutCredentials() = runTest {
        Fixture(backgroundScope, progressStatus = HttpStatusCode.BadRequest).use { fixture ->
            val session = fixture.prepare()
            assertIs<DomainResult.Success<Unit>>(fixture.manager.reportStarted(session, 0.seconds))
            fixture.checkpoint(session)
            fixture.synchronizer().drainOnce()

            assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Progress"), fixture.requests.map { it.path })
            fixture.assertSessionFields(fixture.requests.first().body)
            fixture.assertQueuedProgress(fixture.requests.last().body)
            val failed = assertIs<DomainResult.Success<List<PendingOperationRecord>>>(
                fixture.store.failedOperations(),
            ).value.single()
            assertEquals(PendingOperationState.Failed, failed.state)
            assertEquals("ResponseFailure", failed.lastErrorKind)
            assertTrue(failed.lastErrorDetail.orEmpty().contains("Synthetic server rejection"))
            assertFalse(failed.lastErrorDetail.orEmpty().contains(fixture.token))
            assertTrue(fixture.logger.messages.any { it.contains("Synthetic server rejection") })
            assertFalse(fixture.logger.messages.any { it.contains(fixture.token) })
            assertTrue(fixture.logger.contexts.any {
                it?.extras?.get(LogContext.EXTRA_PLAYBACK_ITEM_ID) == "267876" &&
                    it.extras?.get(LogContext.EXTRA_PLAYBACK_SESSION_ID) == "play-session-1" &&
                    it.extras?.get(LogContext.EXTRA_PLAYBACK_MEDIA_SOURCE_ID) == "source-1"
            })
            fixture.synchronizer().drainOnce()
            assertEquals(2, fixture.requests.size, "HTTP 400 must not become an automatic retry")
        }
    }

    @Test
    fun failedStartStillAllowsDurableProgressToReachHttp() = runTest {
        Fixture(backgroundScope, startStatus = HttpStatusCode.BadRequest).use { fixture ->
            val session = fixture.prepare()
            assertIs<DomainResult.Failure>(fixture.manager.reportStarted(session, 0.seconds))
            fixture.checkpoint(session)
            assertEquals(1, fixture.store.pendingOperations().size)
            fixture.synchronizer().drainOnce()
            assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Progress"), fixture.requests.map { it.path })
            fixture.assertQueuedProgress(fixture.requests.last().body)
            assertTrue(fixture.store.pendingOperations().isEmpty())
        }
    }

    @Test
    fun queuedCheckpointCanBeReplayedAfterStopByRecreatedStoreAndSynchronizer() = runTest {
        Fixture(backgroundScope).use { fixture ->
            val session = fixture.prepare()
            assertIs<DomainResult.Success<Unit>>(fixture.manager.reportStarted(session, 0.seconds))
            fixture.checkpoint(session)
            assertIs<DomainResult.Success<Unit>>(fixture.manager.close(session))
            assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Stopped"), fixture.requests.map { it.path })
            fixture.assertSessionFields(fixture.requests.last().body)

            val restoredStore = PendingOperationStore(fixture.cache, clock = { 1_000L })
            fixture.synchronizer(restoredStore).drainOnce()
            assertEquals(
                listOf("/Sessions/Playing", "/Sessions/Playing/Stopped", "/Sessions/Playing/Progress"),
                fixture.requests.map { it.path },
            )
            fixture.assertQueuedProgress(fixture.requests.last().body)
            assertTrue(restoredStore.pendingOperations().isEmpty())
        }
    }

    @Test
    fun legacyPendingPayloadRemainsReadableWithoutInventingSessionIds() = runTest {
        Fixture(backgroundScope).use { fixture ->
            fixture.prepare()
            fixture.store.enqueue(PendingOperationInput(
                "server-1", "user-1", "267876", PendingOperationKind.SetProgress,
                """{"positionMs":22000,"durationMs":600000,"lastPlayedEpochMs":1000,"isPaused":false}""",
            ))
            fixture.synchronizer().drainOnce()
            val request = fixture.requests.single()
            assertEquals("/Sessions/Playing/Progress", request.path)
            assertEquals("220000000", request.body["PositionTicks"]?.jsonPrimitive?.content)
            assertFalse(request.body.containsKey("PlaySessionId"))
            assertFalse(request.body.containsKey("MediaSourceId"))
            assertTrue(fixture.store.pendingOperations().isEmpty())
        }
    }

    @Test
    fun coalescingKeepsLatestReportPositionAndItsOwnSessionIdentityTogether() = runTest {
        Fixture(backgroundScope).use { fixture ->
            val session = fixture.prepare()
            fixture.checkpoint(session)
            fixture.store.enqueueProgress(PlaybackProgressReport(
                serverId = ServerId("server-1"), userId = UserId("user-1"), mediaId = MediaId("267876"),
                position = 22.seconds, duration = 600.seconds, isPaused = false,
                playSessionId = "play-session-2", mediaSourceId = "source-2",
            ), lastPlayedEpochMs = 2_000L)
            assertEquals(1, fixture.store.pendingOperations().size)
            val restoredStore = PendingOperationStore(fixture.cache, clock = { 2_000L })
            fixture.synchronizer(restoredStore).drainOnce()
            val body = fixture.requests.single().body
            assertEquals("220000000", body["PositionTicks"]?.jsonPrimitive?.content)
            assertEquals("play-session-2", body["PlaySessionId"]?.jsonPrimitive?.content)
            assertEquals("source-2", body["MediaSourceId"]?.jsonPrimitive?.content)
            assertTrue(restoredStore.pendingOperations().isEmpty())
        }
    }

    @Test
    fun newerReportWithoutSessionIdsDoesNotBorrowIdsFromOlderPendingReport() = runTest {
        Fixture(backgroundScope).use { fixture ->
            val session = fixture.prepare()
            fixture.checkpoint(session)
            fixture.store.enqueueProgress(PlaybackProgressReport(
                serverId = ServerId("server-1"), userId = UserId("user-1"), mediaId = MediaId("267876"),
                position = 22.seconds, duration = 600.seconds,
            ), lastPlayedEpochMs = 2_000L)
            fixture.synchronizer().drainOnce()
            val body = fixture.requests.single().body
            assertEquals("220000000", body["PositionTicks"]?.jsonPrimitive?.content)
            assertFalse(body.containsKey("PlaySessionId"))
            assertFalse(body.containsKey("MediaSourceId"))
        }
    }

    private class Fixture(
        private val scope: CoroutineScope,
        startStatus: HttpStatusCode = HttpStatusCode.NoContent,
        progressStatus: HttpStatusCode = HttpStatusCode.NoContent,
    ) : AutoCloseable {
        val token = "fixture-access-token"
        val requests = mutableListOf<CapturedRequest>()
        val logger = RecordingLogger()
        private val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val cache = YanamixCache(database).also { YanamixCache.Schema.create(database) }
        val store = PendingOperationStore(cache, clock = { 1_000L })
        private val settings = MemorySettingsStore()
        private val tokens = MemoryTokenStore()
        private val serverId = ServerId("server-1")
        private val userId = UserId("user-1")
        private val mediaRef = MediaRef(serverId, MediaId("267876"))
        private val transport = HttpClient(MockEngine) {
            install(ContentNegotiation) { json(embyJson) }
            engine {
                addHandler { request ->
                    val path = request.url.encodedPath
                    requests += CapturedRequest(
                        path,
                        embyJson.parseToJsonElement((request.body as TextContent).text).jsonObject,
                    )
                    assertEquals(token, request.headers["X-Emby-Token"])
                    val status = if (path == "/Sessions/Playing") startStatus
                        else if (path == "/Sessions/Playing/Progress") progressStatus else HttpStatusCode.NoContent
                    respond(
                        if (status.value == 400) """{"ResponseStatus":{"Message":"Synthetic server rejection; echoed $token"}}""" else "",
                        status,
                        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            }
        }
        private val datasource = EmbyDatasource(
            logger = logger,
            clientProfile = EmbyClientProfile(deviceId = "test-device", version = "test"),
            clientFactory = { url, profile, _ -> EmbyHttpClient(url, profile, transport) },
        )
        val manager = DefaultPlaybackSessionManager(progressSink = PlaybackProgressSink { report ->
            store.enqueueProgress(report, lastPlayedEpochMs = 1_000L)
            DomainResult.Success(Unit)
        })

        suspend fun prepare(): me.paxton.yanamix.domain.playback.PlaybackSessionRef {
            settings.writeString(
                "emby.servers",
                """{"servers":[{"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"auth-session","userId":"user-1","userName":"Demo"}}]}""",
            )
            tokens.write(RealServerRepository.tokenKey(serverId), token)
            val auth = DatasourceAuthSession(
                sessionId = "auth-session",
                serverId = serverId,
                serverUrl = "https://example.test",
                user = DatasourceUser(userId, "Demo"),
                authState = DatasourceAuthState.Authenticated,
                accessToken = token,
            )
            return assertIs<DomainResult.Success<me.paxton.yanamix.playback.session.PreparedPlaybackSession>>(
                manager.prepare(PlaybackSessionPrepareRequest(
                    ref = mediaRef,
                    userId = userId,
                    media = PlayerMedia(
                        id = mediaRef.mediaId.value,
                        duration = 600.seconds,
                        sources = listOf(PlayerMediaSource("source-1", "https://example.test/video")),
                    ),
                    reporter = datasource.playbackReporter(auth),
                    playSessionId = "play-session-1",
                    mediaSourceId = "source-1",
                )),
            ).value.ref
        }

        suspend fun checkpoint(session: me.paxton.yanamix.domain.playback.PlaybackSessionRef) {
            assertIs<DomainResult.Success<Unit>>(manager.reportProgress(
                session, 178.seconds, PlaybackProgressReportReason.Checkpoint, isPaused = true,
            ))
        }

        fun synchronizer(queue: PendingOperationStore = store) = PendingOperationSynchronizer(
            store = queue,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = object : NetworkMonitor {
                override val state = MutableStateFlow(NetworkState(isOnline = true))
            },
            scope = scope,
            clock = { 1_000L },
            logger = logger,
        )

        fun assertSessionFields(body: JsonObject) {
            assertEquals("play-session-1", body["PlaySessionId"]?.jsonPrimitive?.content)
            assertEquals("source-1", body["MediaSourceId"]?.jsonPrimitive?.content)
        }

        fun assertQueuedProgress(body: JsonObject) {
            assertEquals("267876", body["ItemId"]?.jsonPrimitive?.content)
            assertEquals("1780000000", body["PositionTicks"]?.jsonPrimitive?.content)
            assertEquals("6000000000", body["RunTimeTicks"]?.jsonPrimitive?.content)
            assertEquals("true", body["IsPaused"]?.jsonPrimitive?.content)
            assertSessionFields(body)
        }

        override fun close() {
            transport.close()
            database.close()
        }
    }

    private data class CapturedRequest(val path: String, val body: JsonObject)

    private class RecordingLogger : AppLogger {
        val messages = mutableListOf<String>()
        val contexts = mutableListOf<LogContext?>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            messages += message
            contexts += context
        }
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class MemorySettingsStore : SettingsStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun readString(key: String): String? = values[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }
}

package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.http.content.TextContent
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStartReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.WatchStatus

class EmbyPlaybackReporterTest {
    private val serverId = ServerId("server-1")
    private val userId = UserId("user-1")
    private val mediaId = MediaId("movie-1")

    @Test
    fun reportStartPostsPlayingRequest() = runTest {
        val requests = mutableListOf<CapturedRequest>()
        val reporter = reporterWith(requests = requests)

        val result = reporter.reportStart(
            PlaybackStartReport(
                serverId = serverId,
                userId = userId,
                mediaId = mediaId,
                position = 42.seconds,
                playSessionId = "play-session-1",
                mediaSourceId = "source-1",
            ),
        )

        assertIs<DatasourceResult.Success<Unit>>(result)
        assertEquals(1, requests.size)
        val request = requests.single()
        assertEquals(HttpMethod.Post, request.method)
        assertTrue(request.url.endsWith("/Sessions/Playing"))
        assertTrue(request.body.contains("\"ItemId\":\"movie-1\""))
        assertTrue(request.body.contains("\"PlaySessionId\":\"play-session-1\""))
        assertTrue(request.body.contains("\"MediaSourceId\":\"source-1\""))
        assertTrue(request.body.contains("\"PositionTicks\":420000000"))
        assertTrue(request.authTokenHeader == "token-1")
    }

    @Test
    fun reportStartConvertsFractionalResumePositionToEmbyTicks() = runTest {
        val requests = mutableListOf<CapturedRequest>()
        val reporter = reporterWith(requests = requests)

        val result = reporter.reportStart(
            PlaybackStartReport(
                serverId = serverId,
                userId = userId,
                mediaId = mediaId,
                position = 42.seconds + 123.milliseconds,
                playSessionId = "play-session-1",
                mediaSourceId = "source-1",
            ),
        )

        assertIs<DatasourceResult.Success<Unit>>(result)
        val request = requests.single()
        assertTrue(request.url.endsWith("/Sessions/Playing"))
        assertTrue(request.body.contains("\"PositionTicks\":421230000"))
    }

    @Test
    fun reportProgressPostsProgressRequestWithDurationTicks() = runTest {
        val requests = mutableListOf<CapturedRequest>()
        val reporter = reporterWith(requests = requests)

        val result = reporter.reportProgress(
            PlaybackProgressReport(
                serverId = serverId,
                userId = userId,
                mediaId = mediaId,
                position = 1.minutes,
                duration = 90.minutes,
                isPaused = true,
                playSessionId = "play-session-1",
                mediaSourceId = "source-1",
            ),
        )

        assertIs<DatasourceResult.Success<Unit>>(result)
        val request = requests.single()
        assertEquals(HttpMethod.Post, request.method)
        assertTrue(request.url.endsWith("/Sessions/Playing/Progress"))
        assertTrue(request.body.contains("\"PositionTicks\":600000000"))
        assertTrue(request.body.contains("\"RunTimeTicks\":54000000000"))
        assertTrue(request.body.contains("\"IsPaused\":true"))
    }

    @Test
    fun reportProgressConvertsFractionalSecondDurationsToEmbyTicks() = runTest {
        val requests = mutableListOf<CapturedRequest>()
        val reporter = reporterWith(requests = requests)

        val result = reporter.reportProgress(
            PlaybackProgressReport(
                serverId = serverId,
                userId = userId,
                mediaId = mediaId,
                position = 42.seconds + 123.milliseconds,
                duration = 600.seconds + 500.milliseconds,
                playSessionId = "play-session-1",
                mediaSourceId = "source-1",
            ),
        )

        assertIs<DatasourceResult.Success<Unit>>(result)
        val request = requests.single()
        assertTrue(request.body.contains("\"PositionTicks\":421230000"))
        assertTrue(request.body.contains("\"RunTimeTicks\":6005000000"))
    }

    @Test
    fun reportStopPostsStoppedRequestOnly() = runTest {
        val requests = mutableListOf<CapturedRequest>()
        val reporter = reporterWith(requests = requests)

        val result = reporter.reportStop(
            PlaybackStopReport(
                serverId = serverId,
                userId = userId,
                mediaId = mediaId,
                position = 89.minutes,
                duration = 90.minutes,
                playSessionId = "play-session-1",
                mediaSourceId = "source-1",
            ),
        )

        assertIs<DatasourceResult.Success<Unit>>(result)
        assertEquals(1, requests.size)
        val request = requests.single()
        assertEquals(HttpMethod.Post, request.method)
        assertTrue(request.url.endsWith("/Sessions/Playing/Stopped"))
        assertTrue(!request.url.contains("PlayedItems"))
        assertTrue(request.body.contains("\"PositionTicks\":53400000000"))
    }

    @Test
    fun watchedAndUnwatchedUsePlayedItemsOnly() = runTest {
        val requests = mutableListOf<CapturedRequest>()
        val reporter = reporterWith(requests = requests)

        assertIs<DatasourceResult.Success<Unit>>(
            reporter.reportWatchState(WatchStateReport(serverId, userId, mediaId, WatchStatus.Watched)),
        )
        assertIs<DatasourceResult.Success<Unit>>(
            reporter.reportWatchState(WatchStateReport(serverId, userId, mediaId, WatchStatus.Unwatched)),
        )

        assertEquals(2, requests.size)
        assertEquals(HttpMethod.Post, requests[0].method)
        assertEquals("", requests[0].body)
        assertTrue(requests[0].url.endsWith("/Users/user-1/PlayedItems/movie-1"))
        assertEquals(HttpMethod.Delete, requests[1].method)
        assertEquals("", requests[1].body)
        assertTrue(requests[1].url.endsWith("/Users/user-1/PlayedItems/movie-1"))
        assertTrue(requests.none { it.url.contains("Sessions/Playing") })
    }

    @Test
    fun inProgressWatchStateIsExplicitlyUnsupported() = runTest {
        val requests = mutableListOf<CapturedRequest>()
        val reporter = reporterWith(requests = requests)

        val result = reporter.reportWatchState(WatchStateReport(serverId, userId, mediaId, WatchStatus.InProgress))

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(failure.error)
        assertEquals(0, requests.size)
    }

    @Test
    fun missingTokenReturnsInvalidSessionWithoutRequest() = runTest {
        val requests = mutableListOf<CapturedRequest>()
        val reporter = reporterWith(session = session(accessToken = null), requests = requests)

        val result = reporter.reportStart(PlaybackStartReport(serverId, userId, mediaId, 1.seconds))

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(failure.error)
        assertEquals(0, requests.size)
    }

    @Test
    fun responseFailureIsMappedFromHttpStatus() = runTest {
        val requests = mutableListOf<CapturedRequest>()
        val reporter = reporterWith(status = HttpStatusCode.InternalServerError, requests = requests)

        val result = reporter.reportProgress(PlaybackProgressReport(serverId, userId, mediaId, 1.seconds))

        val failure = assertIs<DatasourceResult.Failure>(result)
        val error = assertIs<DatasourceError.ResponseFailure>(failure.error)
        assertEquals(500, error.statusCode)
        assertEquals(1, requests.size)
    }

    private fun reporterWith(
        session: DatasourceAuthSession = session(),
        status: HttpStatusCode = HttpStatusCode.NoContent,
        requests: MutableList<CapturedRequest>,
    ): EmbyPlaybackReporter = EmbyPlaybackReporter(
        session = session,
        client = EmbyHttpClient(
            rawBaseUrl = session.serverUrl,
            clientProfile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0"),
            ktorClient = HttpClient(MockEngine) {
                install(ContentNegotiation) { json(embyJson) }
                engine {
                    addHandler { request ->
                        requests += CapturedRequest(
                            method = request.method,
                            url = request.url.toString(),
                            body = (request.body as? TextContent)?.text.orEmpty(),
                            authTokenHeader = request.headers["X-Emby-Token"],
                        )
                        respond(
                            content = "{}",
                            status = status,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    }
                }
            },
        ),
        logger = null,
    )

    private fun session(accessToken: String? = "token-1"): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = serverId,
        serverUrl = "https://example.test/emby",
        user = DatasourceUser(userId, "Demo"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = accessToken,
    )

    private data class CapturedRequest(
        val method: HttpMethod,
        val url: String,
        val body: String,
        val authTokenHeader: String?,
    )
}

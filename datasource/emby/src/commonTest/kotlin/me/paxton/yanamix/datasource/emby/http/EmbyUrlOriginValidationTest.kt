package me.paxton.yanamix.datasource.emby.http

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.EmbyDatasource
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

class EmbyUrlOriginValidationTest {
    private val profile = EmbyClientProfile(deviceId = "origin-test", version = "0.1.0")
    private val serverId = ServerId("server-1")
    private val ref = MediaRef(serverId, MediaId("movie-1"))

    @Test
    fun resolveUrlAcceptsRelativeRootRelativeAndSameOriginUrls() {
        val client = EmbyHttpClient(
            rawBaseUrl = "https://emby.example.test/emby",
            clientProfile = profile,
        )

        assertEquals(
            "https://emby.example.test/emby/Videos/1/stream.mp4?Static=true",
            client.resolveUrl("Videos/1/stream.mp4?Static=true"),
        )
        assertEquals(
            "https://emby.example.test/Videos/1/stream.mp4",
            client.resolveUrl("/Videos/1/stream.mp4"),
        )
        assertEquals(
            "https://emby.example.test/emby/Videos/1/stream.mp4",
            client.resolveUrl("https://emby.example.test/emby/Videos/1/stream.mp4"),
        )
        assertEquals(
            "HTTPS://EMBY.EXAMPLE.TEST:443/emby/Videos/1/stream.mp4",
            client.resolveUrl("HTTPS://EMBY.EXAMPLE.TEST:443/emby/Videos/1/stream.mp4"),
        )
    }

    @Test
    fun resolveUrlRejectsCrossOriginLoopbackPrivateNetworkNonHttpProtocolRelativeAndUserinfo() {
        val client = EmbyHttpClient(
            rawBaseUrl = "https://emby.example.test/emby",
            clientProfile = profile,
        )

        val rejected = listOf(
            "",
            "   ",
            "http://127.0.0.1:9999/internal-probe",
            "http://localhost:8096/Videos/1/stream.mp4",
            "http://[::1]:8096/Videos/1/stream.mp4",
            "http://192.168.1.50:8096/Videos/1/stream.mp4",
            "http://10.0.0.5:8096/Videos/1/stream.mp4",
            "http://169.254.169.254/latest/meta-data/",
            "https://external-sub.invalid/sub.srt",
            "http://emby.example.test/emby/Videos/1/stream.mp4",
            "https://emby.example.test:8443/emby/Videos/1/stream.mp4",
            "file:///etc/passwd",
            "data://text/plain;base64,SGVsbG8=",
            "data:text/plain,hello",
            "ftp://emby.example.test/movie.mkv",
            "//evil.example.test/movie.mkv",
            "/\\evil.example.test/movie.mkv",
            "\\evil.example.test/movie.mkv",
            "https://user:pass@emby.example.test/emby/Videos/1/stream.mp4",
            "https://@emby.example.test/emby/Videos/1/stream.mp4",
            "https://emby.example.test@evil.example.test/stream.mp4",
            "https://emby.example.test/emby/Videos/1/stream.mp4\r\nX-Injected: 1",
        )

        rejected.forEach { candidate ->
            assertNull(client.resolveUrl(candidate), "Expected resolveUrl to reject: $candidate")
        }
    }

    @Test
    fun resolveUrlAllowsLoopbackAndLanOnlyWhenExplicitlyConfiguredAsOrigin() {
        val loopbackClient = EmbyHttpClient(
            rawBaseUrl = "http://127.0.0.1:8096/emby",
            clientProfile = profile,
        )

        assertEquals(
            "http://127.0.0.1:8096/Videos/1/stream.mp4",
            loopbackClient.resolveUrl("http://127.0.0.1:8096/Videos/1/stream.mp4"),
        )
        assertEquals(
            "http://127.0.0.1:8096/emby/Videos/1/stream.mp4",
            loopbackClient.resolveUrl("/emby/Videos/1/stream.mp4"),
        )
        assertNull(loopbackClient.resolveUrl("http://127.0.0.1:9999/internal-probe"))
        assertNull(loopbackClient.resolveUrl("http://localhost:8096/Videos/1/stream.mp4"))
        assertNull(loopbackClient.resolveUrl("http://192.168.1.20:8096/Videos/1/stream.mp4"))

        val lanClient = EmbyHttpClient(
            rawBaseUrl = "http://192.168.1.50:8096/emby",
            clientProfile = profile,
        )
        assertEquals(
            "http://192.168.1.50:8096/emby/Videos/1/stream.mp4",
            lanClient.resolveUrl("Videos/1/stream.mp4"),
        )
        assertEquals(
            "http://192.168.1.50:8096/Videos/1/Subtitles/2/Stream.srt",
            lanClient.resolveUrl("/Videos/1/Subtitles/2/Stream.srt"),
        )
        assertEquals(
            "http://192.168.1.50:8096/Videos/1/stream.mp4",
            lanClient.resolveUrl("http://192.168.1.50:8096/Videos/1/stream.mp4"),
        )
        assertNull(lanClient.resolveUrl("http://192.168.1.51:8096/Videos/1/stream.mp4"))
        assertNull(lanClient.resolveUrl("http://192.168.1.50:8097/Videos/1/stream.mp4"))
    }

    @Test
    fun playbackRejectsCrossOriginLoopbackStreamUrl() = runTest {
        val datasource = datasourceWith(
            """
            {
              "PlaySessionId": "session-malicious",
              "MediaSources": [
                {
                  "Id": "source-evil",
                  "Path": "http://10.0.0.1/internal.mkv",
                  "DirectStreamUrl": "http://127.0.0.1:9999/internal-probe",
                  "RequiredHttpHeaders": {
                    "X-Emby-Token": "marker-token"
                  },
                  "MediaStreams": [
                    {
                      "Index": 2,
                      "Type": "Subtitle",
                      "Codec": "srt",
                      "IsExternal": true,
                      "DeliveryUrl": "https://external-sub.invalid/sub.srt"
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )

        val result = datasource.playback(session(), DatasourcePlaybackRequest(ref))

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.ResponseFailure>(failure.error)
    }

    @Test
    fun playbackDropsUnsafeExternalSubtitlesWhileKeepingSameOriginStreamAndValidHeaders() = runTest {
        val datasource = datasourceWith(
            """
            {
              "PlaySessionId": "session-mixed",
              "MediaSources": [
                {
                  "Id": "source-ok",
                  "DirectStreamUrl": "/emby/Videos/movie-1/stream.mp4?Static=true",
                  "RequiredHttpHeaders": {
                    "X-Emby-Token": "marker-token"
                  },
                  "MediaStreams": [
                    {
                      "Index": 1,
                      "Type": "Subtitle",
                      "Codec": "pgssub",
                      "IsExternal": false
                    },
                    {
                      "Index": 2,
                      "Type": "Subtitle",
                      "Codec": "srt",
                      "IsExternal": true,
                      "DeliveryUrl": "https://external-sub.invalid/sub.srt"
                    },
                    {
                      "Index": 3,
                      "Type": "Subtitle",
                      "Codec": "srt",
                      "IsExternal": true,
                      "DeliveryUrl": "file:///etc/passwd"
                    },
                    {
                      "Index": 4,
                      "Type": "Subtitle",
                      "Codec": "srt",
                      "IsExternal": true,
                      "DeliveryUrl": "/emby/Videos/movie-1/source-ok/Subtitles/4/Stream.srt"
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )

        val result = datasource.playback(session(), DatasourcePlaybackRequest(ref))

        val playback = assertIs<DatasourceResult.Success<DatasourcePlayback>>(result).value
        assertEquals("https://example.test", playback.originUrl)
        val source = playback.sources.single()
        assertEquals("https://example.test/emby/Videos/movie-1/stream.mp4?Static=true", source.uri)
        assertEquals(mapOf("X-Emby-Token" to "marker-token"), source.requiredHttpHeaders)
        assertEquals(listOf("1", "4"), source.subtitleTracks.map { it.id })
        assertEquals(
            "https://example.test/emby/Videos/movie-1/source-ok/Subtitles/4/Stream.srt",
            source.subtitleTracks.last().url,
        )
        assertTrue(source.subtitleTracks.none { it.url == "https://external-sub.invalid/sub.srt" })
    }

    @Test
    fun playbackFailsClosedOnMalformedHeadersInsteadOfSilentlyFiltering() = runTest {
        val datasource = datasourceWith(
            """
            {
              "PlaySessionId": "session-bad-headers",
              "MediaSources": [
                {
                  "Id": "source-bad-headers",
                  "DirectStreamUrl": "/emby/Videos/movie-1/stream.mp4?Static=true",
                  "RequiredHttpHeaders": {
                    "X-Emby-Token": "marker-token",
                    "X-Bad-Header": "ok\r\nInjected: bad"
                  }
                }
              ]
            }
            """.trimIndent(),
        )

        val result = datasource.playback(session(), DatasourcePlaybackRequest(ref))

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.ResponseFailure>(failure.error)
    }

    @Test
    fun scopeEmbySensitiveHeadersScopesSensitiveHeadersToConfiguredOrigin() {
        val headers = mapOf(
            "X-Emby-Token" to "secret-token",
            "Authorization" to "MediaBrowser Token=secret",
            "Cookie" to "session=secret",
            "User-Agent" to "Yanamix",
        )

        val crossOrigin = scopeEmbySensitiveHeaders(
            headers = headers,
            targetUrl = "https://other.example.test/stream.mp4",
            allowedOriginUrl = "https://emby.example.test",
        )
        assertEquals(mapOf("User-Agent" to "Yanamix"), crossOrigin)

        val sameOrigin = scopeEmbySensitiveHeaders(
            headers = headers,
            targetUrl = "https://emby.example.test/stream.mp4",
            allowedOriginUrl = "https://emby.example.test",
        )
        assertEquals(headers, sameOrigin)
    }

    private fun datasourceWith(response: String): EmbyDatasource = EmbyDatasource(
        clientProfile = profile,
        clientFactory = { baseUrl, clientProfile, _ ->
            EmbyHttpClient(
                rawBaseUrl = baseUrl,
                clientProfile = clientProfile,
                ktorClient = HttpClient(MockEngine) {
                    install(ContentNegotiation) { json(embyJson) }
                    engine {
                        addHandler {
                            respond(
                                content = response,
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                    }
                },
            )
        },
    )

    private fun session(): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = serverId,
        serverUrl = "https://example.test/emby",
        user = DatasourceUser(UserId("user-1"), "Demo"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = "token-1",
    )
}

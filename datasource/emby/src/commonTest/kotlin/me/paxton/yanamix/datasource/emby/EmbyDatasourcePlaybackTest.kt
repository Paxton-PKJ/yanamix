package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.http.content.TextContent
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

class EmbyDatasourcePlaybackTest {
    private val profile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0")
    private val serverId = ServerId("server-1")
    private val ref = MediaRef(serverId, MediaId("movie-1"))

    @Test
    fun playbackMapsDirectStreamResponse() = runTest {
        var requestedUrl = ""
        var requestedBody = ""
        val datasource = datasourceWith(directPlaybackInfoResponse) { url, body ->
            requestedUrl = url
            requestedBody = body
        }

        val result = datasource.playback(session(), DatasourcePlaybackRequest(ref))

        val success = assertIs<DatasourceResult.Success<me.paxton.yanamix.datasource.api.DatasourcePlayback>>(result)
        val playback = success.value
        assertEquals(serverId, playback.serverId)
        assertEquals("movie-1", playback.mediaId.value)
        assertEquals("play-session-1", playback.playSessionId)
        assertEquals(90, playback.duration?.inWholeMinutes)
        assertEquals(1, playback.sources.size)
        val source = playback.sources.first()
        assertEquals("source-direct:direct", source.id)
        assertEquals("source-direct", source.mediaSourceId)
        assertEquals(PlaybackDelivery.Direct, source.delivery)
        assertEquals("https://example.test/emby/Videos/movie-1/stream.mp4?Static=true&MediaSourceId=source-direct", source.uri)
        assertEquals("mp4", source.container)
        assertEquals("h264", source.videoTracks.first().codec)
        assertEquals(1920, source.videoTracks.first().width)
        assertEquals("aac", source.audioTracks.first().codec)
        assertEquals("English AAC", source.audioTracks.first().displayName)
        assertEquals("srt", source.subtitleTracks.first().codec)
        assertTrue(source.subtitleTracks.first().external)
        assertTrue(requestedUrl.contains("/Items/movie-1/PlaybackInfo"))
        assertTrue(requestedBody.contains("\"UserId\":\"user-1\""))
    }

    @Test
    fun playbackMapsTranscodeResponse() = runTest {
        val datasource = datasourceWith(transcodePlaybackInfoResponse)

        val result = datasource.playback(session(), DatasourcePlaybackRequest(ref))

        val success = assertIs<DatasourceResult.Success<me.paxton.yanamix.datasource.api.DatasourcePlayback>>(result)
        val source = success.value.sources.first()
        assertEquals("source-transcode:transcoded", source.id)
        assertEquals(PlaybackDelivery.Transcoded, source.delivery)
        assertEquals("https://example.test/emby/Videos/movie-1/master.m3u8?MediaSourceId=source-transcode&PlaySessionId=play-session-2", source.uri)
        assertEquals("hls", source.container)
        assertEquals("token-placeholder", source.requiredHttpHeaders["X-Playback-Token"])
    }

    @Test
    fun playbackWithoutTokenReturnsInvalidSession() = runTest {
        val datasource = datasourceWith(directPlaybackInfoResponse)

        val result = datasource.playback(session(accessToken = null), DatasourcePlaybackRequest(ref))

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(failure.error)
    }

    @Test
    fun playbackErrorCodeReturnsResponseFailure() = runTest {
        val datasource = datasourceWith("""{ "ErrorCode": "NoCompatibleStream", "MediaSources": [] }""")

        val result = datasource.playback(session(), DatasourcePlaybackRequest(ref))

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.ResponseFailure>(failure.error)
    }

    private fun datasourceWith(
        response: String,
        onRequest: (url: String, body: String) -> Unit = { _, _ -> },
    ): EmbyDatasource = EmbyDatasource(
        clientProfile = profile,
        clientFactory = { baseUrl, clientProfile, _ ->
            EmbyHttpClient(
                rawBaseUrl = baseUrl,
                clientProfile = clientProfile,
                ktorClient = HttpClient(MockEngine) {
                    install(ContentNegotiation) { json(embyJson) }
                    engine {
                        addHandler { request ->
                            val requestBody = (request.body as? TextContent)?.text.orEmpty()
                            onRequest(request.url.toString(), requestBody)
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

    private fun session(accessToken: String? = "token-1"): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = serverId,
        serverUrl = "https://example.test/emby",
        user = DatasourceUser(UserId("user-1"), "Demo"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = accessToken,
    )

    private companion object {
        const val directPlaybackInfoResponse = """
            {
              "PlaySessionId": "play-session-1",
              "MediaSources": [
                {
                  "Id": "source-direct",
                  "Path": "https://media.example.invalid/movie-1.mkv",
                  "Protocol": "File",
                  "Container": "mp4",
                  "RunTimeTicks": 54000000000,
                  "SupportsDirectPlay": true,
                  "SupportsDirectStream": true,
                  "SupportsTranscoding": false,
                  "DirectStreamUrl": "/emby/Videos/movie-1/stream.mp4?Static=true&MediaSourceId=source-direct",
                  "MediaStreams": [
                    { "Index": 0, "Type": "Video", "Codec": "h264", "Width": 1920, "Height": 1080 },
                    { "Index": 1, "Type": "Audio", "Codec": "aac", "Language": "eng", "DisplayTitle": "English AAC" },
                    { "Index": 2, "Type": "Subtitle", "Codec": "srt", "Language": "eng", "DisplayTitle": "English SRT", "IsExternal": true }
                  ]
                }
              ]
            }
        """

        const val transcodePlaybackInfoResponse = """
            {
              "PlaySessionId": "play-session-2",
              "MediaSources": [
                {
                  "Id": "source-transcode",
                  "Container": "hls",
                  "RunTimeTicks": 54000000000,
                  "SupportsDirectPlay": false,
                  "SupportsDirectStream": false,
                  "SupportsTranscoding": true,
                  "TranscodingUrl": "Videos/movie-1/master.m3u8?MediaSourceId=source-transcode&PlaySessionId=play-session-2",
                  "RequiredHttpHeaders": { "X-Playback-Token": "token-placeholder" },
                  "MediaStreams": [
                    { "Index": 0, "Type": "Video", "Codec": "h264", "Width": 1280, "Height": 720 },
                    { "Index": 1, "Type": "Audio", "Codec": "aac", "Language": "jpn", "DisplayTitle": "Japanese AAC" }
                  ]
                }
              ]
            }
        """
    }
}

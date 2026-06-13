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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.paxton.yanamix.datasource.api.DatasourceAudioCodec
import me.paxton.yanamix.datasource.api.DatasourceAudioPlaybackCapabilities
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceMediaContainer
import me.paxton.yanamix.datasource.api.DatasourceNetworkPlaybackCapabilities
import me.paxton.yanamix.datasource.api.DatasourcePlaybackControlCapabilities
import me.paxton.yanamix.datasource.api.DatasourcePlaybackProfile
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceStreamingProtocol
import me.paxton.yanamix.datasource.api.DatasourceSubtitleDelivery
import me.paxton.yanamix.datasource.api.DatasourceSubtitleFormat
import me.paxton.yanamix.datasource.api.DatasourceSubtitlePlaybackCapabilities
import me.paxton.yanamix.datasource.api.DatasourceSubtitleProfile
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.DatasourceVideoDecoder
import me.paxton.yanamix.datasource.api.DatasourceVideoPlaybackCapabilities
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

        val result = datasource.playback(session(), DatasourcePlaybackRequest(ref, playbackProfile()))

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
        assertEquals("1080p H.264", source.videoTracks.first().displayName)
        assertEquals("aac", source.audioTracks.first().codec)
        assertEquals("English AAC", source.audioTracks.first().displayName)
        assertEquals(true, source.audioTracks.first().isDefault)
        assertEquals("srt", source.subtitleTracks.first().codec)
        assertEquals(true, source.subtitleTracks.first().isDefault)
        assertTrue(source.subtitleTracks.first().external)
        assertEquals(
            "https://example.test/emby/Videos/movie-1/source-direct/Subtitles/2/Stream.srt",
            source.subtitleTracks.first().url,
        )
        assertTrue(requestedUrl.contains("/Items/movie-1/PlaybackInfo"))
        assertTrue(requestedUrl.contains("UserId=user-1"))
        assertTrue(requestedUrl.contains("MaxStreamingBitrate=9223372036854775807"))
        assertTrue(requestedUrl.contains("SubtitleStreamIndex=-1"))
        assertTrue(requestedUrl.contains("EnableDirectPlay=true"))
        assertTrue(requestedUrl.contains("EnableDirectStream=true"))
        assertTrue(requestedUrl.contains("EnableTranscoding=true"))
        assertTrue(requestedUrl.contains("AlwaysBurnInSubtitleWhenTranscoding=false"))
        val requestBody = embyJson.parseToJsonElement(requestedBody).jsonObject
        assertEquals("movie-1", requestBody["Id"]?.jsonPrimitive?.content)
        assertEquals("user-1", requestBody["UserId"]?.jsonPrimitive?.content)
        assertEquals("9223372036854775807", requestBody["MaxStreamingBitrate"]?.jsonPrimitive?.content)
        assertEquals("-1", requestBody["SubtitleStreamIndex"]?.jsonPrimitive?.content)
        assertEquals("true", requestBody["EnableDirectPlay"]?.jsonPrimitive?.content)
        assertEquals("true", requestBody["EnableDirectStream"]?.jsonPrimitive?.content)
        assertEquals("true", requestBody["EnableTranscoding"]?.jsonPrimitive?.content)
        assertEquals("false", requestBody["AlwaysBurnInSubtitleWhenTranscoding"]?.jsonPrimitive?.content)
        val deviceProfile = assertNotNull(requestBody["DeviceProfile"]?.jsonObject)
        val directPlayProfile = deviceProfile["DirectPlayProfiles"]?.jsonArray?.single()?.jsonObject
        assertEquals("mkv,mp4", directPlayProfile?.get("Container")?.jsonPrimitive?.content)
        assertEquals("h264,hevc", directPlayProfile?.get("VideoCodec")?.jsonPrimitive?.content)
        assertEquals("aac,dts,flac,opus,vorbis", directPlayProfile?.get("AudioCodec")?.jsonPrimitive?.content)
        val transcodingProfile = deviceProfile["TranscodingProfiles"]?.jsonArray?.single()?.jsonObject
        assertEquals("hls", transcodingProfile?.get("Protocol")?.jsonPrimitive?.content)
        assertEquals("Auto", transcodingProfile?.get("TranscodeSeekInfo")?.jsonPrimitive?.content)
        val subtitleProfiles = deviceProfile["SubtitleProfiles"]?.jsonArray.orEmpty()
        assertTrue(subtitleProfiles.any { subtitle ->
            val profile = subtitle.jsonObject
            profile["Format"]?.jsonPrimitive?.content == "pgssub" &&
                profile["Method"]?.jsonPrimitive?.content == "Embed"
        })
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
    fun playbackKeepsDirectSourceBeforeTranscodedSourceWhenBothAreReturned() = runTest {
        val datasource = datasourceWith(directAndTranscodedPlaybackInfoResponse)

        val result = datasource.playback(session(), DatasourcePlaybackRequest(ref, playbackProfile()))

        val success = assertIs<DatasourceResult.Success<me.paxton.yanamix.datasource.api.DatasourcePlayback>>(result)
        assertEquals(2, success.value.sources.size)
        assertEquals("source-both:direct", success.value.sources[0].id)
        assertEquals(PlaybackDelivery.Direct, success.value.sources[0].delivery)
        assertEquals("pgssub", success.value.sources[0].subtitleTracks.single().codec)
        assertEquals(false, success.value.sources[0].subtitleTracks.single().external)
        assertEquals("source-both:transcoded", success.value.sources[1].id)
        assertEquals(PlaybackDelivery.Transcoded, success.value.sources[1].delivery)
    }

    @Test
    fun playbackKeepsSubtitleTitleSeparateFromDisplayTitle() = runTest {
        val datasource = datasourceWith(subtitleTitlePlaybackInfoResponse)

        val result = datasource.playback(session(), DatasourcePlaybackRequest(ref, playbackProfile()))

        val success = assertIs<DatasourceResult.Success<me.paxton.yanamix.datasource.api.DatasourcePlayback>>(result)
        val subtitles = success.value.sources.single().subtitleTracks
        assertEquals(
            listOf(
                "English (默认 PGSSUB)",
                "Chinese Simplified (PGSSUB)",
                "Chinese Simplified (PGSSUB)",
                "Chinese Simplified (PGSSUB)",
                "Chinese Simplified (PGSSUB)",
                "Chinese Simplified (PGSSUB)",
            ),
            subtitles.map { it.displayName },
        )
        assertEquals(
            listOf("英文", "六区简中", "简中", "繁中", "简英", "繁英"),
            subtitles.map { it.title },
        )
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
                    { "Index": 0, "Type": "Video", "Codec": "h264", "Width": 1920, "Height": 1080, "DisplayTitle": "1080p H.264" },
                    { "Index": 1, "Type": "Audio", "Codec": "aac", "Language": "eng", "DisplayTitle": "English AAC", "IsDefault": true },
                    {
                      "Index": 2,
                      "Type": "Subtitle",
                      "Codec": "srt",
                      "Language": "eng",
                      "DisplayTitle": "English SRT",
                      "IsDefault": true,
                      "IsExternal": true,
                      "DeliveryUrl": "/emby/Videos/movie-1/source-direct/Subtitles/2/Stream.srt",
                      "DeliveryMethod": "External"
                    }
                  ]
                }
              ]
            }
        """

        fun playbackProfile(): DatasourcePlaybackProfile = DatasourcePlaybackProfile(
            containers = setOf(
                DatasourceMediaContainer.Mkv,
                DatasourceMediaContainer.Mp4,
            ),
            video = DatasourceVideoPlaybackCapabilities(
                decoders = setOf(
                    DatasourceVideoDecoder.H264,
                    DatasourceVideoDecoder.Hevc10Bit,
                ),
            ),
            audio = DatasourceAudioPlaybackCapabilities(
                decoders = setOf(
                    DatasourceAudioCodec.Aac,
                    DatasourceAudioCodec.Dts,
                    DatasourceAudioCodec.Flac,
                    DatasourceAudioCodec.Opus,
                    DatasourceAudioCodec.Vorbis,
                ),
            ),
            subtitles = DatasourceSubtitlePlaybackCapabilities(
                profiles = setOf(
                    DatasourceSubtitleProfile(
                        DatasourceSubtitleFormat.Srt,
                        setOf(DatasourceSubtitleDelivery.Embedded, DatasourceSubtitleDelivery.ExternalUrl),
                    ),
                    DatasourceSubtitleProfile(
                        DatasourceSubtitleFormat.Pgs,
                        setOf(DatasourceSubtitleDelivery.Embedded),
                    ),
                ),
            ),
            network = DatasourceNetworkPlaybackCapabilities(
                protocols = setOf(
                    DatasourceStreamingProtocol.Http,
                    DatasourceStreamingProtocol.Https,
                    DatasourceStreamingProtocol.Hls,
                ),
                supportsCustomHttpHeaders = true,
                supportsRangeSeek = true,
            ),
            controls = DatasourcePlaybackControlCapabilities(
                supportsSeek = true,
                supportsResume = true,
            ),
        )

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

        const val directAndTranscodedPlaybackInfoResponse = """
            {
              "PlaySessionId": "play-session-3",
              "MediaSources": [
                {
                  "Id": "source-both",
                  "Container": "mkv",
                  "RunTimeTicks": 54000000000,
                  "SupportsDirectPlay": true,
                  "SupportsDirectStream": true,
                  "SupportsTranscoding": true,
                  "DirectStreamUrl": "/emby/Videos/movie-1/stream.mkv?Static=true&MediaSourceId=source-both",
                  "TranscodingUrl": "Videos/movie-1/master.m3u8?MediaSourceId=source-both&PlaySessionId=play-session-3",
                  "MediaStreams": [
                    { "Index": 0, "Type": "Video", "Codec": "hevc", "Width": 3840, "Height": 2160 },
                    { "Index": 1, "Type": "Audio", "Codec": "dts", "Language": "eng", "DisplayTitle": "English DTS" },
                    {
                      "Index": 2,
                      "Type": "Subtitle",
                      "Codec": "pgssub",
                      "Language": "zho",
                      "DisplayTitle": "Chinese PGS",
                      "IsExternal": false,
                      "DeliveryMethod": "Embed"
                    }
                  ]
                }
              ]
            }
        """

        const val subtitleTitlePlaybackInfoResponse = """
            {
              "PlaySessionId": "play-session-4",
              "MediaSources": [
                {
                  "Id": "source-subtitles",
                  "Container": "mkv",
                  "RunTimeTicks": 54000000000,
                  "SupportsDirectPlay": true,
                  "SupportsDirectStream": true,
                  "SupportsTranscoding": false,
                  "DirectStreamUrl": "/emby/Videos/movie-1/stream.mkv?Static=true&MediaSourceId=source-subtitles",
                  "MediaStreams": [
                    { "Index": 0, "Type": "Video", "Codec": "hevc", "Width": 3840, "Height": 2160 },
                    { "Index": 1, "Type": "Audio", "Codec": "dts", "Language": "eng", "DisplayTitle": "English DTS" },
                    { "Index": 2, "Type": "Subtitle", "Codec": "pgssub", "Language": "eng", "Title": "英文", "DisplayTitle": "English (默认 PGSSUB)", "IsExternal": false, "DeliveryMethod": "Embed" },
                    { "Index": 3, "Type": "Subtitle", "Codec": "pgssub", "Language": "zho", "Title": "六区简中", "DisplayTitle": "Chinese Simplified (PGSSUB)", "IsExternal": false, "DeliveryMethod": "Embed" },
                    { "Index": 4, "Type": "Subtitle", "Codec": "pgssub", "Language": "zho", "Title": "简中", "DisplayTitle": "Chinese Simplified (PGSSUB)", "IsExternal": false, "DeliveryMethod": "Embed" },
                    { "Index": 5, "Type": "Subtitle", "Codec": "pgssub", "Language": "zho", "Title": "繁中", "DisplayTitle": "Chinese Simplified (PGSSUB)", "IsExternal": false, "DeliveryMethod": "Embed" },
                    { "Index": 6, "Type": "Subtitle", "Codec": "pgssub", "Language": "zho", "Title": "简英", "DisplayTitle": "Chinese Simplified (PGSSUB)", "IsExternal": false, "DeliveryMethod": "Embed" },
                    { "Index": 7, "Type": "Subtitle", "Codec": "pgssub", "Language": "zho", "Title": "繁英", "DisplayTitle": "Chinese Simplified (PGSSUB)", "IsExternal": false, "DeliveryMethod": "Embed" }
                  ]
                }
              ]
            }
        """
    }
}

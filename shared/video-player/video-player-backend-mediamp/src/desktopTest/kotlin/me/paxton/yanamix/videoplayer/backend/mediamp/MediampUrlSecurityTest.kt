package me.paxton.yanamix.videoplayer.backend.mediamp

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackProfile
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.playback.resolver.DefaultPlaybackResolver
import me.paxton.yanamix.playback.resolver.PlaybackPreference
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.openani.mediamp.InternalForInheritanceMediampApi
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.MediampPlayer
import org.openani.mediamp.PlaybackEvent
import org.openani.mediamp.PlaybackState
import org.openani.mediamp.PlayerState as MediampState
import org.openani.mediamp.features.PlayerFeatures
import org.openani.mediamp.features.buildPlayerFeatures
import org.openani.mediamp.metadata.MediaProperties
import org.openani.mediamp.source.MediaData
import org.openani.mediamp.source.UriMediaData

class MediampUrlSecurityTest {
    @Test
    fun buildMediampLoadSessionRejectsUnsafeSourceUris() {
        val unsafeUris = listOf(
            "",
            "file://evil.example.test/share/video.mkv",
            "file:////evil.example.test/share/video.mkv",
            "file:///\\evil.example.test\\share\\video.mkv",
            "file:///",
            "av://lavfi:",
            "av://other:source",
            "lavfi://testsrc2",
            "mpv://test",
            "javascript:alert(1)",
            "content://media/external/video/1",
            "smb://evil.example.test/share/video.mkv",
            "data://text/plain;base64,SGVsbG8=",
            "ftp://emby.example.test/video.mkv",
            "//evil.example.test/video.mkv",
            "https://user:pass@emby.example.test/video.mkv",
            "https://emby.example.test/video.mkv\r\nX-Injected: 1",
        )

        unsafeUris.forEach { uri ->
            val source = PlayerMediaSource(id = "src-bad", uri = uri)
            val media = PlayerMedia(id = "m-bad", sources = listOf(source))
            assertFailsWith<IllegalArgumentException>("Expected rejection for source URI: $uri") {
                buildMediampLoadSession(media, source, startPosition = null)
            }
        }
    }

    @Test
    fun buildMediampLoadSessionFiltersUnsafeExternalSubtitlesAndRejectsMalformedHeaders() {
        val embedded = PlayerSubtitleTrack(id = "1", language = "zho")
        val sameOrigin = PlayerSubtitleTrack(
            id = "2",
            language = "eng",
            url = "https://emby.example.test/sub.srt",
            isExternal = true,
        )
        val crossOrigin = PlayerSubtitleTrack(
            id = "3",
            language = "eng",
            url = "https://external-sub.invalid/sub.srt",
            isExternal = true,
        )
        val loopback = PlayerSubtitleTrack(
            id = "4",
            language = "eng",
            url = "http://127.0.0.1:9999/sub.srt",
            isExternal = true,
        )
        val privateIp = PlayerSubtitleTrack(
            id = "5",
            language = "eng",
            url = "http://192.168.1.50/sub.srt",
            isExternal = true,
        )
        val fileUri = PlayerSubtitleTrack(
            id = "6",
            language = "eng",
            url = "file:///etc/passwd",
            isExternal = true,
        )
        val source = PlayerMediaSource(
            id = "src-1",
            uri = "https://emby.example.test/Videos/1/stream.mp4",
            tracks = PlayerTracks(subtitles = listOf(embedded, sameOrigin, crossOrigin, loopback, privateIp, fileUri)),
            selectedTracks = SelectedTrackState(subtitleTrackId = "3", sourceId = "src-1"),
            requiredHttpHeaders = mapOf(
                "X-Emby-Token" to "valid-token",
            ),
        )
        val media = PlayerMedia(id = "m-1", sources = listOf(source))

        val session = buildMediampLoadSession(media, source, startPosition = null)

        assertEquals(listOf(sameOrigin), session.externalSubtitles)
        assertEquals(listOf("1", "2"), session.tracks.subtitles.map { it.id })
        assertEquals(null, session.selectedTracks.subtitleTrackId)
        assertEquals(mapOf("X-Emby-Token" to "valid-token"), session.httpHeaders)

        // Malformed or comma-bearing non-UA/Referer headers must fail closed instead of being silently filtered.
        val badHeaderMaps = listOf(
            mapOf("X-Emby-Token" to "valid-token", "X-Bad" to "v1\r\nInjected: bad"),
            mapOf("Invalid Header" to "v2"),
            mapOf("X-Custom" to "a,b"),
        )
        badHeaderMaps.forEach { badHeaders ->
            val badSource = source.copy(requiredHttpHeaders = badHeaders)
            assertFailsWith<IllegalArgumentException> {
                buildMediampLoadSession(PlayerMedia(id = "m-bad", sources = listOf(badSource)), badSource, startPosition = null)
            }
        }
    }

    @Test
    fun desktopPlayerRejectsInvalidSourceBeforeSetMediaDataAndGuardsAddExternalSubtitle() = runBlocking {
        val fake = SecurityFakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        try {
            val badSource = PlayerMediaSource(id = "bad", uri = "ftp://emby.example.test/video.mkv")
            val loadResult = player.load(PlayerMedia(id = "m-bad", sources = listOf(badSource)), startPosition = null)
            val failure = assertIs<PlayerResult.Failure>(loadResult)
            assertIs<PlayerError.MediaLoadFailed>(failure.error)
            assertTrue(fake.setMediaDataCalls.isEmpty(), "setMediaData must not be called for invalid source URI")

            val sourceUri = "https://emby.example.test/Videos/1/stream.mp4"
            val unsafeSubtitles = listOf(
                "https://external-sub.invalid/sub.srt",
                "http://127.0.0.1:9999/sub.srt",
                "http://192.168.1.50/sub.srt",
                "file:///etc/passwd",
                "data://text/plain,hello",
                "ftp://emby.example.test/sub.srt",
                "//evil.test/sub.srt",
                "https://user:pass@emby.example.test/sub.srt",
            )
            unsafeSubtitles.forEach { badSubUrl ->
                assertFalse(
                    player.addExternalSubtitle(badSubUrl, sourceUri, title = "Sub", language = "eng", select = true),
                    "Expected addExternalSubtitle to reject $badSubUrl",
                )
            }
            assertTrue(fake.fakeHandle.commandCalls.isEmpty(), "sub-add must not be invoked for unsafe subtitle URLs")

            assertTrue(
                player.addExternalSubtitle(
                    url = "https://emby.example.test/Videos/1/Subtitles/2/Stream.srt",
                    sourceUri = sourceUri,
                    title = "English",
                    language = "eng",
                    select = true,
                ),
            )
            assertEquals(1, fake.fakeHandle.commandCalls.size)
            assertEquals("sub-add", fake.fakeHandle.commandCalls.single().first())
        } finally {
            player.release()
            fake.shutdown()
        }
    }

    @Test
    fun desktopPlayerClearsMpvHttpHeaderFieldsOnHeaderlessCrossOriginAndTeardown() = runBlocking {
        val fake = SecurityFakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        try {
            val originAWithHeaders = PlayerMedia(
                id = "m1",
                sources = listOf(
                    PlayerMediaSource(
                        id = "s1",
                        uri = "https://emby-a.example.test/Videos/1/stream.mp4",
                        requiredHttpHeaders = mapOf("X-Emby-Token" to "token-a"),
                    ),
                ),
            )
            assertIs<PlayerResult.Success<Unit>>(player.load(originAWithHeaders, startPosition = null))
            val clearsAfterFirst = fake.fakeHandle.headerFieldClearCount()
            assertEquals(0, clearsAfterFirst, "First authenticated load does not need a pre-clear")

            // Cross-origin load with headers must clear global http-header-fields first.
            val originBWithHeaders = PlayerMedia(
                id = "m2",
                sources = listOf(
                    PlayerMediaSource(
                        id = "s2",
                        uri = "https://emby-b.example.test/Videos/2/stream.mp4",
                        requiredHttpHeaders = mapOf("X-Emby-Token" to "token-b"),
                    ),
                ),
            )
            assertIs<PlayerResult.Success<Unit>>(player.load(originBWithHeaders, startPosition = null))
            val clearsAfterCrossOrigin = fake.fakeHandle.headerFieldClearCount()
            assertTrue(clearsAfterCrossOrigin > clearsAfterFirst, "Cross-origin load must clear http-header-fields")

            // Headerless load on same origin must also clear global http-header-fields.
            val originBHeaderless = PlayerMedia(
                id = "m3",
                sources = listOf(
                    PlayerMediaSource(
                        id = "s3",
                        uri = "https://emby-b.example.test/Videos/3/stream.mp4",
                        requiredHttpHeaders = emptyMap(),
                    ),
                ),
            )
            assertIs<PlayerResult.Success<Unit>>(player.load(originBHeaderless, startPosition = null))
            val clearsAfterHeaderless = fake.fakeHandle.headerFieldClearCount()
            assertTrue(clearsAfterHeaderless > clearsAfterCrossOrigin, "Headerless load must clear http-header-fields")

            // stop() must clear global http-header-fields.
            assertIs<PlayerResult.Success<Unit>>(player.stop())
            val clearsAfterStop = fake.fakeHandle.headerFieldClearCount()
            assertTrue(clearsAfterStop > clearsAfterHeaderless, "stop() must clear http-header-fields")

            // release() must clear global http-header-fields before close.
            assertIs<PlayerResult.Success<Unit>>(player.release())
            val clearsAfterRelease = fake.fakeHandle.headerFieldClearCount()
            assertTrue(clearsAfterRelease > clearsAfterStop, "release() must clear http-header-fields")
        } finally {
            fake.shutdown()
        }
    }

    @Test
    fun endToEndMockEmbyServerRejectsCrossOriginLoopbackAndThirdPartySubtitle() = runBlocking {
        var responseBody = """
            {
              "PlaySessionId": "play-e2e-1",
              "MediaSources": [
                {
                  "Id": "source-evil",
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
        """.trimIndent()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val bytes = responseBody.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val app = koinApplication {
            modules(
                module { single<SettingsStore> { InMemorySettingsStore() } },
                embyDatasourceModule(version = "test"),
            )
        }
        try {
            val datasource = app.koin.get<MediaDatasource>()
            val serverId = ServerId("server-e2e")
            val ref = MediaRef(serverId, MediaId("movie-e2e"))
            val origin = "http://127.0.0.1:${server.address.port}"
            val session = DatasourceAuthSession(
                sessionId = "session-e2e",
                serverId = serverId,
                serverUrl = origin,
                user = DatasourceUser(UserId("user-1"), "Demo"),
                authState = DatasourceAuthState.Authenticated,
                accessToken = "session-token",
            )

            // 1) Cross-origin loopback DirectStreamUrl (port 9999 != mock server port) is rejected.
            val maliciousResult = datasource.playback(session, DatasourcePlaybackRequest(ref, DatasourcePlaybackProfile()))
            val failure = assertIs<DatasourceResult.Failure>(maliciousResult)
            assertIs<DatasourceError.ResponseFailure>(failure.error)

            // 2) Same-origin stream with third-party subtitle: stream succeeds, third-party subtitle is dropped.
            responseBody = """
                {
                  "PlaySessionId": "play-e2e-2",
                  "MediaSources": [
                    {
                      "Id": "source-mixed",
                      "DirectStreamUrl": "/Videos/movie-e2e/stream.mp4?Static=true",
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
            """.trimIndent()

            val mixedResult = datasource.playback(session, DatasourcePlaybackRequest(ref, DatasourcePlaybackProfile()))
            val playback = assertIs<DatasourceResult.Success<DatasourcePlayback>>(mixedResult).value
            val resolved = DefaultPlaybackResolver().resolve(
                playback = playback,
                preference = PlaybackPreference(),
                capabilities = mediampWindowsCapabilities(),
                userSelection = null,
            )
            val media = assertIs<DomainResult.Success<PlayerMedia>>(resolved).value
            val source = media.sources.single()
            val loadSession = buildMediampLoadSession(media, source, startPosition = null)

            val loopbackReached = loadSession.uri == "http://127.0.0.1:9999/internal-probe"
            val thirdPartySubReached = loadSession.externalSubtitles.firstOrNull()?.url == "https://external-sub.invalid/sub.srt"
            check(!(loopbackReached || thirdPartySubReached))
            assertEquals("$origin/Videos/movie-e2e/stream.mp4?Static=true", loadSession.uri)
            assertEquals("marker-token", loadSession.httpHeaders["X-Emby-Token"])
            assertTrue(loadSession.externalSubtitles.isEmpty())
        } finally {
            app.close()
            server.stop(0)
        }
    }

    @Test
    fun desktopPlayerAllowsLocalFileAndLavfiSourcesWithoutHttpHeadersAndGuardsSubtitles() = runBlocking {
        val fake = SecurityFakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        try {
            // 1) Authenticated HTTP source followed by local file:// source clears headers and strips requiredHttpHeaders.
            val httpSource = PlayerMediaSource(
                id = "http-src",
                uri = "https://emby.example.test/Videos/1/stream.mp4",
                requiredHttpHeaders = mapOf("X-Emby-Token" to "secret-token"),
            )
            val fileSource = PlayerMediaSource(
                id = "file-src",
                uri = "file:///C:/fixtures/sample.mp4",
                requiredHttpHeaders = mapOf("X-Emby-Token" to "must-be-stripped"),
            )
            val mixed = PlayerMedia(id = "mixed", sources = listOf(httpSource, fileSource))

            assertIs<PlayerResult.Success<Unit>>(player.load(mixed, startPosition = null))
            val clearsBeforeFile = fake.fakeHandle.headerFieldClearCount()

            assertIs<PlayerResult.Success<Unit>>(player.selectSource("file-src"))
            assertTrue(
                fake.fakeHandle.headerFieldClearCount() > clearsBeforeFile,
                "Switching from HTTP to file:// must clear http-header-fields",
            )
            val fileMediaData = fake.setMediaDataCalls.last()
            assertEquals("file:///C:/fixtures/sample.mp4", fileMediaData.uri)
            assertTrue(fileMediaData.headers.isEmpty(), "Local file:// source must never carry HTTP headers")

            // 2) Synthetic av://lavfi: source with local external subtitle path (Windows & POSIX) succeeds,
            //    while network/unsafe subtitle URLs on a synthetic source are rejected.
            val localWinSub = PlayerSubtitleTrack(
                id = "sub-win",
                language = "zho",
                url = "C:\\Users\\runneradmin\\AppData\\Local\\Temp\\probe.srt",
                isExternal = true,
            )
            val networkSub = PlayerSubtitleTrack(
                id = "sub-net",
                language = "eng",
                url = "https://evil.example.test/sub.srt",
                isExternal = true,
            )
            val lavfiSource = PlayerMediaSource(
                id = "lavfi-src",
                uri = "av://lavfi:testsrc2=duration=30:size=640x360:rate=30",
                tracks = PlayerTracks(subtitles = listOf(localWinSub, networkSub)),
                selectedTracks = SelectedTrackState(sourceId = "lavfi-src", subtitleTrackId = "sub-win"),
                requiredHttpHeaders = mapOf("Authorization" to "Bearer must-be-stripped"),
            )
            val lavfiMedia = PlayerMedia(id = "lavfi", sources = listOf(lavfiSource))
            val lavfiSession = buildMediampLoadSession(lavfiMedia, lavfiSource, startPosition = null)
            assertTrue(lavfiSession.httpHeaders.isEmpty(), "av://lavfi: source must never carry HTTP headers")
            assertEquals(listOf(localWinSub), lavfiSession.externalSubtitles)
            assertEquals("sub-win", lavfiSession.selectedTracks.subtitleTrackId)
            assertIs<PlayerResult.Success<Unit>>(player.load(lavfiMedia, startPosition = null))

            assertTrue(
                player.addExternalSubtitle(
                    url = localWinSub.url!!,
                    sourceUri = lavfiSource.uri,
                    title = "probe",
                    language = "zho",
                    select = true,
                ),
            )
            assertFalse(
                player.addExternalSubtitle(
                    url = "https://evil.example.test/sub.srt",
                    sourceUri = lavfiSource.uri,
                    title = "evil",
                    language = "eng",
                    select = true,
                ),
            )
            listOf(
                "file:////evil.example.test/share/sub.srt",
                "file:///\\evil.example.test\\share\\sub.srt",
                "\\\\evil.example.test\\share\\sub.srt",
                "/\\evil.example.test\\share\\sub.srt",
                "smb://evil.example.test/share/sub.srt",
            ).forEach { uncOrRemoteSub ->
                assertFalse(
                    player.addExternalSubtitle(
                        url = uncOrRemoteSub,
                        sourceUri = lavfiSource.uri,
                        title = "unc-sub",
                        language = "eng",
                        select = true,
                    ),
                    "Synthetic/local source must reject UNC or remote subtitle path: $uncOrRemoteSub",
                )
            }
            assertFalse(
                player.addExternalSubtitle(
                    url = localWinSub.url!!,
                    sourceUri = httpSource.uri,
                    title = "local-on-http",
                    language = "zho",
                    select = true,
                ),
                "HTTP source must never load a local filesystem subtitle path",
            )
        } finally {
            player.release()
            fake.shutdown()
        }
    }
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

private class SecurityFakeDesktopMpvHandle : DesktopMpvHandle {
    val setPropertyCalls = CopyOnWriteArrayList<Pair<String, String>>()
    val commandCalls = CopyOnWriteArrayList<List<String>>()

    override fun getPropertyString(name: String): String? = null

    override fun setPropertyString(name: String, value: String): Boolean {
        setPropertyCalls.add(name to value)
        return true
    }

    override fun command(vararg args: String): Boolean {
        commandCalls.add(args.toList())
        return true
    }

    fun headerFieldClearCount(): Int = setPropertyCalls.count { (name, value) ->
        name == "http-header-fields" && value.isEmpty()
    }
}

@OptIn(InternalForInheritanceMediampApi::class)
private class SecurityFakeMediampPlayer : MediampPlayer {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "security-fake-mediamp-${System.nanoTime()}").apply { isDaemon = true }
    }
    override val mainDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    val fakeHandle = SecurityFakeDesktopMpvHandle()
    override val impl: Any get() = fakeHandle

    override val state: StateFlow<MediampState> =
        MutableStateFlow(MediampState(MediaStatus.Idle, playWhenReady = false, isBuffering = false)).asStateFlow()
    override val events: SharedFlow<PlaybackEvent> = MutableSharedFlow<PlaybackEvent>(extraBufferCapacity = 16).asSharedFlow()
    override val mediaData: StateFlow<MediaData?> = MutableStateFlow<MediaData?>(null).asStateFlow()
    override val mediaProperties: StateFlow<MediaProperties?> = MutableStateFlow<MediaProperties?>(null).asStateFlow()
    override val currentPositionMillis: StateFlow<Long> = MutableStateFlow(0L).asStateFlow()
    override val playbackProgress: Flow<Float> = emptyFlow()
    override val features: PlayerFeatures = buildPlayerFeatures {}

    @Suppress("DEPRECATION")
    @Deprecated("Legacy state")
    override val playbackState: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.CREATED)

    val setMediaDataCalls = CopyOnWriteArrayList<UriMediaData>()

    override suspend fun setMediaData(data: MediaData, playWhenReady: Boolean, startPositionMillis: Long) {
        (data as? UriMediaData)?.let(setMediaDataCalls::add)
    }

    override fun play() = Unit
    override fun pause() = Unit
    override fun stopPlayback() = Unit
    override fun seekTo(positionMillis: Long) = Unit
    override fun close() = Unit

    fun shutdown() {
        executor.shutdownNow()
    }
}

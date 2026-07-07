package me.paxton.yanamix.videoplayer.backend.mpv

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.awt.Canvas
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.DesktopChildWindowPlayerSurface
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

class WindowsMpvEngineTest {
    @Test
    fun windowsFactoryCreatesNativeEngine() {
        val factory = WindowsMpvEngineFactory(
            nativeApiProvider = WindowsMpvNativeApiProvider { Result.success(RecordingWindowsMpvNativeApi()) },
            hwndProvider = WindowsHwndProvider { Result.success(TestHwnd) },
        )

        assertEquals(windowsMpvRuntimeProfile(), factory.runtimeProfile)
        assertIs<WindowsMpvEngine>(factory.createEngine())
    }

    @Test
    fun loadIsQueuedUntilDesktopChildWindowSurfaceBinds() = runTest {
        val api = RecordingWindowsMpvNativeApi()
        val engine = testEngine(api)

        assertIs<MpvEngineResult.Success<Unit>>(engine.initialize())
        assertIs<MpvEngineResult.Success<Unit>>(engine.load(loadRequest()))

        assertEquals(emptyList(), api.asyncCommands)

        val bindResult = engine.bindSurface(PlayerSurfaceRequest(DesktopChildWindowPlayerSurface(Canvas())))

        assertIs<MpvEngineResult.Success<*>>(bindResult)
        assertEquals(TestHwnd, api.int64Options.last { it.first == "wid" }.second)
        assertEquals(
            listOf(listOf("loadfile", "https://media.example.invalid/movie.mkv", "replace")),
            api.asyncCommands,
        )
        assertEquals("yes", api.properties.last { it.first == "pause" }.second)

        assertIs<MpvEngineResult.Success<Unit>>(engine.release())
    }

    @Test
    fun bindSurfaceSetsWidAndRequestsLogsBeforeCoreInitialize() = runTest {
        val api = RecordingWindowsMpvNativeApi()
        val engine = testEngine(api)

        assertIs<MpvEngineResult.Success<Unit>>(engine.initialize())
        assertEquals(emptyList(), api.requestedLogLevels)
        assertIs<MpvEngineResult.Success<*>>(
            engine.bindSurface(PlayerSurfaceRequest(DesktopChildWindowPlayerSurface(Canvas()))),
        )

        assertEquals(listOf("info"), api.requestedLogLevels)
        assertTrue(api.calls.indexOf("option:wid") < api.calls.indexOf("initialize"))
        assertTrue(api.calls.indexOf("request-log:info") < api.calls.indexOf("initialize"))

        assertIs<MpvEngineResult.Success<Unit>>(engine.release())
    }

    @Test
    fun rebindingNewDesktopHwndReselectsVideoWhenVoIsNotConfigured() = runTest {
        val api = RecordingWindowsMpvNativeApi()
        val hwnds = ArrayDeque(listOf(111L, 222L))
        val engine = WindowsMpvEngine(
            nativeApiProvider = WindowsMpvNativeApiProvider { Result.success(api) },
            hwndProvider = WindowsHwndProvider { Result.success(hwnds.removeFirst()) },
        )
        val request = loadRequest(
            tracks = PlayerTracks(video = listOf(PlayerVideoTrack(id = "1", codec = "h264"))),
            selectedTracks = SelectedTrackState(videoTrackId = "1", sourceId = "source-1"),
        )

        assertIs<MpvEngineResult.Success<Unit>>(engine.initialize())
        assertIs<MpvEngineResult.Success<Unit>>(engine.load(request))
        assertIs<MpvEngineResult.Success<*>>(
            engine.bindSurface(PlayerSurfaceRequest(DesktopChildWindowPlayerSurface(Canvas()))),
        )

        assertEquals(emptyList(), api.properties.filter { it.first == "vid" })

        assertIs<MpvEngineResult.Success<*>>(
            engine.bindSurface(PlayerSurfaceRequest(DesktopChildWindowPlayerSurface(Canvas()))),
        )

        assertEquals(listOf(111L), api.int64Options.filter { it.first == "wid" }.map { it.second })
        assertEquals("222", api.properties.last { it.first == "wid" }.second)
        assertEquals("1", api.properties.last { it.first == "vid" }.second)

        assertIs<MpvEngineResult.Success<Unit>>(engine.release())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun propertyEventsConvertMpvSecondDoublesToPlayerPositionDuration() = runTest {
        val api = RecordingWindowsMpvNativeApi()
        val engine = testEngine(
            api = api,
            scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        )
        val positionEvent = async {
            engine.events.first { it is MpvEngineEvent.Position }
        }

        advanceUntilIdle()
        assertIs<MpvEngineResult.Success<Unit>>(engine.initialize())
        assertIs<MpvEngineResult.Success<*>>(
            engine.bindSurface(PlayerSurfaceRequest(DesktopChildWindowPlayerSurface(Canvas()))),
        )
        advanceUntilIdle()

        api.emit(
            WindowsMpvNativeEvent(
                eventId = WindowsMpvConstants.EventPropertyChange,
                error = 0,
                replyUserdata = 2L,
                data = WindowsMpvNativeEventData.PropertyChange(
                    name = "duration",
                    format = WindowsMpvConstants.FormatDouble,
                    value = 600.5,
                ),
            ),
            WindowsMpvNativeEvent(
                eventId = WindowsMpvConstants.EventPropertyChange,
                error = 0,
                replyUserdata = 1L,
                data = WindowsMpvNativeEventData.PropertyChange(
                    name = "time-pos",
                    format = WindowsMpvConstants.FormatDouble,
                    value = 42.123,
                ),
            ),
        )
        advanceUntilIdle()

        val position = assertIs<MpvEngineEvent.Position>(positionEvent.await()).position
        assertEquals(42.seconds + 123.milliseconds, position.position)
        assertEquals(600.seconds + 500.milliseconds, position.duration)

        assertIs<MpvEngineResult.Success<Unit>>(engine.release())
    }

    @Test
    fun playBeforeSurfaceBindQueuesLoadAsUnpaused() = runTest {
        val api = RecordingWindowsMpvNativeApi()
        val engine = testEngine(api)

        assertIs<MpvEngineResult.Success<Unit>>(engine.initialize())
        assertIs<MpvEngineResult.Success<Unit>>(engine.load(loadRequest()))
        assertIs<MpvEngineResult.Success<Unit>>(engine.play())
        assertIs<MpvEngineResult.Success<*>>(
            engine.bindSurface(PlayerSurfaceRequest(DesktopChildWindowPlayerSurface(Canvas()))),
        )

        assertEquals("no", api.properties.last { it.first == "pause" }.second)

        assertIs<MpvEngineResult.Success<Unit>>(engine.release())
    }

    @Test
    fun resumeSeekBeforeFileLoadedStartsDecodingAtResumePositionViaStartOption() = runTest {
        val api = RecordingWindowsMpvNativeApi()
        val engine = testEngine(api)

        assertIs<MpvEngineResult.Success<Unit>>(engine.initialize())
        // PlayerRoute issues load()+seek() before the surface binds; the seek is queued.
        assertIs<MpvEngineResult.Success<Unit>>(engine.load(loadRequest()))
        assertIs<MpvEngineResult.Success<Unit>>(
            engine.seek(MpvSeekRequest(PlayerPosition(90.seconds, null), "source-1", PlayerMediaDelivery.Direct)),
        )
        assertIs<MpvEngineResult.Success<*>>(
            engine.bindSurface(PlayerSurfaceRequest(DesktopChildWindowPlayerSurface(Canvas()))),
        )

        // The resume position is folded into the load via mpv's `start` option (no post-load seek flash).
        assertEquals("90.0", api.options.last { it.first == "start" }.second)

        assertIs<MpvEngineResult.Success<Unit>>(engine.release())
    }

    @Test
    fun loadWithoutQueuedSeekSetsStartToNoneSoStaleResumeCannotLeak() = runTest {
        val api = RecordingWindowsMpvNativeApi()
        val engine = testEngine(api)

        assertIs<MpvEngineResult.Success<Unit>>(engine.initialize())
        assertIs<MpvEngineResult.Success<Unit>>(engine.load(loadRequest()))
        assertIs<MpvEngineResult.Success<*>>(
            engine.bindSurface(PlayerSurfaceRequest(DesktopChildWindowPlayerSurface(Canvas()))),
        )

        assertEquals("none", api.options.last { it.first == "start" }.second)

        assertIs<MpvEngineResult.Success<Unit>>(engine.release())
    }

    @Test
    fun loadRequestStartPositionFoldsIntoStartOptionWithoutPostLoadSeek() = runTest {
        val api = RecordingWindowsMpvNativeApi()
        val engine = testEngine(api)

        assertIs<MpvEngineResult.Success<Unit>>(engine.initialize())
        assertIs<MpvEngineResult.Success<*>>(
            engine.bindSurface(PlayerSurfaceRequest(DesktopChildWindowPlayerSurface(Canvas()))),
        )
        // An in-place switch loads with the resume position already on the request (surface bound, so
        // the load executes immediately) — it must reach mpv via `start`, not a post-load `seek`.
        assertIs<MpvEngineResult.Success<Unit>>(
            engine.load(loadRequest(startPosition = PlayerPosition(120.seconds, null))),
        )

        assertEquals("120.0", api.options.last { it.first == "start" }.second)
        assertTrue(api.commands.none { it.firstOrNull() == "seek" })

        assertIs<MpvEngineResult.Success<Unit>>(engine.release())
    }

    @Test
    fun toggleStatsOverlaySetsAndClearsOsdMessagePropertyWithoutLuaScriptBinding() = runTest {
        val api = RecordingWindowsMpvNativeApi()
        val engine = testEngine(api)

        assertIs<MpvEngineResult.Success<Unit>>(engine.initialize())
        assertIs<MpvEngineResult.Success<Unit>>(engine.toggleStatsOverlay())

        assertEquals(MPV_STATS_OVERLAY_OSD_TEMPLATE, api.properties.last { it.first == "osd-msg1" }.second)
        // Font size is injected via native osd-font-size (not the unreliable ${osd-ass-cc}{\fs} route).
        assertEquals(
            statsOverlayOsdFontSize().toString(),
            api.properties.last { it.first == "osd-font-size" }.second,
        )
        assertTrue(api.commands.none { it.firstOrNull() == "script-binding" })

        assertIs<MpvEngineResult.Success<Unit>>(engine.toggleStatsOverlay())
        assertEquals("", api.properties.last { it.first == "osd-msg1" }.second)
        assertEquals(
            MPV_OSD_FONT_SIZE_DEFAULT.toString(),
            api.properties.last { it.first == "osd-font-size" }.second,
        )

        assertIs<MpvEngineResult.Success<Unit>>(engine.release())
    }

    @Test
    fun httpHeadersAreEscapedForMpvStringListOption() {
        val fields = mapOf(
            "Authorization" to "MediaBrowser Token=a,b",
            "X-Test" to "path\\value",
        ).toMpvHttpHeaderFields()

        assertEquals(
            "Authorization: MediaBrowser Token=a\\,b,X-Test: path\\\\value",
            fields,
        )
    }

    @Test
    fun windowsInitialOptionsUseSdrToneMappingProfile() {
        val options = windowsMpvInitialOptions().toMap()

        assertEquals("config" to "no", windowsMpvInitialOptions().first())
        assertEquals("gpu-next", options["vo"])
        assertEquals("d3d11", options["gpu-api"])
        assertEquals("d3d11", options["gpu-context"])
        assertEquals("bt.709", options["target-prim"])
        assertEquals("gamma2.2", options["target-trc"])
        assertEquals("bt.2390", options["tone-mapping"])
        assertEquals("0.25", options["tone-mapping-param"])
        assertEquals("perceptual", options["gamut-mapping-mode"])
        assertEquals("yes", options["hdr-compute-peak"])
        assertEquals("0.25", options["hdr-contrast-recovery"])
        assertEquals("video", options["blend-subtitles"])
        assertEquals("sdr", options["sub-hdr-peak"])
        assertEquals("sdr", options["image-subs-hdr-peak"])
        assertEquals("no", options["image-subs-video-resolution"])
    }

    @Test
    fun loadFailureFromLibmpvReturnsExplicitMpvError() = runTest {
        val api = RecordingWindowsMpvNativeApi(commandAsyncCode = -13)
        val engine = testEngine(api)

        assertIs<MpvEngineResult.Success<Unit>>(engine.initialize())
        val result = engine.load(loadRequest())
        assertIs<MpvEngineResult.Success<Unit>>(result)
        val bindResult = engine.bindSurface(PlayerSurfaceRequest(DesktopChildWindowPlayerSurface(Canvas())))

        val failure = assertIs<MpvEngineResult.Failure>(bindResult)
        assertEquals(MpvEngineOperation.Load, failure.failure.operation)
        assertEquals("mpv error -13", failure.failure.cause)

        assertIs<MpvEngineResult.Success<Unit>>(engine.release())
    }

    @Test
    fun defaultRuntimeDiscoverySearchesAncestorsOfUserDir() {
        val root = createTempDirectory("yanamix-mpv-runtime-test")
        val nestedUserDir = root.resolve("app").resolve("desktop").createDirectories()
        val dll = root.resolve("shared/video-player/video-player-backend-mpv/build/generated/libmpv/windows-x86_64/bin/libmpv-2.dll")
        dll.parent.createDirectories()
        Files.write(dll, byteArrayOf(1))

        val loadedCandidates = mutableListOf<String>()
        val provider = JnaWindowsMpvNativeApiProvider(
            userDir = { nestedUserDir.toString() },
            nativeLoader = { candidate ->
                loadedCandidates += candidate
                RecordingWindowsMpvNativeApi()
            },
        )

        assertIs<RecordingWindowsMpvNativeApi>(provider.load().getOrThrow())
        assertEquals(listOf(dll.toAbsolutePath().normalize().toString()), loadedCandidates)
    }

    @Test
    fun jnaMpvEventStructureCanReadLibmpvEventFields() {
        val memory = Memory(64)
        memory.setInt(0, WindowsMpvConstants.EventStartFile)
        memory.setInt(4, -5)
        memory.setLong(8, 42L)
        memory.setPointer(16, null)

        val event = JnaMpvEvent(memory).apply { read() }

        assertEquals(WindowsMpvConstants.EventStartFile, event.eventId)
        assertEquals(-5, event.error)
        assertEquals(42L, event.replyUserdata)
    }

    @Test
    fun jnaMpvLogMessageStructureCanReadLibmpvLogFields() {
        val prefix = stringMemory("vo/gpu-next")
        val level = stringMemory("info")
        val text = stringMemory("VO: [gpu-next] 3840x2160 d3d11[p010]\n")
        val pointerSize = Native.POINTER_SIZE.toLong()
        val memory = Memory(pointerSize * 3 + 8)
        memory.setPointer(0, prefix)
        memory.setPointer(pointerSize, level)
        memory.setPointer(pointerSize * 2, text)
        memory.setInt(pointerSize * 3, 40)

        val message = JnaMpvEventLogMessage(memory).apply { read() }

        assertEquals("vo/gpu-next", message.prefix?.getString(0, Charsets.UTF_8.name()))
        assertEquals("info", message.level?.getString(0, Charsets.UTF_8.name()))
        assertEquals("VO: [gpu-next] 3840x2160 d3d11[p010]\n", message.text?.getString(0, Charsets.UTF_8.name()))
        assertEquals(40, message.logLevel)
    }

    private fun testEngine(api: RecordingWindowsMpvNativeApi): WindowsMpvEngine = WindowsMpvEngine(
        nativeApiProvider = WindowsMpvNativeApiProvider { Result.success(api) },
        hwndProvider = WindowsHwndProvider { Result.success(TestHwnd) },
    )

    private fun testEngine(
        api: RecordingWindowsMpvNativeApi,
        scope: CoroutineScope,
    ): WindowsMpvEngine = WindowsMpvEngine(
        nativeApiProvider = WindowsMpvNativeApiProvider { Result.success(api) },
        hwndProvider = WindowsHwndProvider { Result.success(TestHwnd) },
        scope = scope,
    )

    private fun loadRequest(
        tracks: PlayerTracks = PlayerTracks(),
        selectedTracks: SelectedTrackState = SelectedTrackState(sourceId = "source-1"),
        startPosition: PlayerPosition? = null,
    ): MpvLoadRequest = MpvLoadRequest(
        mediaId = "media-1",
        sourceId = "source-1",
        uri = "https://media.example.invalid/movie.mkv",
        delivery = PlayerMediaDelivery.Direct,
        container = "mkv",
        mimeType = "video/x-matroska",
        httpHeaders = mapOf("Authorization" to "MediaBrowser Token=test"),
        externalSubtitles = emptyList(),
        tracks = tracks,
        selectedTracks = selectedTracks,
        startPosition = startPosition,
    )

    private fun stringMemory(value: String): Memory =
        Memory(value.toByteArray(Charsets.UTF_8).size + 1L).also { memory ->
            memory.setString(0, value, Charsets.UTF_8.name())
        }

    private class RecordingWindowsMpvNativeApi(
        private val commandAsyncCode: Int = 0,
    ) : WindowsMpvNativeApi {
        val calls = mutableListOf<String>()
        val options = mutableListOf<Pair<String, String>>()
        val int64Options = mutableListOf<Pair<String, Long>>()
        val properties = mutableListOf<Pair<String, String>>()
        val requestedLogLevels = mutableListOf<String>()
        val commands = mutableListOf<List<String>>()
        val asyncCommands = mutableListOf<List<String>>()
        private val handle = Pointer.createConstant(1)
        private val events = ArrayDeque<WindowsMpvNativeEvent>()
        private var wakeupCallback: WindowsMpvWakeupCallback? = null

        fun emit(vararg nativeEvents: WindowsMpvNativeEvent) {
            nativeEvents.forEach(events::addLast)
            wakeupCallback?.invoke(null)
        }

        override fun create(): Pointer = handle
        override fun initialize(handle: Pointer): Int {
            calls += "initialize"
            return 0
        }
        override fun terminateDestroy(handle: Pointer) = Unit
        override fun setOptionString(handle: Pointer, name: String, value: String): Int {
            calls += "option:$name"
            options += name to value
            return 0
        }
        override fun setOptionInt64(handle: Pointer, name: String, value: Long): Int {
            calls += "option:$name"
            int64Options += name to value
            return 0
        }
        override fun setPropertyString(handle: Pointer, name: String, value: String): Int {
            properties += name to value
            return 0
        }
        override fun getPropertyString(handle: Pointer, name: String): String? =
            when (name) {
                "vo" -> options.lastOrNull { it.first == "vo" }?.second
                "gpu-api" -> options.lastOrNull { it.first == "gpu-api" }?.second
                "gpu-context" -> options.lastOrNull { it.first == "gpu-context" }?.second
                "hwdec" -> options.lastOrNull { it.first == "hwdec" }?.second
                "blend-subtitles" -> options.lastOrNull { it.first == "blend-subtitles" }?.second
                "sub-hdr-peak" -> options.lastOrNull { it.first == "sub-hdr-peak" }?.second
                "image-subs-hdr-peak" -> options.lastOrNull { it.first == "image-subs-hdr-peak" }?.second
                "image-subs-video-resolution" -> options.lastOrNull {
                    it.first == "image-subs-video-resolution"
                }?.second
                "pause" -> properties.lastOrNull { it.first == "pause" }?.second
                "vo-configured" -> "no"
                "vid" -> properties.lastOrNull { it.first == "vid" }?.second ?: "1"
                else -> null
            }
        override fun command(handle: Pointer, args: List<String>): Int {
            commands += args
            return 0
        }
        override fun commandAsync(handle: Pointer, replyUserdata: Long, args: List<String>): Int {
            asyncCommands += args
            return commandAsyncCode
        }
        override fun observeProperty(handle: Pointer, replyUserdata: Long, name: String, format: Int): Int = 0
        override fun requestLogMessages(handle: Pointer, minLevel: String): Int {
            requestedLogLevels += minLevel
            calls += "request-log:$minLevel"
            return 0
        }
        override fun setWakeupCallback(handle: Pointer, callback: WindowsMpvWakeupCallback?) {
            wakeupCallback = callback
        }
        override fun pollEvent(handle: Pointer): WindowsMpvNativeEvent =
            if (events.isEmpty()) {
                WindowsMpvNativeEvent(WindowsMpvConstants.EventNone, error = 0, replyUserdata = 0L)
            } else {
                events.removeFirst()
            }
        override fun errorString(code: Int): String = "mpv error $code"
    }

    private companion object {
        const val TestHwnd = 123456L
    }
}

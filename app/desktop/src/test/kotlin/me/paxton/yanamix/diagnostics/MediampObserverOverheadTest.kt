package me.paxton.yanamix.diagnostics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import jdk.jfr.Recording
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import me.paxton.yanamix.danmaku.DANMAKU_FRAME_SOURCE
import me.paxton.yanamix.danmaku.DANMAKU_FRAME_SOURCE_FAILURE
import me.paxton.yanamix.danmaku.DesktopDanmakuFrameSourceOwner
import me.paxton.yanamix.danmaku.WindowVBlankFrameSource
import me.paxton.yanamix.danmaku.rememberDesktopDanmakuFrameSource
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.ui.DanmakuFrameSource
import me.paxton.yanamix.danmaku.ui.DanmakuHost
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.danmaku.ui.LocalDanmakuFrameSource
import me.paxton.yanamix.player.ForegroundTestWindow
import me.paxton.yanamix.player.PlayerEventRecorder
import me.paxton.yanamix.player.awaitClientCondition
import me.paxton.yanamix.player.changedFraction
import me.paxton.yanamix.player.luminanceStdDev
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.backend.mediamp.MediampVideoSurface
import me.paxton.yanamix.videoplayer.backend.mediamp.mediampMediaPlayerFactory
import me.paxton.yanamix.window.WindowsComposeFullscreenController
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Explicit measurement fixture. It does not assert a guessed FPS or user smoothness threshold. */
class MediampObserverOverheadTest {
    @Test(timeout = 300_000) // Existing controlled-graphics budget, not a playback limit.
    fun compareObserversWithTheSameVideoAndDanmakuScene() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        assumeFalse(GraphicsEnvironment.isHeadless())
        val name = System.getenv("YANAMIX_OBSERVER_PROFILE")
        val output = System.getenv("YANAMIX_OBSERVER_DIR")
        val input = System.getenv("YANAMIX_OBSERVER_MEDIA")
        assumeTrue("Explicit observer experiment setup is required", name != null && output != null && input != null)
        val profile = checkNotNull(name)
        check(profile in setOf("baseline", "light", "sampled", "deep"))
        val directory = Path.of(output)
        val media = Path.of(input)
        assertTrue(Files.isRegularFile(media))
        val keys = listOf(DANMAKU_FRAME_SOURCE, DANMAKU_FRAME_SOURCE_FAILURE, UNIFIED_CAPTURE_MODE, UNIFIED_CAPTURE_DIR,
            "yanamix.experiment.danmakuTraceDir", "yanamix.experiment.danmakuCheckpoints", "yanamix.experiment.videoDrawLayer")
        val before = keys.associateWith(System::getProperty)
        keys.forEach(System::clearProperty)
        var capture: UnifiedCapture? = null
        var sampling: Recording? = null
        try {
            if (profile != "baseline") {
                System.setProperty(UNIFIED_CAPTURE_MODE, "light")
                System.setProperty(UNIFIED_CAPTURE_DIR, directory.resolve("capture").toString())
                capture = UnifiedCapture.start(Files.createDirectories(directory.resolve("capture")), installAwt = false)
            }
            if (profile in setOf("sampled", "deep")) {
                sampling = Recording().apply {
                    unifiedTraceSettings(UnifiedCaptureMode.Light).keys.filter { it.endsWith("#enabled") }
                        .forEach { disable(it.removeSuffix("#enabled")) }
                    enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(2)).withStackTrace()
                    enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(2)).withStackTrace()
                    start()
                }
            }
            runScene(profile, directory, media)
        } finally {
            sampling?.let { it.stop(); it.dump(directory.resolve("samples.jfr")); it.close() }
            capture?.close()
            before.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
        }
        if (profile != "baseline") {
            val receipt = Files.readString(directory.resolve("capture/skiko-agent.log"))
            assertTrue(!receipt.contains("FAILED="))
        }
    }

    private fun runScene(profile: String, directory: Path, media: Path) = runBlocking {
        val cpu = ManagementFactory.getThreadMXBean()
        check(cpu.isCurrentThreadCpuTimeSupported && cpu.isThreadCpuTimeEnabled)
        val rows = ArrayList<LongArray>() // All groups use the same in-memory observer; no row cap.
        val state = DanmakuHostState().apply { setPaused(true) }
        val visibleField = DanmakuHostState::class.java.getDeclaredField("visibleDanmaku").apply { isAccessible = true }
        val visible = visibleField.get(state) as List<*>
        val synthetic = (0 until 1_000).map { index ->
            Danmaku(id = "synthetic-$index", providerId = "controlled", playTimeMs = index * 100L,
                color = 0xFFFFFF, text = "FRAME 测试弹幕 $index", location = DanmakuLocation.ROLLING)
        }
        val slot = mutableStateOf<MediaPlayer?>(null)
        val overlay = mutableStateOf(false)
        var latestPositionMs = 0L
        var paused = true
        var lastFrameNanos = 0L
        var lifetime: DesktopDanmakuFrameSourceOwner? = null
        var fullscreen: WindowsComposeFullscreenController? = null
        var mountStart = 0L
        var mountEnd = 0L
        val window = withContext(Dispatchers.Swing) {
            val owner = DesktopDanmakuFrameSourceOwner().also { lifetime = it }
            val created = ComposeWindow()
            created.apply {
                setSize(1280, 800)
                setContent {
                    val actual = rememberDesktopDanmakuFrameSource(created, mainWindowContainsPlayer = true, owner = owner)
                    assertTrue(actual is WindowVBlankFrameSource)
                    val observed = remember(actual) { DanmakuFrameSource { callback ->
                        actual.withFrameNanos { time ->
                            val start = System.nanoTime()
                            val cpuStart = cpu.currentThreadCpuTime
                            callback(time)
                            val cpuEnd = cpu.currentThreadCpuTime
                            val end = System.nanoTime()
                            lastFrameNanos = time
                            rows.add(longArrayOf(0, time, start, end, cpuEnd - cpuStart, latestPositionMs,
                                state.currentPositionMs, visible.size.toLong(), if (paused) 1 else 0))
                        }
                    } }
                    CompositionLocalProvider(LocalDanmakuFrameSource provides observed) {
                        Box(Modifier.fillMaxSize().background(Color.Black)) {
                            slot.value?.let { player ->
                                MediampVideoSurface(player, Modifier.fillMaxSize().graphicsLayer {
                                    compositingStrategy = CompositingStrategy.Auto
                                })
                            }
                            if (overlay.value) DanmakuHost(state, modifier = Modifier.fillMaxSize().drawWithContent {
                                val start = System.nanoTime()
                                val cpuStart = cpu.currentThreadCpuTime
                                drawContent()
                                val cpuEnd = cpu.currentThreadCpuTime
                                val end = System.nanoTime()
                                rows.add(longArrayOf(1, lastFrameNanos, start, end, cpuEnd - cpuStart, latestPositionMs,
                                    state.currentPositionMs, visible.size.toLong(), if (paused) 1 else 0))
                            })
                        }
                    }
                }
                isVisible = true
                fullscreen = WindowsComposeFullscreenController(this).also { it.apply(true) }
            }
        }
        val foreground = ForegroundTestWindow.show(window)
        val player = mediampMediaPlayerFactory().createPlayer()
        val recorder = PlayerEventRecorder(player)
        val feed = launch(Dispatchers.Swing) {
            player.events.collect { event ->
                when (event) {
                    is PlayerEvent.StateChanged -> {
                        paused = event.to != PlayerState.Playing
                        state.setPaused(paused)
                    }
                    is PlayerEvent.PositionChanged -> {
                        latestPositionMs = event.position.position.inWholeMilliseconds
                        state.syncPosition(latestPositionMs, 1f)
                    }
                    else -> Unit
                }
            }
        }
        try {
            withContext(Dispatchers.Swing) { slot.value = player }
            val mark = recorder.mark()
            assertIs<PlayerResult.Success<Unit>>(player.load(PlayerMedia(id = "controlled", title = "controlled",
                sources = listOf(PlayerMediaSource(id = "controlled-source", uri = media.toUri().toString()))), null))
            assertIs<PlayerResult.Success<Unit>>(player.play())
            recorder.awaitAfter(mark, "first actual video frame") { it is PlayerEvent.FirstFrameRendered }
            val first = foreground.awaitClientCondition("live video before overlay", budgetMs = 20_000) { it.luminanceStdDev() > 20.0 }
            recorder.awaitAfter(mark, "video motion sample") { it is PlayerEvent.PositionChanged && it.position.position.inWholeMilliseconds >= 1_200L }
            val second = foreground.awaitClientCondition("changed video before overlay", budgetMs = 20_000) {
                it.luminanceStdDev() > 20.0 && first.changedFraction(it) > 0.01
            }
            var transformed = 0
            if (profile == "deep") {
                transformed = Class.forName("yanamix.diagnostics.SkikoAgent").getMethod("refreshReplayTargets").invoke(null) as Int
                assertTrue(transformed >= 3)
            }
            withContext(Dispatchers.Swing) {
                state.repopulate(synthetic, latestPositionMs)
                state.setPaused(false)
                paused = false
                mountStart = System.nanoTime()
                overlay.value = true
            }
            recorder.awaitAfter(mark, "20s matched video-position endpoint") {
                it is PlayerEvent.PositionChanged && it.position.position.inWholeMilliseconds >= 20_000L
            }
            val renderer = withContext(Dispatchers.Swing) {
                mountEnd = System.nanoTime()
                actualRenderer(window)
            }
            assertNotNull(renderer)
            check(renderer == "DIRECT3D") { "Expected the reference DIRECT3D renderer, got $renderer" }
            Files.writeString(directory.resolve("result.properties"),
                "profile=$profile\nactual_renderer=$renderer\nframe_source=vblank\nvideo_layer=Auto\n" +
                    "mount_start_nano=$mountStart\nmount_end_nano=$mountEnd\n" +
                    "video_motion_fraction=${first.changedFraction(second)}\nretransformed_classes=$transformed\n" +
                    "emission_interval_ms=100\nsynthetic_entries=1000\n")
        } finally {
            recorder.close()
            feed.cancelAndJoin()
            foreground.releaseForegroundPin()
            withContext(NonCancellable + Dispatchers.Swing) {
                lifetime?.requestClose { fullscreen?.apply(false); window.dispose() }
            }
            withContext(NonCancellable + Dispatchers.IO) { player.release() }
            Files.newBufferedWriter(directory.resolve("observer.csv")).use { writer ->
                writer.appendLine("kind,frame_time_ns,start_ns,end_ns,thread_cpu_ns,video_position_ms,danmaku_position_ms,visible_count,paused")
                rows.forEach { writer.appendLine(it.joinToString(",")) }
            }
        }
        assertTrue(rows.any { it[0] == 0L } && rows.any { it[0] == 1L })
    }

    private fun actualRenderer(component: Component): String? {
        val type = Class.forName("org.jetbrains.skiko.SkiaLayer")
        if (type.isInstance(component)) return component.javaClass.getMethod("getRenderApi").invoke(component).toString()
        if (component is Container) component.components.forEach { actualRenderer(it)?.let { result -> return result } }
        return null
    }
}

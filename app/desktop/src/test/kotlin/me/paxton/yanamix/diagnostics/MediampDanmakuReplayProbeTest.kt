package me.paxton.yanamix.diagnostics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.time.Duration
import javax.imageio.ImageIO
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
import me.paxton.yanamix.danmaku.rememberDesktopDanmakuFrameSource
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.ui.DanmakuHost
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.danmaku.ui.LocalDanmakuFrameSource
import me.paxton.yanamix.player.PlayerEventRecorder
import me.paxton.yanamix.player.ForegroundTestWindow
import me.paxton.yanamix.player.changedFraction
import me.paxton.yanamix.player.luminanceStdDev
import me.paxton.yanamix.player.awaitClientCondition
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

/** Explicit diagnostic fixture, not a timing acceptance gate or a formal app/profile. */
class MediampDanmakuReplayProbeTest {
    // Existing controlled-graphics termination budget; the 20s scene is a measurement sample.
    @Test(timeout = 300_000)
    fun syntheticVideoAndDanmakuExposeReplayAndSubmitBoundaries() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        assumeFalse(GraphicsEnvironment.isHeadless())
        val mediaPath = System.getenv("YANAMIX_REPLAY_PROBE_MEDIA")
        val outputPath = System.getenv("YANAMIX_REPLAY_PROBE_DIR")
        assumeTrue("Explicit controlled replay probe setup is required", mediaPath != null && outputPath != null)
        val directory = Path.of(outputPath)
        val media = Path.of(mediaPath)
        assertTrue(Files.isRegularFile(media))
        val keys = listOf(DANMAKU_FRAME_SOURCE, DANMAKU_FRAME_SOURCE_FAILURE, UNIFIED_CAPTURE_MODE, UNIFIED_CAPTURE_DIR,
            "yanamix.experiment.danmakuTraceDir", "yanamix.experiment.danmakuCheckpoints")
        val before = keys.associateWith(System::getProperty)
        keys.forEach(System::clearProperty)
        System.setProperty(DANMAKU_FRAME_SOURCE, "vblank")
        System.setProperty(UNIFIED_CAPTURE_MODE, "light")
        System.setProperty(UNIFIED_CAPTURE_DIR, directory.toString())
        try {
            UnifiedCapture.start(directory, installAwt = false).use {
                val samples = Recording().apply {
                    // Keep the second recording from requesting stacks for the
                    // boundary events whose Light settings deliberately disable them.
                    unifiedTraceSettings(UnifiedCaptureMode.Light).keys.filter { it.endsWith("#enabled") }
                        .forEach { disable(it.removeSuffix("#enabled")) }
                    enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(2)).withStackTrace()
                    enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(2)).withStackTrace()
                    start()
                }
                try {
                    runBlocking {
                        val synthetic = (0 until 1_000).map { index ->
                                Danmaku(id = "synthetic-$index", providerId = "controlled", playTimeMs = index * 100L,
                                    color = 0xFFFFFF, text = "FRAME 测试弹幕 $index", location = DanmakuLocation.ROLLING)
                            }
                        val state = DanmakuHostState().apply {
                            setPaused(true)
                        }
                        val slot = mutableStateOf<MediaPlayer?>(null)
                        val overlayVisible = mutableStateOf(false)
                        var lifetime: DesktopDanmakuFrameSourceOwner? = null
                        var fullscreen: WindowsComposeFullscreenController? = null
                        val window = withContext(Dispatchers.Swing) {
                            val owner = DesktopDanmakuFrameSourceOwner().also { lifetime = it }
                            val created = ComposeWindow()
                            created.apply {
                                setSize(1280, 800)
                                setContent {
                                    val source = rememberDesktopDanmakuFrameSource(created, mainWindowContainsPlayer = true, owner = owner)
                                    CompositionLocalProvider(LocalDanmakuFrameSource provides source) {
                                        Box(Modifier.fillMaxSize().background(Color.Black)) {
                                            slot.value?.let { player ->
                                                MediampVideoSurface(player, Modifier.fillMaxSize().graphicsLayer {
                                                    compositingStrategy = CompositingStrategy.Auto
                                                })
                                            }
                                            if (overlayVisible.value) DanmakuHost(state)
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
                        var latestPositionMs = 0L // confined to Dispatchers.Swing with the state updates
                        val feed = launch(Dispatchers.Swing) {
                            player.events.collect { event ->
                                when (event) {
                                    is PlayerEvent.StateChanged -> state.setPaused(event.to != PlayerState.Playing)
                                    is PlayerEvent.PositionChanged -> {
                                        latestPositionMs = event.position.position.inWholeMilliseconds
                                        state.syncPosition(latestPositionMs, 1f)
                                    }
                                    else -> Unit
                                }
                            }
                        }
                        val frames = directory.resolve("frames")
                        val watch = frames.fileSystem.newWatchService()
                        frames.register(watch, ENTRY_CREATE)
                        try {
                            withContext(Dispatchers.Swing) { slot.value = player }
                            val mark = recorder.mark()
                            assertIs<PlayerResult.Success<Unit>>(player.load(PlayerMedia(id = "controlled", title = "controlled",
                                sources = listOf(PlayerMediaSource(id = "controlled-source", uri = media.toUri().toString()))), null))
                            assertIs<PlayerResult.Success<Unit>>(player.play())
                            recorder.awaitAfter(mark, "actual first video frame") { it is PlayerEvent.FirstFrameRendered }
                            // Validate moving video before mounting text: text must not make
                            // a black/static video pass the existing graphics pixel criteria.
                            val first = foreground.awaitClientCondition("live synthetic video pixels", budgetMs = 20_000) {
                                it.luminanceStdDev() > 20.0
                            }
                            recorder.awaitAfter(mark, "video motion sample") {
                                it is PlayerEvent.PositionChanged && it.position.position.inWholeMilliseconds >= 1_200L
                            }
                            val second = foreground.awaitClientCondition("second live synthetic frame", budgetMs = 20_000) {
                                it.luminanceStdDev() > 20.0 && first.changedFraction(it) > 0.01
                            }
                            ImageIO.write(first, "png", directory.resolve("video-before-overlay-1.png").toFile())
                            ImageIO.write(second, "png", directory.resolve("video-before-overlay-2.png").toFile())
                            // ASM verifier hierarchy resolution can load Canvas during an
                            // earlier transformation. Explicitly verify/retransform loaded targets.
                            val transformed = Class.forName("yanamix.diagnostics.SkikoAgent")
                                .getMethod("refreshReplayTargets").invoke(null) as Int
                            assertTrue(transformed >= 3)
                            withContext(Dispatchers.Swing) {
                                state.repopulate(synthetic, latestPositionMs)
                                state.setPaused(false)
                                overlayVisible.value = true
                                Files.writeString(directory.resolve("overlay-start-nano.txt"), System.nanoTime().toString())
                            }
                            recorder.awaitAfter(mark, "20s synthetic playback measurement") {
                                it is PlayerEvent.PositionChanged && it.position.position.inWholeMilliseconds >= 20_000L
                            }
                            val actual = withContext(Dispatchers.Swing) { actualRenderer(window) }
                            assertNotNull(actual)
                            Files.writeString(directory.resolve("result.txt"),
                                "actual_renderer=$actual\nvideo_measurement_seconds=20\nvideo_size=1920x1080\nvideo_fps=60\nvideo_layer=Auto\nsynthetic_entries=1000\nemission_interval_ms=100\nretransformed_classes=$transformed\nvideo_motion_fraction=${first.changedFraction(second)}\n")
                        } finally {
                            recorder.close()
                            feed.cancelAndJoin()
                            foreground.releaseForegroundPin()
                            withContext(NonCancellable + Dispatchers.Swing) {
                                lifetime?.requestClose {
                                    fullscreen?.apply(false)
                                    window.dispose()
                                }
                            }
                            withContext(NonCancellable + Dispatchers.IO) { player.release() }
                        }
                        try {
                            // CSV publication is an atomic move after the complete write.
                            while (Files.list(frames).use { entries -> entries.noneMatch {
                                    it.fileName.toString().endsWith(".csv") && !it.fileName.toString().contains(".timeline.")
                                } }) {
                                watch.take().also { it.pollEvents(); it.reset() }
                            }
                        } finally { watch.close() }
                    }
                } finally {
                    samples.stop()
                    samples.dump(directory.resolve("samples.jfr"))
                    samples.close()
                }
            }
            assertTrue(!Files.readString(directory.resolve("skiko-agent.log")).contains("FAILED="))
        } finally {
            before.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
        }
    }

    private fun actualRenderer(component: Component): String? {
        val type = Class.forName("org.jetbrains.skiko.SkiaLayer")
        if (type.isInstance(component)) return component.javaClass.getMethod("getRenderApi").invoke(component).toString()
        if (component is Container) component.components.forEach { actualRenderer(it)?.let { result -> return result } }
        return null
    }
}

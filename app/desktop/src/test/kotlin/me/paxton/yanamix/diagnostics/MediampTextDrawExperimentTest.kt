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
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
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
import me.paxton.yanamix.danmaku.ui.DanmakuTextDrawExperiment
import me.paxton.yanamix.danmaku.ui.LocalDanmakuFrameSource
import me.paxton.yanamix.danmaku.ui.LocalDanmakuTextDrawExperiment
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
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Opt-in isolated synthetic experiment, never a user profile or a smoothness threshold. */
class MediampTextDrawExperimentTest {
    @Test(timeout = 300_000) // Existing controlled-graphics budget; not an application timeout.
    fun isolateFinalGlyphDrawingWithLiveVideoAndTheSameFrameSource() = runBlocking {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        assumeFalse(GraphicsEnvironment.isHeadless())
        val mode = System.getenv("YANAMIX_TEXT_DRAW_MODE")
        val output = System.getenv("YANAMIX_TEXT_DRAW_DIR")
        val input = System.getenv("YANAMIX_TEXT_DRAW_MEDIA")
        assumeTrue("Explicit text-draw experiment setup required", mode != null && output != null && input != null)
        check(mode in setOf("on", "skip"))
        val directory = Path.of(output); val media = Path.of(input)
        assertTrue(Files.isRegularFile(media))
        val keys = listOf(DANMAKU_FRAME_SOURCE, DANMAKU_FRAME_SOURCE_FAILURE, UNIFIED_CAPTURE_MODE, UNIFIED_CAPTURE_DIR,
            "yanamix.experiment.danmakuTraceDir", "yanamix.experiment.danmakuCheckpoints", "yanamix.experiment.videoDrawLayer")
        val before = keys.associateWith(System::getProperty); keys.forEach(System::clearProperty)
        System.setProperty(UNIFIED_CAPTURE_MODE, "light")
        System.setProperty(UNIFIED_CAPTURE_DIR, directory.resolve("capture").toString())
        val capture = UnifiedCapture.start(Files.createDirectories(directory.resolve("capture")), installAwt = false)
        val experiment = DanmakuTextDrawExperiment(mode == "on")
        val validation = DanmakuTextDrawExperiment(mode == "on")
        val validationPainted = CompletableDeferred<Unit>(); val done = CompletableDeferred<Unit>()
        val scene = mutableStateOf(0); val slot = mutableStateOf<MediaPlayer?>(null)
        val state = DanmakuHostState().apply { setPaused(true) }
        val validationState = DanmakuHostState().apply {
            repopulate(listOf(Danmaku(id = "pixel", providerId = "controlled", playTimeMs = 0,
                color = 0xFFFFFF, text = "TEXT DRAW CONTROL", location = DanmakuLocation.TOP)), 0)
            setPaused(false)
        }
        val corpus = (0 until 1_000).map { index ->
            // Synthetic CJK glyph diversity, not copied user content. The same corpus is used by every arm.
            val glyphs = (0 until 12).map { (0x4E00 + (index * 12 + it) % 0x5200).toChar() }.joinToString("")
            Danmaku(id = "synthetic-$index", providerId = "controlled", playTimeMs = index * 100L,
                color = 0xFFFFFF, text = "FRAME $glyphs $index", location = DanmakuLocation.ROLLING)
        }
        val rows = ArrayList<LongArray>()
        val visible = DanmakuHostState::class.java.getDeclaredField("visibleDanmaku").apply { isAccessible = true }.get(state) as List<*>
        var latestVideoPosition = 0L; var firstFrame = 0L; var lastFrame = 0L
        var latestPlayerState: PlayerState? = null
        var mountStart = 0L; var mountEnd = 0L
        var lifetime: DesktopDanmakuFrameSourceOwner? = null
        var fullscreen: WindowsComposeFullscreenController? = null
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
                            val start = System.nanoTime(); callback(time); val end = System.nanoTime()
                            if (firstFrame == 0L) firstFrame = time
                            lastFrame = time
                            rows.add(longArrayOf(0, time, start, end, latestVideoPosition, state.currentPositionMs, visible.size.toLong()))
                            // 60s covers the prior 16.26s/41.60s natural tail locations; it is an observation window.
                            if (time - firstFrame >= 60_000_000_000L) done.complete(Unit)
                        }
                    } }
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        if (scene.value == 0) CompositionLocalProvider(LocalDanmakuFrameSource provides actual,
                            LocalDanmakuTextDrawExperiment provides validation) {
                            DanmakuHost(validationState, modifier = Modifier.drawWithContent {
                                drawContent()
                                val snap = validation.snapshot()
                                if (snap.regularRuns > 0 && snap.layoutMisses > 0 && snap.widthMeasures > 0) validationPainted.complete(Unit)
                            })
                        } else {
                            slot.value?.let { player -> MediampVideoSurface(player, Modifier.fillMaxSize().graphicsLayer {
                                compositingStrategy = CompositingStrategy.Auto
                            }) }
                            if (scene.value == 2) CompositionLocalProvider(LocalDanmakuFrameSource provides observed,
                                LocalDanmakuTextDrawExperiment provides experiment) {
                                DanmakuHost(state, modifier = Modifier.fillMaxSize().drawWithContent {
                                    val start = System.nanoTime(); drawContent(); val end = System.nanoTime()
                                    rows.add(longArrayOf(1, lastFrame, start, end, latestVideoPosition, state.currentPositionMs, visible.size.toLong()))
                                })
                            }
                        }
                    }
                }
                isVisible = true
                fullscreen = WindowsComposeFullscreenController(this).also { it.apply(true) }
            }
        }
        val foreground = ForegroundTestWindow.show(window)
        var player: MediaPlayer? = null; var recorder: PlayerEventRecorder? = null
        var feed: kotlinx.coroutines.Job? = null
        try {
            validationPainted.await()
            val pixels = foreground.awaitClientCondition("actual Host glyph $mode", budgetMs = 20_000) {
                if (mode == "on") whitePixels(it) > 0 else whitePixels(it) == 0
            }
            ImageIO.write(pixels, "png", directory.resolve("host-validation.png").toFile())
            withContext(Dispatchers.Swing) { scene.value = 1 }
            val actualPlayer = mediampMediaPlayerFactory().createPlayer().also { player = it }
            val events = PlayerEventRecorder(actualPlayer).also { recorder = it }
            feed = launch(Dispatchers.Swing) { actualPlayer.events.collect {
                if (it is PlayerEvent.PositionChanged) latestVideoPosition = it.position.position.inWholeMilliseconds
                if (it is PlayerEvent.StateChanged) latestPlayerState = it.to
            } }
            withContext(Dispatchers.Swing) { slot.value = actualPlayer }
            val mark = events.mark()
            assertIs<PlayerResult.Success<Unit>>(actualPlayer.load(PlayerMedia(id = "controlled", title = "controlled",
                sources = listOf(PlayerMediaSource(id = "controlled-source", uri = media.toUri().toString()))), null))
            assertIs<PlayerResult.Success<Unit>>(actualPlayer.play())
            events.awaitAfter(mark, "first actual frame") { it is PlayerEvent.FirstFrameRendered }
            val first = foreground.awaitClientCondition("live video before overlay", budgetMs = 20_000) { it.luminanceStdDev() > 20.0 }
            events.awaitAfter(mark, "video motion sample") { it is PlayerEvent.PositionChanged && it.position.position.inWholeMilliseconds >= 1_200L }
            val second = foreground.awaitClientCondition("moving video before overlay", budgetMs = 20_000) { it.luminanceStdDev() > 20.0 && first.changedFraction(it) > .01 }
            withContext(Dispatchers.Swing) {
                state.repopulate(corpus, 0); state.setPaused(false)
                mountStart = System.nanoTime(); scene.value = 2
            }
            done.await()
            withContext(Dispatchers.Swing) {
                mountEnd = System.nanoTime()
                assertEquals("DIRECT3D", actualRenderer(window))
                assertEquals(PlayerState.Playing, latestPlayerState)
                assertTrue(latestVideoPosition >= 60_000L, "Video must remain live throughout the native-clock observation window")
                val snap = experiment.snapshot()
                assertTrue(snap.widthMeasures > 0 && snap.layoutMisses > 0 && snap.regularRuns > 0)
                if (mode == "on") assertTrue(snap.emittedFill > 0 && snap.emittedOutline > 0 && snap.skippedFill == 0L)
                else assertTrue(snap.emittedFill == 0L && snap.emittedOutline == 0L && snap.skippedFill > 0 && snap.skippedOutline > 0)
                assertTrue(rows.any { it[0] == 0L } && rows.any { it[0] == 1L && it[6] > 0 })
                Files.writeString(directory.resolve("result.properties"),
                    "mode=$mode\nactual_renderer=DIRECT3D\nframe_source=vblank\nvideo_layer=Auto\n" +
                    "mount_start_nano=$mountStart\nmount_end_nano=$mountEnd\nfirst_frame_nano=$firstFrame\nlast_frame_nano=$lastFrame\n" +
                    "video_motion_fraction=${first.changedFraction(second)}\nvideo_end_position_ms=$latestVideoPosition\n" +
                    "synthetic_entries=1000\nemission_interval_ms=100\ncorpus=cjk-12-distinct\n" +
                    "validation=${validation.snapshot()}\nmeasurement=$snap\n")
            }
        } finally {
            recorder?.close(); feed?.cancelAndJoin(); foreground.releaseForegroundPin()
            withContext(NonCancellable + Dispatchers.Swing) { lifetime?.requestClose { fullscreen?.apply(false); window.dispose() } }
            withContext(NonCancellable + Dispatchers.IO) { player?.release() }
            capture.close()
            before.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
            Files.newBufferedWriter(directory.resolve("observer.csv")).use { writer ->
                writer.appendLine("kind,frame_time_ns,start_ns,end_ns,video_position_ms,danmaku_position_ms,visible_count")
                rows.forEach { writer.appendLine(it.joinToString(",")) }
            }
        }
        assertTrue(!Files.readString(directory.resolve("capture/skiko-agent.log")).contains("FAILED="))
    }

    private fun whitePixels(image: BufferedImage): Int {
        var count = 0
        for (y in 0 until image.height / 2) for (x in image.width / 4 until image.width * 3 / 4)
            if (image.getRGB(x, y) and 0xFFFFFF == 0xFFFFFF) count++
        return count
    }
    private fun actualRenderer(component: Component): String? {
        val type = Class.forName("org.jetbrains.skiko.SkiaLayer")
        if (type.isInstance(component)) return component.javaClass.getMethod("getRenderApi").invoke(component).toString()
        if (component is Container) component.components.forEach { actualRenderer(it)?.let { name -> return name } }
        return null
    }
}

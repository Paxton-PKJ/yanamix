package me.paxton.yanamix.danmaku

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.awt.ComposeWindow
import java.awt.GraphicsEnvironment
import java.awt.Component
import java.awt.Container
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.util.UUID
import jdk.jfr.Recording
import jdk.jfr.consumer.RecordingFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.ui.DanmakuFrameSource
import me.paxton.yanamix.danmaku.ui.DanmakuHost
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.danmaku.ui.LocalDanmakuFrameSource
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DanmakuHostFrameSourceTest {
    // Same controlled-graphics termination budget as MediampLocalGraphicsMatrixTest;
    // it bounds a broken GPU/window test, not application playback or capture duration.
    @Test(timeout = 300_000)
    fun realComposeHostRecordsDefaultVBlankAndExplicitComposeMotion() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        assumeFalse(GraphicsEnvironment.isHeadless())
        val renderers = listOf("compose", null, null, "compose").map { runMode(it) }
        assertEquals(1, renderers.toSet().size, "Only frame source may vary across the balanced comparison")
    }

    private fun runMode(mode: String?) = runBlocking {
        val directory = Path.of("build/danmaku-host-frame-fixtures", UUID.randomUUID().toString()).toAbsolutePath()
        val frames = Files.createDirectories(directory.resolve("frames"))
        val oldMode = System.getProperty(DANMAKU_FRAME_SOURCE)
        val traceProperty = "yanamix.experiment.danmakuTraceDir"
        val oldTrace = System.getProperty(traceProperty)
        if (mode == null) System.clearProperty(DANMAKU_FRAME_SOURCE) else System.setProperty(DANMAKU_FRAME_SOURCE, mode)
        System.setProperty(traceProperty, frames.toString())
        val complete = CompletableDeferred<Unit>()
        val clockSamples = ArrayList<Long>()
        val state = DanmakuHostState().apply {
            repopulate(listOf(Danmaku(id = "synthetic", providerId = "fixture", playTimeMs = 0L,
                color = 0xFFFFFF, text = "FRAME PACING", location = DanmakuLocation.ROLLING)), currentPositionMs = 0L)
            setPaused(false)
        }
        var window: ComposeWindow? = null
        var frameOwner: DesktopDanmakuFrameSourceOwner? = null
        var actualRenderer: String? = null
        var sourceId: Long? = null
        val recording = Recording().apply { enable(DanmakuDisplayPulseEvent::class.java).withoutStackTrace(); start() }
        val watch = frames.fileSystem.newWatchService()
        frames.register(watch, ENTRY_CREATE)
        try {
            withContext(Dispatchers.Swing) {
                val lifetime = DesktopDanmakuFrameSourceOwner()
                frameOwner = lifetime
                val owner = ComposeWindow().apply { setSize(1280, 800); setLocationRelativeTo(null) }
                window = owner
                owner.setContent {
                    val actual = rememberDesktopDanmakuFrameSource(owner, mainWindowContainsPlayer = true, owner = lifetime)
                    sourceId = (actual as? WindowVBlankFrameSource)?.sourceId
                    val observed = remember(actual) { DanmakuFrameSource { callback ->
                        try {
                            actual.withFrameNanos { time ->
                                callback(time)
                                clockSamples.add(time)
                                // A diagnostic sample across many 6/12ms cycles, no runtime frame cap.
                                if (clockSamples.size == 240) complete.complete(Unit)
                            }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Throwable) { complete.completeExceptionally(failure); throw failure }
                    } }
                    CompositionLocalProvider(LocalDanmakuFrameSource provides observed) { DanmakuHost(state) }
                }
                owner.isVisible = true
            }
            complete.await()
            withContext(Dispatchers.Swing) {
                actualRenderer = checkNotNull(actualRenderApi(checkNotNull(window))) { "Actual Skiko renderer is unavailable" }
            }
        } finally {
            withContext(Dispatchers.Swing) { frameOwner?.requestClose { window?.dispose() } }
            recording.stop(); recording.dump(directory.resolve("pulses.jfr")); recording.close()
            if (oldMode == null) System.clearProperty(DANMAKU_FRAME_SOURCE) else System.setProperty(DANMAKU_FRAME_SOURCE, oldMode)
            if (oldTrace == null) System.clearProperty(traceProperty) else System.setProperty(traceProperty, oldTrace)
        }
        val csv = try {
            var result: Path? = null
            while (result == null) {
                Files.list(frames).use { items -> result = items.filter {
                    val name = it.fileName.toString()
                    name.endsWith(".csv") && !name.contains(".timeline.") && !name.contains(".checkpoints.")
                }.findFirst().orElse(null) }
                if (result == null) watch.take().also { it.pollEvents(); it.reset() }
            }
            checkNotNull(result)
        } finally { watch.close() }
        val text = Files.readAllLines(csv).filterNot { it.startsWith("#") }
        val header = text.first().split(',')
        val rows = text.drop(1).map { header.zip(it.split(',')).toMap() }
        val ticks = rows.filter { it["event"] == "tick" }
        val draws = rows.filter { it["event"] == "draw" }
        assertTrue(ticks.size >= 240)
        assertTrue(draws.any { it.getValue("rep_track").toInt() >= 0 && it.getValue("visible_count").toInt() > 0 })
        val first = ticks.first().getValue("frame_time_ns").toLong()
        ticks.forEach {
            assertEquals((it.getValue("frame_time_ns").toLong() - first) / 1_000_000.0,
                it.getValue("motion_pos_ms").toDouble(), 0.000001)
        }
        val allNative = RecordingFile.readAllEvents(directory.resolve("pulses.jfr"))
            .filter { it.eventType.name == "yanamix.DanmakuDisplayPulse" }
        val native = allNative.filter { it.getLong("sourceId") == sourceId }
        if (mode != "compose") {
            assertTrue(sourceId != null)
            val signals = native.map { it.getLong("signalNano") }.toSet()
            assertTrue(ticks.all { it.getValue("frame_time_ns").toLong() in signals })
            assertTrue(draws.filter { it.getValue("tick_seq").toLong() > 0 }.all { it.getValue("frame_time_ns").toLong() in signals })
            draws.filter { it.getValue("tick_seq").toLong() == 0L }.forEach {
                assertEquals(0L, it.getValue("frame_time_ns").toLong())
                assertEquals(0.0, it.getValue("motion_pos_ms").toDouble())
            }
        } else {
            assertTrue(sourceId == null)
            val foreignSignals = allNative.map { it.getLong("signalNano") }.toSet()
            assertTrue(ticks.none { it.getValue("frame_time_ns").toLong() in foreignSignals })
        }
        Files.writeString(directory.resolve("result.txt"), "mode=$mode\nticks=${ticks.size}\ndraws=${draws.size}\nnative_pulses=${native.size}\nforeign_native_pulses=${allNative.size-native.size}\nactual_renderer=$actualRenderer\n")
        checkNotNull(actualRenderer)
    }

    private fun actualRenderApi(component: Component): String? {
        val layer = Class.forName("org.jetbrains.skiko.SkiaLayer")
        if (layer.isInstance(component)) return component.javaClass.getMethod("getRenderApi").invoke(component).toString()
        if (component is Container) component.components.forEach { child -> actualRenderApi(child)?.let { return it } }
        return null
    }
}

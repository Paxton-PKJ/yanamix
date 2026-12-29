package me.paxton.yanamix.danmaku

import java.awt.EventQueue
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import jdk.jfr.Recording
import jdk.jfr.consumer.RecordingFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WindowVBlankFrameSourceTest {
    // Reuse the existing controlled-graphics test budget; never a playback limit.
    @Test(timeout = 300_000)
    fun actualWindowOutputProvidesMonotonicPulsesOnUiThread() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        assumeFalse(GraphicsEnvironment.isHeadless())
        val directory = Path.of("build/window-vblank-fixtures", UUID.randomUUID().toString())
        Files.createDirectories(directory)
        val samples = ArrayList<Long>()
        var sourceId = 0L
        val recording = Recording().apply { enable(DanmakuDisplayPulseEvent::class.java).withoutStackTrace(); start() }
        runBlocking(Dispatchers.Swing) {
            val window = Frame("Danmaku VBlank controlled fixture").apply {
                setSize(640, 360); setLocationRelativeTo(null); isVisible = true
            }
            val source = WindowVBlankFrameSource(window)
            sourceId = source.sourceId
            try {
                // Twelve physical pulses validate the ABI and callback context,
                // not a particular refresh rate or a smoothness acceptance limit.
                repeat(12) {
                    source.withFrameNanos { time ->
                        assertTrue(EventQueue.isDispatchThread())
                        samples.add(time)
                    }
                }
            } finally { source.close(); window.dispose() }
        }
        assertTrue(samples.zipWithNext().all { (a,b) -> b > a })
        recording.stop()
        recording.dump(directory.resolve("pulses.jfr"))
        recording.close()
        val events = RecordingFile.readAllEvents(directory.resolve("pulses.jfr"))
            .filter { it.eventType.name == "yanamix.DanmakuDisplayPulse" && it.getLong("sourceId") == sourceId }
        val recorded = events.map { it.getLong("signalNano") }.toSet()
        assertTrue(recorded.containsAll(samples))
        assertTrue(events.all { !it.getBoolean("failed") && it.stackTrace == null && it.getLong("signalNano") >= it.getLong("waitStartNano") })
        Files.writeString(directory.resolve("pulse-intervals-ms.txt"), samples.zipWithNext().joinToString("\n") { (a,b) -> ((b-a)/1_000_000.0).toString() })
    }
}

package me.paxton.yanamix.danmaku.ui

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.UUID
import jdk.jfr.Recording
import jdk.jfr.consumer.RecordingFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.danmaku.ui.atlas.DesktopAtlasTextRenderer

/** Runs alone in a fresh test JVM; no Brush class literal is referenced by this fixture. */
class DesktopAtlasDrawTypePreparationTest {
    @Test(timeout = 300_000)
    fun actualStartupWorkerResolvesTheFallbackBrushTypeBeforeDrawing() {
        val directory = Path.of(checkNotNull(System.getProperty("yanamix.atlas.classPreparationDirectory")))
        Files.createDirectories(directory)
        val output = directory.resolve("${UUID.randomUUID()}.jfr")
        Recording().use { recording ->
            recording.enable("jdk.ClassLoad").withThreshold(Duration.ZERO).withoutStackTrace()
            recording.start()
            val renderer = DesktopAtlasTextRenderer()
            try {
                renderer.awaitIdle()
            } finally {
                renderer.close()
                renderer.awaitClosed()
                recording.stop()
                recording.dump(output)
                println("CLASS_PREPARATION_JFR=$output")
            }
        }
        val loads = RecordingFile.readAllEvents(output).filter {
            it.eventType.name == "jdk.ClassLoad" &&
                it.getClass("loadedClass").name == "androidx.compose.ui.graphics.Brush"
        }
        assertEquals(1, loads.size, "The actual renderer preparation must resolve Brush before the first draw")
        assertTrue(loads.single().thread.javaName.startsWith("yanamix-danmaku-atlas-prepare-"),
            "Brush linkage belongs to the existing atlas CPU worker")
    }
}

package me.paxton.yanamix.danmaku.ui

import java.nio.file.Files
import jdk.jfr.Recording
import jdk.jfr.consumer.RecordingFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DanmakuUnifiedCallbackTest {
    @Test
    fun callbackRetainsMeasuredIntervalAndRealThreadIdentity() {
        val key = "yanamix.diagnostics.captureDir"
        val previous = System.getProperty(key)
        val directory = Files.createTempDirectory("yanamix-unified-callback-")
        try {
            System.setProperty(key, directory.toString())
            Recording().use { recording ->
                recording.enable(DanmakuCallbackEvent::class.java)
                recording.start()
                val trace = DesktopDanmakuFrameTrace(directory.resolve("frames.csv").toFile(), "fixture", "both")
                trace.recordTick(
                    frameTimeNanos = 100, arrivalNanos = 11, startNanos = 12, endNanos = 13, paused = false,
                    motionPosMs = 1.25, playbackSpeed = 1f, danmakuSpeed = 1f, visibleCount = 7,
                    hostWidth = 1920f, hostHeight = 1080f, canvasWidth = 1920f, canvasHeight = 1080f,
                    density = 1f, fontScale = 1f, strokeWidth = 2f, displayAreaRatio = 1f,
                    globalOffsetMs = 0, anchorResetPending = false,
                )
                trace.close()
                trace.exportThread!!.join()
                recording.stop()
                val jfr = directory.resolve("capture.jfr")
                recording.dump(jfr)
                val event = RecordingFile.readAllEvents(jfr).single { it.eventType.name == "yanamix.DanmakuCallback" }
                assertEquals("fixture", event.getString("sessionId"))
                assertEquals("tick", event.getString("kind"))
                assertEquals(1L, event.getLong("tickSequence"))
                assertEquals(100L, event.getLong("frameTimeNano"))
                assertEquals(11L, event.getLong("arrivalNano"))
                assertEquals(12L, event.getLong("startNano"))
                assertEquals(13L, event.getLong("endNano"))
                assertEquals(7, event.getInt("visibleCount"))
                assertEquals(Thread.currentThread().id, event.thread.javaThreadId)
                assertTrue(event.thread.osThreadId > 0)
            }
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
            directory.toFile().deleteRecursively()
        }
    }
}

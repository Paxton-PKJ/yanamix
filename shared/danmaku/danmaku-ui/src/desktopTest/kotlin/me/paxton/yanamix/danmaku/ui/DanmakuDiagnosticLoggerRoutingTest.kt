package me.paxton.yanamix.danmaku.ui

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogLevel
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger
import me.paxton.yanamix.danmaku.ui.atlas.DesktopAtlasTextRenderer

class DanmakuDiagnosticLoggerRoutingTest {
    private data class RecordedLog(
        val level: DanmakuDiagnosticLogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
    )

    @Test
    fun desktopAtlasTextRendererWorkerFailureRoutesToDanmakuDiagnosticLogger() {
        val records = CopyOnWriteArrayList<RecordedLog>()
        val logger = DanmakuDiagnosticLogger { level, tag, message, cause ->
            records += RecordedLog(level, tag, message, cause)
        }
        val initEntered = CountDownLatch(1)
        val allowFailure = CountDownLatch(1)
        val renderer = DesktopAtlasTextRenderer(
            initializeCapture = {
                initEntered.countDown()
                check(allowFailure.await(10, TimeUnit.SECONDS)) { "Timed out waiting for close()" }
                throw IllegalStateException("atlas init boom")
            },
            logger = logger,
        )
        try {
            assertTrue(initEntered.await(10, TimeUnit.SECONDS), "Atlas initializer must start before close()")
            renderer.close()
            allowFailure.countDown()
            assertFailsWith<IllegalStateException> {
                renderer.awaitClosed()
            }
        } finally {
            allowFailure.countDown()
            renderer.close()
        }

        assertTrue(
            records.any { record ->
                record.level == DanmakuDiagnosticLogLevel.Error &&
                    record.tag == "DanmakuAtlas" &&
                    record.cause is IllegalStateException &&
                    record.cause.message == "atlas init boom"
            },
            "Atlas worker failure must route through DanmakuDiagnosticLogger; captured=$records",
        )
    }

    @Test
    fun activeDanmakuMotionModeExperimentLogsInfoThroughDanmakuDiagnosticLogger() {
        val propertyKey = "yanamix.experiment.danmakuMode"
        val previous = System.getProperty(propertyKey)
        val records = CopyOnWriteArrayList<RecordedLog>()
        val logger = DanmakuDiagnosticLogger { level, tag, message, cause ->
            records += RecordedLog(level, tag, message, cause)
        }
        try {
            System.setProperty(propertyKey, "clock")
            val resolved = resolveDanmakuMotionMode(logger = logger)
            assertEquals(DanmakuMotionMode.CLOCK, resolved)
            assertEquals(1, records.size)
            assertEquals(DanmakuDiagnosticLogLevel.Info, records.single().level)
            assertEquals("DanmakuMotionMode", records.single().tag)
            assertTrue(records.single().message.contains("mode=CLOCK"))
        } finally {
            if (previous == null) {
                System.clearProperty(propertyKey)
            } else {
                System.setProperty(propertyKey, previous)
            }
        }
    }
}

package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger
import me.paxton.yanamix.videoplayer.api.diagnostics.debug

class DesktopMediampDiagnosticLoggerTest {
    private data class RecordedLog(
        val level: PlayerDiagnosticLogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
    )

    @Test
    fun anime4kControllerFailureAndDiagnosticsRouteToPlayerDiagnosticLogger() {
        val records = mutableListOf<RecordedLog>()
        val logger = PlayerDiagnosticLogger { level, tag, message, cause ->
            records += RecordedLog(level, tag, message, cause)
        }
        val failingHandle = object : DesktopMpvHandle {
            override fun getPropertyString(name: String): String = "original"
            override fun setPropertyString(name: String, value: String): Boolean = false
            override fun command(vararg args: String): Boolean = false
        }
        val controller = MpvVideoEnhancementController(failingHandle) { line ->
            logger.debug("Anime4K", line)
        }
        controller.setVideoSize(1280, 720)
        controller.setViewport(2560, 1440)

        val failure = assertFailsWith<IllegalStateException> {
            controller.setMode(VideoEnhancementMode.Performance)
        }
        assertTrue(failure.message.orEmpty().contains("mpv rejected video enhancement property"))
        assertTrue(
            records.any { it.level == PlayerDiagnosticLogLevel.Debug && it.tag == "Anime4K" && it.message.contains("effective=Performance") },
            "Anime4K diagnostics must route through PlayerDiagnosticLogger; captured=$records",
        )
        assertEquals(
            "Anime4K",
            records.first().tag,
        )
    }
}

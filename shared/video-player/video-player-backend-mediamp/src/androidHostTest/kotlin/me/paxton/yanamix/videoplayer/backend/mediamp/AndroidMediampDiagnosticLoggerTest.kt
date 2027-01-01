package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger

class AndroidMediampDiagnosticLoggerTest {
    private data class RecordedLog(
        val level: PlayerDiagnosticLogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
    )

    @Test
    fun uncaughtBackgroundCoroutineFailureRoutesToPlayerDiagnosticLoggerAndIgnoresCancellation(): Unit = runBlocking {
        val records = mutableListOf<RecordedLog>()
        val logger = PlayerDiagnosticLogger { level, tag, message, cause ->
            synchronized(records) {
                records += RecordedLog(level, tag, message, cause)
            }
        }
        val dispatcher = AndroidMediampEventDispatcher()
        val handler = createAndroidMediampExceptionHandler(
            eventDispatcher = dispatcher,
            currentSessionEpoch = { 1L },
            isReleased = { false },
            diagnosticLogger = logger,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
        try {
            val failingJob = scope.launch {
                throw IllegalStateException("android mediamp coroutine boom")
            }
            failingJob.join()

            val cancellingJob = scope.launch {
                throw CancellationException("normal cancellation")
            }
            cancellingJob.join()

            val snapshot = synchronized(records) { records.toList() }
            assertEquals(1, snapshot.size, "Only non-cancellation failures should be logged")
            val entry = snapshot.single()
            assertEquals(PlayerDiagnosticLogLevel.Error, entry.level)
            assertEquals("YanamixMediamp", entry.tag)
            assertTrue(entry.message.contains("android mediamp coroutine boom"))
            assertIs<IllegalStateException>(entry.cause)
        } finally {
            scope.cancel()
        }
    }
}

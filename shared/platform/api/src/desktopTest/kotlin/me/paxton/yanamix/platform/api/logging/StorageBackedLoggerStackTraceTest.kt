package me.paxton.yanamix.platform.api.logging

import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

class StorageBackedLoggerStackTraceTest {

    @Test
    fun capturesBoundedStackTraceOnlyForWarningAndErrorWithCause() = runBlocking {
        val dir = createTempDirectory("logger-stacktrace-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val storage = PersistentLogStorage(logsDirectory = dir, scope = scope)
        val maxLines = 6
        val maxChars = 320
        val logger = StorageBackedLogger(
            delegate = SilentLogger,
            sink = storage,
            scope = scope,
            maxStackTraceLines = maxLines,
            maxStackTraceChars = maxChars,
        )
        try {
            val deepCause = IllegalStateException("deep-failure").apply {
                stackTrace = Array(80) { idx ->
                    StackTraceElement("com.example.TraceSample", "step$idx", "TraceSample.kt", idx + 10)
                }
            }

            logger.log(LogLevel.Verbose, "T", "verbose-with-cause", cause = deepCause)
            logger.log(LogLevel.Debug, "T", "debug-with-cause", cause = deepCause)
            logger.log(LogLevel.Info, "T", "info-with-cause", cause = deepCause)
            logger.log(LogLevel.Warning, "T", "warning-no-cause", cause = null)
            logger.log(LogLevel.Warning, "T", "warning-with-cause", cause = deepCause)
            logger.log(LogLevel.Error, "T", "error-no-cause", cause = null)
            logger.log(LogLevel.Error, "T", "error-with-cause", cause = deepCause)

            logger.close()
            storage.flushToDisk()

            val inMemory = storage.readRecentLogs(maxCount = 20).associateBy { it.message }
            assertNull(inMemory.getValue("verbose-with-cause").stackTrace)
            assertNull(inMemory.getValue("debug-with-cause").stackTrace)
            assertNull(inMemory.getValue("info-with-cause").stackTrace)
            assertNull(inMemory.getValue("warning-no-cause").stackTrace)
            assertNull(inMemory.getValue("error-no-cause").stackTrace)

            for (key in listOf("warning-with-cause", "error-with-cause")) {
                val trace = assertNotNull(inMemory.getValue(key).stackTrace, "Expected stackTrace for $key")
                assertTrue("IllegalStateException: deep-failure" in trace)
                assertTrue(trace.length <= maxChars, "Expected length <= $maxChars, got ${trace.length}")
                assertTrue(trace.lines().size <= maxLines, "Expected lines <= $maxLines, got ${trace.lines().size}")
            }

            val persisted = storage.readThisSession(maxCount = 20).associateBy { it.message }
            assertEquals(inMemory.getValue("warning-with-cause").stackTrace, persisted.getValue("warning-with-cause").stackTrace)
            assertEquals(inMemory.getValue("error-with-cause").stackTrace, persisted.getValue("error-with-cause").stackTrace)
            assertNull(persisted.getValue("info-with-cause").stackTrace)
        } finally {
            storage.close()
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    private object SilentLogger : AppLogger {
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
    }
}

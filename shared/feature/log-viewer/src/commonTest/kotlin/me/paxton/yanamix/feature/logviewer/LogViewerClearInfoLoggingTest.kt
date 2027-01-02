package me.paxton.yanamix.feature.logviewer

import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore

class LogViewerClearInfoLoggingTest {

    private data class RecordedLog(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val context: LogContext?,
    )

    private class RecordingLogger : AppLogger {
        val entries = mutableListOf<RecordedLog>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += RecordedLog(level, tag, message, context)
        }
    }

    private class SimpleLogStorage : LogStorage {
        private val _changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 4).apply { tryEmit(Unit) }
        override val changes: Flow<Unit> = _changes.asSharedFlow()
        val entries = mutableListOf<LogEntry>()
        override suspend fun readRecentLogs(maxCount: Int, minLevel: LogLevel?): List<LogEntry> = entries.toList()
        override suspend fun readLogsByTag(tag: String, maxCount: Int, minLevel: LogLevel?): List<LogEntry> = emptyList()
        override suspend fun clearAllLogs() {
            entries.clear()
        }
        override suspend fun getLogCount(): Long = entries.size.toLong()
    }

    @Test
    fun clearLogsEmitsInfoInAppAndMpvLogViewers() = runTest {
        val logger = RecordingLogger()
        val storage = SimpleLogStorage()
        storage.entries += LogEntry(timestamp = 1L, level = LogLevel.Info, tag = "Test", message = "old")

        val scope = CoroutineScope(coroutineContext + Job())
        val workDispatcher = coroutineContext[ContinuationInterceptor]!!
        try {
            val appHolder = LogViewerStateHolder(
                logStorage = storage,
                scope = scope,
                workDispatcher = workDispatcher,
                logger = logger,
            )
            val mpvStore = MpvLogStore(scope = scope)
            mpvStore.write(rawLevel = 40, prefix = "cplayer", line = "playing", instanceHandle = 1L)
            val mpvHolder = MpvLogViewerStateHolder(
                store = mpvStore,
                scope = scope,
                workDispatcher = workDispatcher,
                logger = logger,
            )
            advanceUntilIdle()

            appHolder.clearLogs()
            mpvHolder.clearLogs()
            advanceUntilIdle()

            val infos = logger.entries.filter { it.level == LogLevel.Info }
            assertEquals(listOf("logs_cleared", "mpv_logs_cleared"), infos.mapNotNull { it.context?.operation })
            assertTrue(mpvStore.snapshot().entries.isEmpty(), "Clearing mpv logs must not write into MpvLogStore")
        } finally {
            scope.cancel()
        }
    }
}

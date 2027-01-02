package me.paxton.yanamix.feature.logviewer

import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore

@OptIn(ExperimentalCoroutinesApi::class)
class LogViewerOperationalErrorTest {

    @Test
    fun appLogViewerClearFailureUsesLocalizedErrorWithoutRawException() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val storage = object : LogStorage {
            private val _changes = MutableSharedFlow<Unit>(replay = 1)
            override val changes: Flow<Unit> = _changes.asSharedFlow()
            override suspend fun readRecentLogs(maxCount: Int, minLevel: LogLevel?): List<LogEntry> = emptyList()
            override suspend fun readLogsByTag(tag: String, maxCount: Int, minLevel: LogLevel?): List<LogEntry> = emptyList()
            override suspend fun clearAllLogs() {
                throw IllegalStateException("unlink /var/secret/app.log failed")
            }
            override suspend fun getLogCount(): Long = 0L
        }
        val holder = LogViewerStateHolder(
            logStorage = storage,
            scope = TestScope(dispatcher),
            workDispatcher = dispatcher,
        )
        advanceUntilIdle()

        holder.clearLogs()
        advanceUntilIdle()

        val error = assertIs<LogViewerUiState.Error>(holder.state.value)
        assertEquals(presentOperationalError(OperationalErrorCode.LogViewerClearFailed), error.message)
        assertFalse(error.message.contains("/var/secret/app.log"))
    }

    @Test
    fun mpvLogViewerReadFailureLogsCauseAndExposesLocalizedError() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logged = mutableListOf<Triple<LogLevel, String, Throwable?>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logged += Triple(level, tag, cause)
            }
        }
        val rawCause = IllegalStateException("mpv ring buffer lock failed /tmp/mpv")
        val failingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                throw rawCause
            }
        }
        val mpvStore = MpvLogStore(scope = TestScope(dispatcher))
        val holder = MpvLogViewerStateHolder(
            store = mpvStore,
            scope = TestScope(dispatcher),
            workDispatcher = failingDispatcher,
            logger = logger,
        )
        advanceUntilIdle()

        val error = assertIs<MpvLogViewerUiState.Error>(holder.state.value)
        assertEquals(presentOperationalError(OperationalErrorCode.MpvLogViewerReadFailed), error.message)
        assertFalse(error.message.contains("/tmp/mpv"))
        assertFalse(error.message.contains("mpv ring buffer"))

        val (level, tag, cause) = logged.single()
        assertEquals(LogLevel.Error, level)
        assertEquals("MpvLogViewerStateHolder", tag)
        assertEquals(rawCause, cause)
    }
}

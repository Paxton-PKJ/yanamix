package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogSink
import me.paxton.yanamix.platform.api.logging.StorageBackedLogger

class RootPageSettingsErrorReportingTest {

    private class RecordingLogger : AppLogger {
        data class Entry(
            val level: LogLevel,
            val tag: String,
            val message: String,
            val cause: Throwable?,
            val context: LogContext?,
        )
        val entries = mutableListOf<Entry>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += Entry(level, tag, message, cause, context)
        }
    }

    private class RecordingLogSink : LogSink {
        val entries = mutableListOf<LogEntry>()
        override suspend fun append(entry: LogEntry) {
            entries += entry
        }
    }

    @Test
    fun rootPageReadAndWriteFailuresSanitizeLogsAndSnackbarWithoutLeakingPathsOrSecrets() = runTest {
        val sensitiveError = IllegalStateException(
            "Permission denied C:\\Users\\alice\\AppData\\Local\\yanamix\\settings.properties " +
                "/home/alice/.config/yanamix/settings.properties token=secret_tok_99",
        )
        val consoleLogger = RecordingLogger()
        val recordingSink = RecordingLogSink()
        val logger = StorageBackedLogger(consoleLogger, recordingSink, this)
        val rawOnFailure = mutableListOf<Throwable>()
        val settingsWriteErrors = SettingsWriteErrors(logger = logger) { rawOnFailure += it }
        val shownSnackbars = mutableListOf<String>()

        settingsWriteErrors.reportRead("SearchStateHolder", "readSearchDisplayStyle", sensitiveError)
        reportRootPageSettingsWriteFailure(
            tag = "ServerManagementStateHolder",
            operation = "writeDisplayMode",
            error = sensitiveError,
            settingsWriteErrors = settingsWriteErrors,
            onShowSafeSnackbar = { shownSnackbars += it },
            language = AppDisplayLanguage.SimplifiedChinese,
        )
        reportRootPageSettingsWriteFailure(
            tag = "FavoritesStateHolder",
            operation = "writeFavoritesDisplayStyle:Movies",
            error = sensitiveError,
            settingsWriteErrors = settingsWriteErrors,
            onShowSafeSnackbar = { shownSnackbars += it },
            language = AppDisplayLanguage.English,
        )
        logger.close()

        assertEquals(listOf("设置保存失败", "Failed to save settings"), shownSnackbars)
        assertTrue(rawOnFailure.isEmpty())

        val sensitiveFragments = listOf(
            "C:\\Users",
            "settings.properties",
            "/home/alice",
            "secret_tok_99",
            "Permission denied",
        )
        shownSnackbars.forEach { text ->
            sensitiveFragments.forEach { fragment ->
                assertFalse(text.contains(fragment), "Snackbar leaked $fragment: $text")
            }
        }

        assertEquals(3, consoleLogger.entries.size)
        assertTrue(consoleLogger.entries[0].message.contains("readSearchDisplayStyle"))
        assertTrue(consoleLogger.entries[0].message.contains("IllegalStateException"))
        assertTrue(consoleLogger.entries[1].message.contains("writeDisplayMode"))
        assertTrue(consoleLogger.entries[1].message.contains("IllegalStateException"))
        assertTrue(consoleLogger.entries[2].message.contains("writeFavoritesDisplayStyle:Movies"))
        assertTrue(consoleLogger.entries[2].message.contains("IllegalStateException"))

        consoleLogger.entries.forEach { entry ->
            assertEquals(LogLevel.Error, entry.level)
            assertNull(entry.cause)
            sensitiveFragments.forEach { fragment ->
                assertFalse(entry.message.contains(fragment), "Console log leaked $fragment: ${entry.message}")
            }
        }

        assertEquals(3, recordingSink.entries.size)
        recordingSink.entries.forEach { entry ->
            assertNull(entry.throwableMessage)
            val serialized = entry.toString()
            sensitiveFragments.forEach { fragment ->
                assertFalse(serialized.contains(fragment), "Persistent log leaked $fragment: $serialized")
            }
        }
    }
}

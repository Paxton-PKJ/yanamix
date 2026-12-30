package me.paxton.yanamix.appshell

import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.feature.player.DanmakuBindingSaveOperation
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogSink
import me.paxton.yanamix.platform.api.logging.StorageBackedLogger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DanmakuSettingsWriteFailureHandlerTest {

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
    fun bindingSaveFailureShowsSafeLocalizedSnackbarAndLogsSanitizedDiagnosticsWithoutLeaks() = runTest {
        val rootCause = RuntimeException(
            "inner failure /var/private/secret.db?sig=nested_review_marker_51",
        )
        val sensitiveError = IllegalStateException(
            "SQLITE_READONLY C:\\Users\\alice\\AppData\\Local\\yanamix\\settings.db " +
                "/home/alice/.config/yanamix/bindings.json " +
                "https://cdn.example.invalid/danmaku?X-Amz-Signature=review_marker_51&token=secret_tok_99",
            rootCause,
        )
        val consoleLogger = RecordingLogger()
        val recordingSink = RecordingLogSink()
        val logger = StorageBackedLogger(consoleLogger, recordingSink, this)
        val rawSettingsWriteErrors = mutableListOf<Throwable>()
        val settingsWriteErrors = SettingsWriteErrors(logger = logger) { rawSettingsWriteErrors += it }
        val shownSnackbars = mutableListOf<String>()

        reportPlayerDanmakuSettingsWriteFailure(
            operation = DanmakuBindingSaveOperation,
            error = sensitiveError,
            settingsWriteErrors = settingsWriteErrors,
            appLogger = logger,
            onShowSafeSnackbar = { shownSnackbars += it },
            language = AppDisplayLanguage.SimplifiedChinese,
        )
        reportPlayerDanmakuSettingsWriteFailure(
            operation = DanmakuBindingSaveOperation,
            error = sensitiveError,
            settingsWriteErrors = settingsWriteErrors,
            appLogger = logger,
            onShowSafeSnackbar = { shownSnackbars += it },
            language = AppDisplayLanguage.English,
        )
        logger.close()

        // 1. Snackbar 出口在中英文下仅展示安全本地化的绑定保存失败文案，不泄漏路径、查询串或异常原文。
        assertEquals(
            listOf("弹幕选集绑定保存失败。", "Failed to save danmaku episode binding."),
            shownSnackbars,
        )
        val sensitiveFragments = listOf(
            "C:\\Users",
            "settings.db",
            "/home/alice",
            "bindings.json",
            "X-Amz-Signature",
            "review_marker_51",
            "secret_tok_99",
            "SQLITE_READONLY",
            "/var/private/secret.db",
            "nested_review_marker_51",
        )
        shownSnackbars.forEach { text ->
            sensitiveFragments.forEach { fragment ->
                assertFalse(text.contains(fragment), "Snackbar leaked $fragment: $text")
            }
        }

        // 2. 不走 SettingsWriteErrors 的异常原文 Snackbar，控制台与持久化日志均只保留安全操作与异常类型。
        assertTrue(rawSettingsWriteErrors.isEmpty())
        assertEquals(2, consoleLogger.entries.size)
        consoleLogger.entries.forEach { entry ->
            assertEquals(LogLevel.Error, entry.level)
            assertEquals("PlayerDanmakuEffect", entry.tag)
            assertTrue(entry.message.contains("设置写入失败: $DanmakuBindingSaveOperation"), entry.message)
            assertTrue(entry.message.contains("IllegalStateException"), entry.message)
            assertTrue(entry.message.contains("RuntimeException"), entry.message)
            assertNull(entry.cause, "Raw Throwable must not be forwarded to console logger")
            val serialized = listOfNotNull(
                entry.tag,
                entry.message,
                entry.cause?.toString(),
                entry.context?.toString(),
            ).joinToString(" | ")
            sensitiveFragments.forEach { fragment ->
                assertFalse(serialized.contains(fragment), "Console log leaked $fragment: $serialized")
            }
        }

        assertEquals(2, recordingSink.entries.size)
        recordingSink.entries.forEach { entry ->
            assertEquals(LogLevel.Error, entry.level)
            assertEquals("PlayerDanmakuEffect", entry.tag)
            assertTrue(entry.message.contains("设置写入失败: $DanmakuBindingSaveOperation"), entry.message)
            assertTrue(entry.message.contains("IllegalStateException"), entry.message)
            assertTrue(entry.message.contains("RuntimeException"), entry.message)
            assertNull(entry.throwableMessage, "Persistent log must not store raw throwableMessage")
            val serialized = entry.toString()
            sensitiveFragments.forEach { fragment ->
                assertFalse(serialized.contains(fragment), "Persistent LogEntry leaked $fragment: $serialized")
            }
        }
    }

    @Test
    fun otherDanmakuSettingsWriteFailuresKeepExistingSettingsWriteErrorsBehavior() {
        val error = IllegalStateException("disk full")
        val logger = RecordingLogger()
        val rawSettingsWriteErrors = mutableListOf<Throwable>()
        val settingsWriteErrors = SettingsWriteErrors(logger = logger) { rawSettingsWriteErrors += it }
        val shownSafeSnackbars = mutableListOf<String>()

        reportPlayerDanmakuSettingsWriteFailure(
            operation = "弹幕渲染设置",
            error = error,
            settingsWriteErrors = settingsWriteErrors,
            appLogger = logger,
            onShowSafeSnackbar = { shownSafeSnackbars += it },
        )

        assertTrue(shownSafeSnackbars.isEmpty())
        assertEquals(listOf<Throwable>(error), rawSettingsWriteErrors)
        assertEquals(1, logger.entries.size)
        assertEquals("设置写入失败: 弹幕渲染设置", logger.entries.single().message)
        assertSame(error, logger.entries.single().cause)
    }
}

package me.paxton.yanamix.appshell

import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.feature.player.DanmakuBindingSaveOperation
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DanmakuSettingsWriteFailureHandlerTest {

    private class RecordingLogger : AppLogger {
        data class Entry(val level: LogLevel, val tag: String, val message: String, val cause: Throwable?)
        val entries = mutableListOf<Entry>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += Entry(level, tag, message, cause)
        }
    }

    @Test
    fun bindingSaveFailureLogsRawExceptionAndShowsSafeLocalizedSnackbarWithoutLeaks() {
        val sensitiveError = IllegalStateException(
            "SQLITE_READONLY C:\\Users\\alice\\AppData\\Local\\yanamix\\settings.db " +
                "/home/alice/.config/yanamix/bindings.json " +
                "https://cdn.example.invalid/danmaku?X-Amz-Signature=deadbeef&token=secret_tok_99",
        )
        val logger = RecordingLogger()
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
            "deadbeef",
            "secret_tok_99",
            "SQLITE_READONLY",
        )
        shownSnackbars.forEach { text ->
            sensitiveFragments.forEach { fragment ->
                assertFalse(text.contains(fragment), "Snackbar leaked $fragment: $text")
            }
        }

        // 2. 原始异常完整保留给 AppLogger 诊断，不走 SettingsWriteErrors 的异常原文 Snackbar。
        assertTrue(rawSettingsWriteErrors.isEmpty())
        assertEquals(2, logger.entries.size)
        logger.entries.forEach { entry ->
            assertEquals(LogLevel.Error, entry.level)
            assertEquals("PlayerDanmakuEffect", entry.tag)
            assertEquals("设置写入失败: $DanmakuBindingSaveOperation", entry.message)
            assertSame(sensitiveError, entry.cause)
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

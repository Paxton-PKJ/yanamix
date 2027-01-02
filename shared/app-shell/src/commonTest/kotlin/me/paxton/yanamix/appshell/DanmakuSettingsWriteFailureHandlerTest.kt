package me.paxton.yanamix.appshell

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.feature.player.DanmakuBindingSaveOperation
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
        private val mutex = Mutex()
        private val _entries = mutableListOf<LogEntry>()
        suspend fun snapshot(): List<LogEntry> = mutex.withLock { _entries.toList() }
        override suspend fun append(entry: LogEntry) {
            mutex.withLock {
                _entries += entry
            }
        }
    }

    @Test
    fun bindingSaveFailureShowsSafeLocalizedPlayerFeedbackAndLogsSanitizedDiagnosticsWithoutLeaks() = runTest {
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
        val shownFeedback = mutableListOf<String>()

        reportPlayerDanmakuSettingsWriteFailure(
            operation = DanmakuBindingSaveOperation,
            error = sensitiveError,
            appLogger = logger,
            isPlayerLocked = false,
            onShowPlayerFeedback = { shownFeedback += it },
            language = AppDisplayLanguage.SimplifiedChinese,
        )
        reportPlayerDanmakuSettingsWriteFailure(
            operation = DanmakuBindingSaveOperation,
            error = sensitiveError,
            appLogger = logger,
            isPlayerLocked = false,
            onShowPlayerFeedback = { shownFeedback += it },
            language = AppDisplayLanguage.English,
        )
        logger.close()

        // 1. 播放器局部反馈横幅在中英文下仅展示安全本地化的绑定保存失败文案，不泄漏路径、查询串或异常原文。
        assertEquals(
            listOf("弹幕选集绑定保存失败。", "Failed to save danmaku episode binding."),
            shownFeedback,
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
        shownFeedback.forEach { text ->
            sensitiveFragments.forEach { fragment ->
                assertFalse(text.contains(fragment), "Player feedback leaked $fragment: $text")
            }
        }

        // 2. 控制台与持久化日志均只保留安全操作与异常类型。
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

        val persistedEntries = recordingSink.snapshot()
        assertEquals(2, persistedEntries.size)
        persistedEntries.forEach { entry ->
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
    fun otherDanmakuSettingsWriteFailuresLogErrorAndRouteToPlayerFeedbackBanner() {
        val error = IllegalStateException("disk full /var/data/danmaku.db")
        val logger = RecordingLogger()
        val shownFeedback = mutableListOf<String>()

        reportPlayerDanmakuSettingsWriteFailure(
            operation = "弹幕渲染设置",
            error = error,
            appLogger = logger,
            isPlayerLocked = false,
            onShowPlayerFeedback = { shownFeedback += it },
            language = AppDisplayLanguage.SimplifiedChinese,
        )
        reportPlayerDanmakuSettingsWriteFailure(
            operation = "弹幕渲染设置",
            error = error,
            appLogger = logger,
            isPlayerLocked = false,
            onShowPlayerFeedback = { shownFeedback += it },
            language = AppDisplayLanguage.English,
        )

        assertEquals(
            listOf("弹幕设置保存失败，请稍后重试。", "Failed to save danmaku settings. Please try again."),
            shownFeedback,
        )
        shownFeedback.forEach { text ->
            assertFalse(text.contains("disk full"), "Raw exception text must not leak: $text")
        }
        assertEquals(2, logger.entries.size)
        assertEquals("设置写入失败: 弹幕渲染设置", logger.entries.first().message)
        assertSame(error, logger.entries.first().cause)
    }

    @Test
    fun danmakuSettingsWriteFailuresWhilePlayerLockedLogOnlyAndSuppressBanner() {
        val logger = RecordingLogger()
        val shownFeedback = mutableListOf<String>()

        reportPlayerDanmakuSettingsWriteFailure(
            operation = DanmakuBindingSaveOperation,
            error = IllegalStateException("locked write error"),
            appLogger = logger,
            isPlayerLocked = true,
            onShowPlayerFeedback = { shownFeedback += it },
        )
        reportPlayerDanmakuSettingsWriteFailure(
            operation = "弹幕渲染设置",
            error = IllegalStateException("locked render write error"),
            appLogger = logger,
            isPlayerLocked = true,
            onShowPlayerFeedback = { shownFeedback += it },
        )

        assertTrue(shownFeedback.isEmpty(), "Locked player must suppress feedback banner emission")
        assertEquals(2, logger.entries.size, "Diagnostics must still be recorded while locked")
    }
}

package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope
import me.paxton.yanamix.platform.api.logging.currentTraceId

class PlayerDanmakuLoggingTest {
    @Test
    fun toggleIsLoggedAsAPlayerDanmakuOperation() = runTest {
        val records = mutableListOf<Record>()

        logDanmakuToggle(CapturingLogger(records), enabled = false)

        val record = records.single()
        assertEquals(LogLevel.Info, record.level)
        assertEquals("关闭弹幕", record.message)
        assertEquals(LogDomain.Danmaku, record.context?.domain)
        assertEquals("切换弹幕总开关", record.context?.operation)
        assertTrue(record.traceId != null)
        assertEquals(PlayerPageScope, record.pageScope)
    }

    @Test
    fun persistenceFailureStaysInsideTheSameOperationShape() = runTest {
        val records = mutableListOf<Record>()

        logDanmakuToggle(CapturingLogger(records), enabled = true, error = IllegalStateException("disk"))

        val record = records.single()
        assertEquals(LogLevel.Warning, record.level)
        assertTrue("失败" in record.message)
        assertEquals("切换弹幕总开关", record.context?.operation)
        assertTrue(record.traceId != null)
    }

    @Test
    fun disabledAutoLoadReasonIsNotAStandaloneLog() = runTest {
        val records = mutableListOf<Record>()

        logDanmakuAutoLoadSkipped(CapturingLogger(records))

        val record = records.single()
        assertEquals(LogLevel.Info, record.level)
        assertTrue("不加载弹幕" in record.message)
        assertEquals(LogDomain.Danmaku, record.context?.domain)
        assertEquals("自动加载弹幕", record.context?.operation)
        assertTrue(record.traceId != null)
        assertEquals(PlayerPageScope, record.pageScope)
    }

    @Test
    fun malformedBlocklistRegexEmitsWarningLogWithoutBreakingValidPatterns() {
        val records = mutableListOf<Record>()
        val entries = listOf(
            BlocklistEntry(pattern = "plain-keyword", isRegex = false, enabled = true),
            BlocklistEntry(pattern = "[unclosed-regex-secret", isRegex = true, enabled = true),
            BlocklistEntry(pattern = "spoiler\\s+\\d+", isRegex = true, enabled = true),
            BlocklistEntry(pattern = "[disabled-invalid", isRegex = true, enabled = false),
        )

        val compiled = compileBlocklistRegexes(entries, CapturingLogger(records))

        assertEquals(1, compiled.size)
        assertTrue(compiled.single().containsMatchIn("big spoiler 42 here"))
        val warning = records.single()
        assertEquals(LogLevel.Warning, warning.level)
        assertEquals(LogDomain.Danmaku, warning.context?.domain)
        assertTrue("index=1" in warning.message)
        assertFalse("unclosed-regex-secret" in warning.message)
    }

    private data class Record(
        val level: LogLevel,
        val message: String,
        val context: LogContext?,
        val traceId: String?,
        val pageScope: String?,
    )

    private class CapturingLogger(private val records: MutableList<Record>) : AppLogger {
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            records += Record(level, message, context, currentTraceId(), currentPageScope())
        }
    }
}

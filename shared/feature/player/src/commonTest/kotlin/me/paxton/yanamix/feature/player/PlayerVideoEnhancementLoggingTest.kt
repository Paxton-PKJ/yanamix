package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

class PlayerVideoEnhancementLoggingTest {
    @Test
    fun successfulModeChangeIsAnInfoApplicationLog() = runTest {
        val records = mutableListOf<Record>()
        logVideoEnhancementChange(CapturingLogger(records), VideoEnhancementMode.Quality)
        val record = records.single()
        assertEquals(LogLevel.Info, record.level)
        assertTrue("质量" in record.message)
        assertEquals(LogDomain.Playback, record.context?.domain)
        assertEquals("切换 Anime4K 画质增强档位", record.context?.operation)
        assertTrue(record.traceId != null)
        assertEquals(PlayerPageScope, record.pageScope)
    }

    @Test
    fun persistenceFailureIsAWarningApplicationLog() = runTest {
        val records = mutableListOf<Record>()
        logVideoEnhancementChange(CapturingLogger(records), VideoEnhancementMode.Performance, IllegalStateException("disk"))
        assertEquals(LogLevel.Warning, records.single().level)
        assertTrue("失败" in records.single().message)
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

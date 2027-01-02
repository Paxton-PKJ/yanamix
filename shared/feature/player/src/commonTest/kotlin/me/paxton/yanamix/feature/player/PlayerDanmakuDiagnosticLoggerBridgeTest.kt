package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogLevel
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

class PlayerDanmakuDiagnosticLoggerBridgeTest {
    private data class Captured(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    @Test
    fun bridgeForwardsDanmakuAtlasFailureToAppLoggerWithDanmakuDomain() {
        val captured = mutableListOf<Captured>()
        val appLogger = object : AppLogger {
            override fun log(
                level: LogLevel,
                tag: String,
                message: String,
                cause: Throwable?,
                context: LogContext?,
            ) {
                captured += Captured(level, tag, message, cause, context)
            }
        }
        val bridge = appLogger.toDanmakuDiagnosticLogger()
        val cause = IllegalStateException("atlas close failed")
        bridge.log(DanmakuDiagnosticLogLevel.Error, "DanmakuAtlas", "CPU workspace release failed", cause)
        bridge.log(DanmakuDiagnosticLogLevel.Warning, "DanmakuMotionMode", "unknown mode", null)

        assertEquals(2, captured.size)
        assertEquals(LogLevel.Error, captured[0].level)
        assertEquals("DanmakuAtlas", captured[0].tag)
        assertEquals("CPU workspace release failed", captured[0].message)
        assertSame(cause, captured[0].cause)
        assertEquals(LogDomain.Danmaku, captured[0].context?.domain)

        assertEquals(LogLevel.Warning, captured[1].level)
        assertEquals("DanmakuMotionMode", captured[1].tag)
        assertEquals(LogDomain.Danmaku, captured[1].context?.domain)
    }

    @Test
    fun nullAppLoggerReturnsNoopBridge() {
        val bridge = (null as AppLogger?).toDanmakuDiagnosticLogger()
        assertSame(DanmakuDiagnosticLogger.Noop, bridge)
    }
}

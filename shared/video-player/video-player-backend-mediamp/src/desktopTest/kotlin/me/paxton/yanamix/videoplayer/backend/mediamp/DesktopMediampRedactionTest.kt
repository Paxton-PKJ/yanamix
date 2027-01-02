package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.logging.LogRedactor
import me.paxton.yanamix.videoplayer.api.MpvOption
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import org.openani.mediamp.mpv.MPVLog

class DesktopMediampRedactionTest {

    @Test
    fun sensitiveCustomMpvOptionValuesAreMaskedWhileBenignOptionsArePreserved() {
        val headerOption = formatCustomMpvOptionForLog(
            MpvOption("http-header-fields", "Authorization: Bearer super-secret,X-Emby-Token: tok-123"),
        )
        assertEquals("http-header-fields=[REDACTED]", headerOption)
        assertFalse("super-secret" in headerOption)
        assertFalse("tok-123" in headerOption)

        val appendHeaderOption = formatCustomMpvOptionForLog(
            MpvOption("http-header-fields-append", "X-Emby-Token: tok-456"),
        )
        assertEquals("http-header-fields-append=[REDACTED]", appendHeaderOption)

        val proxyOption = formatCustomMpvOptionForLog(
            MpvOption("http-proxy", "http://alice:proxy-pass@proxy.local:8080"),
        )
        assertEquals("http-proxy=[REDACTED]", proxyOption)
        assertFalse("proxy-pass" in proxyOption)

        val configDirOption = formatCustomMpvOptionForLog(
            MpvOption("config-dir", "C:\\Users\\Alice\\AppData\\Roaming\\mpv"),
        )
        assertFalse("Alice" in configDirOption)
        assertTrue("config-dir=C:\\Users\\[REDACTED]\\AppData\\Roaming\\mpv" == configDirOption)

        val mediaBrowserOption = formatCustomMpvOptionForLog(
            MpvOption("script-opts", "X-MediaBrowser-Token=mb-secret-1"),
        )
        assertFalse("mb-secret-1" in mediaBrowserOption)
        assertTrue("X-MediaBrowser-Token=[REDACTED]" in mediaBrowserOption)

        assertEquals("hwdec=auto-safe", formatCustomMpvOptionForLog(MpvOption("hwdec", "auto-safe")))
    }

    @Test
    fun logBridgeRedactsLineBeforeStderrAndDiagnosticTraceWithoutRunningRedactorForVerboseWhenTraceDisabled() {
        val stderrLines = mutableListOf<String>()
        val traceLines = mutableListOf<String>()
        val sinkLines = mutableListOf<String>()
        var redactorCalls = 0
        val recordingSink = object : MpvLogSink {
            override fun beginSession(label: String?) = Unit
            override fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long) {
                sinkLines += line
            }
        }

        // Info line with trace enabled: both stderr and DiagnosticPlayerTrace receive redacted line.
        dispatchMediampLogMessage(
            level = MPVLog.INFO,
            prefix = "ffmpeg",
            line = "Opening https://u:p@stream.test/video.m3u8?api_key=tok-999&x-mediabrowser-token=mb-999 from /home/alice/cache",
            instanceHandle = 1L,
            logSink = recordingSink,
            logRedactor = {
                redactorCalls += 1
                LogRedactor.redact(it)
            },
            traceEnabled = true,
            emitTrace = { _, _, line -> traceLines += line },
            emitStderr = { stderrLines += it },
        )

        assertEquals(1, redactorCalls)
        assertEquals(1, stderrLines.size)
        assertEquals(1, traceLines.size)
        for (secret in listOf("u:p", "tok-999", "mb-999", "alice")) {
            assertFalse(secret in stderrLines.single(), "stderr leaked $secret: ${stderrLines.single()}")
            assertFalse(secret in traceLines.single(), "trace leaked $secret: ${traceLines.single()}")
        }
        assertTrue("stream.test/video.m3u8" in stderrLines.single())

        // Verbose line with trace disabled: redactor is skipped on callback thread; sink handles redaction async.
        dispatchMediampLogMessage(
            level = MPVLog.V,
            prefix = "cplayer",
            line = "verbose https://stream.test/?api_key=tok-verbose",
            instanceHandle = 1L,
            logSink = recordingSink,
            logRedactor = {
                redactorCalls += 1
                LogRedactor.redact(it)
            },
            traceEnabled = false,
            emitTrace = { _, _, line -> traceLines += line },
            emitStderr = { stderrLines += it },
        )

        assertEquals(1, redactorCalls, "Verbose lines with trace disabled must not run regex on callback thread")
        assertEquals(2, sinkLines.size)
    }
}

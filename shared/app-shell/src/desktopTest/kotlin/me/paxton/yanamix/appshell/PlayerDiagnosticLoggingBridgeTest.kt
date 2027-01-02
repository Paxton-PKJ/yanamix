package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger
import org.koin.dsl.module

class PlayerDiagnosticLoggingBridgeTest {
    private data class RecordedAppLog(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    @Test
    fun koinPlayerDiagnosticLoggerForwardsAllLevelsToAppLogger() {
        val recorded = mutableListOf<RecordedAppLog>()
        val fakeAppLogger = object : AppLogger {
            override fun log(
                level: LogLevel,
                tag: String,
                message: String,
                cause: Throwable?,
                context: LogContext?,
            ) {
                recorded += RecordedAppLog(level, tag, message, cause, context)
            }
        }
        val app = createYanamixApplication(
            platformModule = module { single<AppLogger> { fakeAppLogger } },
            dataModule = module {},
            datasourceModule = null,
            playerBackendModule = module {},
        )
        try {
            assertEquals(1, recorded.size)
            assertEquals(LogLevel.Info, recorded[0].level)
            assertEquals("YanamixApplication", recorded[0].tag)
            assertEquals("app_startup", recorded[0].context?.operation)
            recorded.clear()

            val diagnosticLogger = app.koin.get<PlayerDiagnosticLogger>()
            val boom = IllegalStateException("anime4k failed")
            diagnosticLogger.log(PlayerDiagnosticLogLevel.Debug, "Anime4K", "debug msg", null)
            diagnosticLogger.log(PlayerDiagnosticLogLevel.Info, "DesktopMediamp", "info msg", null)
            diagnosticLogger.log(PlayerDiagnosticLogLevel.Warning, "MediampScreenshot", "warn msg", null)
            diagnosticLogger.log(PlayerDiagnosticLogLevel.Error, "YanamixMediamp", "err msg", boom)

            assertEquals(4, recorded.size)
            assertEquals(LogLevel.Debug, recorded[0].level)
            assertEquals("Anime4K", recorded[0].tag)
            assertEquals(LogLevel.Info, recorded[1].level)
            assertEquals(LogLevel.Warning, recorded[2].level)
            assertEquals(LogLevel.Error, recorded[3].level)
            assertEquals("YanamixMediamp", recorded[3].tag)
            assertEquals("err msg", recorded[3].message)
            assertSame(boom, recorded[3].cause)
        } finally {
            app.close()
        }
    }
}

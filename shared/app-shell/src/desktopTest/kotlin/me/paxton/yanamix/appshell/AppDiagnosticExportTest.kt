package me.paxton.yanamix.appshell

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.appshell.di.FakeAppFileSystem
import me.paxton.yanamix.appshell.di.FakeNetworkMonitor
import me.paxton.yanamix.appshell.di.FakePlatformServices
import me.paxton.yanamix.appshell.di.FakeSecureStorage
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.di.FakeSystemLanguageProvider
import me.paxton.yanamix.appshell.di.FakeTokenStore
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.platform.api.appearance.FixedSystemAppearanceProvider
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleExporter
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleRequest
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportErrorCode
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportResult
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.network.NetworkType
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.i18n.presentDiagnosticExportError
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore

@OptIn(ExperimentalCoroutinesApi::class)
class AppDiagnosticExportTest {

    private data class LoggedEntry(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    private class RecordingLogger : AppLogger {
        val entries = mutableListOf<LoggedEntry>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += LoggedEntry(level, tag, message, cause, context)
        }
    }

    private fun testPlatformServices(
        logger: AppLogger,
        logsPath: String = "/tmp/yanamix-test-logs",
    ): FakePlatformServices {
        val baseFs = FakeAppFileSystem()
        val fs = object : AppFileSystem by baseFs {
            override val directories: AppDirectories = baseFs.directories.copy(
                logs = FileRef(logsPath),
            )
        }
        return FakePlatformServices(
            tokenStore = FakeTokenStore(),
            secureStorage = FakeSecureStorage(),
            settingsStore = FakeSettingsStore(),
            systemLanguageProvider = FakeSystemLanguageProvider("zh-CN"),
            systemAppearanceProvider = FixedSystemAppearanceProvider(),
            networkMonitor = FakeNetworkMonitor(),
            fileSystem = fs,
            logger = logger,
            crashReporter = NoopCrashReporter,
        )
    }

    @Test
    fun flushToDiskFailureLogsCauseShowsLocalizedSnackbarAndResetsInProgress() = runTest {
        val logger = RecordingLogger()
        val shownSnackbars = mutableListOf<AppSnackbarMessage>()
        val inProgressStates = mutableListOf<Boolean>()
        val rawCause = IllegalStateException("disk full at /var/secret/logs")
        var exporterCalled = false
        val exporter = object : DiagnosticBundleExporter {
            override suspend fun export(request: DiagnosticBundleRequest): DiagnosticExportResult {
                exporterCalled = true
                return DiagnosticExportResult.Saved(
                    bundlePath = FileRef("/tmp/x.zip"),
                    revealedDirectory = false,
                    summaryText = "ok",
                    showLocationDialog = false,
                )
            }
        }

        executeDiagnosticBundleExport(
            platformServices = testPlatformServices(logger),
            platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
            dataDiagnosticsConfig = DataDiagnosticsConfig.fake(),
            networkState = NetworkState(isOnline = true, type = NetworkType.Wifi),
            logStorage = null,
            mpvLogStore = null,
            exporter = exporter,
            logger = logger,
            snackbarManager = null,
            savedToastTemplate = "Saved: %1\$s",
            language = AppDisplayLanguage.SimplifiedChinese,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            onInProgressChanged = { inProgressStates += it },
            onShowSnackbar = { shownSnackbars += it },
            flushAppLogs = { throw rawCause },
        )

        assertFalse(exporterCalled)
        assertEquals(listOf(true, false), inProgressStates)

        val snackbar = shownSnackbars.single()
        assertEquals(AppSnackbarSeverity.Error, snackbar.severity)
        assertEquals(
            presentDiagnosticExportError(DiagnosticExportErrorCode.LogFlushFailed, AppDisplayLanguage.SimplifiedChinese),
            snackbar.text,
        )
        assertFalse(snackbar.text.contains("/var/secret/logs"))
        assertFalse(snackbar.text.contains("disk full"))

        val logged = logger.entries.single()
        assertEquals(LogLevel.Error, logged.level)
        assertEquals("AppDiagnosticExport", logged.tag)
        assertEquals(rawCause, logged.cause)
    }

    @Test
    fun exporterFailedResultLogsCauseShowsLocalizedSnackbarWithoutRawPathAndResetsInProgress() = runTest {
        val logger = RecordingLogger()
        val shownSnackbars = mutableListOf<AppSnackbarMessage>()
        val inProgressStates = mutableListOf<Boolean>()
        val rawCause = IllegalStateException("Cannot write to C:\\Users\\alice\\Downloads")
        val exporter = object : DiagnosticBundleExporter {
            override suspend fun export(request: DiagnosticBundleRequest): DiagnosticExportResult =
                DiagnosticExportResult.Failed(
                    code = DiagnosticExportErrorCode.ExportDirectoryUnavailable,
                    cause = rawCause,
                )
        }

        executeDiagnosticBundleExport(
            platformServices = testPlatformServices(logger),
            platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
            dataDiagnosticsConfig = DataDiagnosticsConfig.fake(),
            networkState = NetworkState(isOnline = true, type = NetworkType.Wifi),
            logStorage = null,
            mpvLogStore = null,
            exporter = exporter,
            logger = logger,
            snackbarManager = null,
            savedToastTemplate = "Saved: %1\$s",
            language = AppDisplayLanguage.English,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            onInProgressChanged = { inProgressStates += it },
            onShowSnackbar = { shownSnackbars += it },
        )

        assertEquals(listOf(true, false), inProgressStates)
        val snackbar = shownSnackbars.single()
        assertEquals(AppSnackbarSeverity.Error, snackbar.severity)
        assertEquals(
            presentDiagnosticExportError(
                DiagnosticExportErrorCode.ExportDirectoryUnavailable,
                AppDisplayLanguage.English,
            ),
            snackbar.text,
        )
        assertFalse(snackbar.text.contains("C:\\Users\\alice\\Downloads"))

        val logged = logger.entries.single()
        assertEquals(LogLevel.Error, logged.level)
        assertEquals(rawCause, logged.cause)
    }

    @Test
    fun flushToDiskCancellationIsRethrownAndStillResetsInProgress() = runTest {
        val logger = RecordingLogger()
        val shownSnackbars = mutableListOf<AppSnackbarMessage>()
        val inProgressStates = mutableListOf<Boolean>()
        val exporter = object : DiagnosticBundleExporter {
            override suspend fun export(request: DiagnosticBundleRequest): DiagnosticExportResult =
                DiagnosticExportResult.Saved(
                    bundlePath = FileRef("/tmp/x.zip"),
                    revealedDirectory = false,
                    summaryText = "ok",
                    showLocationDialog = false,
                )
        }

        assertFailsWith<CancellationException> {
            executeDiagnosticBundleExport(
                platformServices = testPlatformServices(logger),
                platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
                dataDiagnosticsConfig = DataDiagnosticsConfig.fake(),
                networkState = NetworkState(isOnline = true, type = NetworkType.Wifi),
                logStorage = null,
                mpvLogStore = null,
                exporter = exporter,
                logger = logger,
                snackbarManager = null,
                savedToastTemplate = "Saved: %1\$s",
                language = AppDisplayLanguage.English,
                ioDispatcher = StandardTestDispatcher(testScheduler),
                onInProgressChanged = { inProgressStates += it },
                onShowSnackbar = { shownSnackbars += it },
                flushAppLogs = { throw CancellationException("user cancelled") },
            )
        }

        assertEquals(listOf(true, false), inProgressStates)
        assertTrue(logger.entries.isEmpty())
        assertTrue(shownSnackbars.isEmpty())
    }

    @Test
    fun mpvFlushSnapshotFailureLogsCauseShowsLocalizedSnackbarAndResetsInProgress() = runTest {
        val tempRoot = Files.createTempDirectory("yanamix-app-export-mpv-fail").toFile()
        try {
            val blockedLogsFile = tempRoot.resolve("logs-not-a-dir").apply { writeText("not-a-dir") }
            val logger = RecordingLogger()
            val shownSnackbars = mutableListOf<AppSnackbarMessage>()
            val inProgressStates = mutableListOf<Boolean>()
            val mpvScope = TestScope(StandardTestDispatcher(testScheduler))
            val mpvLogStore = MpvLogStore(scope = mpvScope)
            mpvLogStore.beginSession("Test")
            mpvLogStore.write(rawLevel = 40, prefix = "cplayer", line = "hello", instanceHandle = 1L)
            mpvScope.advanceUntilIdle()

            val exporter = object : DiagnosticBundleExporter {
                override suspend fun export(request: DiagnosticBundleRequest): DiagnosticExportResult =
                    DiagnosticExportResult.Saved(
                        bundlePath = FileRef("/tmp/x.zip"),
                        revealedDirectory = false,
                        summaryText = "ok",
                        showLocationDialog = false,
                    )
            }

            executeDiagnosticBundleExport(
                platformServices = testPlatformServices(logger, logsPath = blockedLogsFile.absolutePath),
                platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
                dataDiagnosticsConfig = DataDiagnosticsConfig.fake(),
                networkState = NetworkState(isOnline = true, type = NetworkType.Wifi),
                logStorage = null,
                mpvLogStore = mpvLogStore,
                exporter = exporter,
                logger = logger,
                snackbarManager = null,
                savedToastTemplate = "Saved: %1\$s",
                language = AppDisplayLanguage.SimplifiedChinese,
                ioDispatcher = StandardTestDispatcher(testScheduler),
                onInProgressChanged = { inProgressStates += it },
                onShowSnackbar = { shownSnackbars += it },
            )

            assertEquals(listOf(true, false), inProgressStates)
            val snackbar = shownSnackbars.single()
            assertEquals(AppSnackbarSeverity.Error, snackbar.severity)
            assertEquals(
                presentDiagnosticExportError(DiagnosticExportErrorCode.LogFlushFailed, AppDisplayLanguage.SimplifiedChinese),
                snackbar.text,
            )
            assertFalse(snackbar.text.contains(blockedLogsFile.absolutePath))
            val logged = logger.entries.single()
            assertEquals(LogLevel.Error, logged.level)
            assertEquals("diagnostic_export_failed", logged.context?.operation)
            assertEquals("failed", logged.context?.extras?.get(LogContext.EXTRA_DIAGNOSTIC_OUTCOME))
            assertTrue(logged.cause != null)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun savedAndSharedExportsEmitSingleSuccessInfoLogWithoutDuplicateEntries() = runTest {
        val savedLogger = RecordingLogger()
        val savedExporter = object : DiagnosticBundleExporter {
            override suspend fun export(request: DiagnosticBundleRequest): DiagnosticExportResult =
                DiagnosticExportResult.Saved(
                    bundlePath = FileRef("/tmp/diag.zip"),
                    revealedDirectory = false,
                    summaryText = "ok",
                    showLocationDialog = false,
                )
        }
        executeDiagnosticBundleExport(
            platformServices = testPlatformServices(savedLogger),
            platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
            dataDiagnosticsConfig = DataDiagnosticsConfig.fake(),
            networkState = NetworkState(isOnline = true, type = NetworkType.Wifi),
            logStorage = null,
            mpvLogStore = null,
            exporter = savedExporter,
            logger = savedLogger,
            snackbarManager = null,
            savedToastTemplate = "Saved: %1\$s",
            ioDispatcher = StandardTestDispatcher(testScheduler),
            onShowSnackbar = {},
        )
        val savedLog = savedLogger.entries.single()
        assertEquals(LogLevel.Info, savedLog.level)
        assertEquals("diagnostic_export_success", savedLog.context?.operation)
        assertEquals("saved", savedLog.context?.extras?.get(LogContext.EXTRA_DIAGNOSTIC_OUTCOME))

        val sharedLogger = RecordingLogger()
        val sharedExporter = object : DiagnosticBundleExporter {
            override suspend fun export(request: DiagnosticBundleRequest): DiagnosticExportResult =
                DiagnosticExportResult.Shared(
                    bundlePath = FileRef("/tmp/diag-shared.zip"),
                    summaryText = "ok",
                )
        }
        executeDiagnosticBundleExport(
            platformServices = testPlatformServices(sharedLogger),
            platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
            dataDiagnosticsConfig = DataDiagnosticsConfig.fake(),
            networkState = NetworkState(isOnline = true, type = NetworkType.Wifi),
            logStorage = null,
            mpvLogStore = null,
            exporter = sharedExporter,
            logger = sharedLogger,
            snackbarManager = null,
            savedToastTemplate = "Saved: %1\$s",
            ioDispatcher = StandardTestDispatcher(testScheduler),
            onShowSnackbar = {},
        )
        val sharedLog = sharedLogger.entries.single()
        assertEquals(LogLevel.Info, sharedLog.level)
        assertEquals("diagnostic_export_success", sharedLog.context?.operation)
        assertEquals("shared", sharedLog.context?.extras?.get(LogContext.EXTRA_DIAGNOSTIC_OUTCOME))
    }
}

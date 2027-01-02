package me.paxton.yanamix.appshell

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import me.paxton.yanamix.appshell.di.FakeAppFileSystem
import me.paxton.yanamix.appshell.di.FakeAppLogger
import me.paxton.yanamix.appshell.di.FakeNetworkMonitor
import me.paxton.yanamix.appshell.di.FakePlatformServices
import me.paxton.yanamix.appshell.di.FakeSecureStorage
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.di.FakeSystemLanguageProvider
import me.paxton.yanamix.appshell.di.FakeTokenStore
import me.paxton.yanamix.appshell.image.TestImageRequestPolicy
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.appearance.FixedSystemAppearanceProvider
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleExporter
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleRequest
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportResult
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogLevelController
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.network.NetworkType
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import org.koin.compose.KoinIsolatedContext
import org.koin.core.module.Module
import org.koin.dsl.module

@OptIn(ExperimentalTestApi::class)
class AppDetachedLogViewerExportTest {

    private class InMemoryLogStorage : LogStorage {
        private val _changes = MutableStateFlow(Unit)
        override val changes: Flow<Unit> = _changes
        override suspend fun readRecentLogs(maxCount: Int, minLevel: LogLevel?): List<LogEntry> = emptyList()
        override suspend fun readLogsByTag(tag: String, maxCount: Int, minLevel: LogLevel?): List<LogEntry> = emptyList()
        override suspend fun clearAllLogs() = Unit
        override suspend fun getLogCount(): Long = 0L
    }

    private fun testPlatformModule(
        tempDirectory: Path,
        exporter: DiagnosticBundleExporter,
        logLevelController: LogLevelController? = null,
    ): Module = module {
        val fileSystem = object : AppFileSystem by FakeAppFileSystem() {
            override val directories = AppDirectories(
                cache = FileRef(tempDirectory.resolve("cache").toString()),
                database = FileRef(tempDirectory.resolve("database").toString()),
                settings = FileRef(tempDirectory.resolve("settings").toString()),
                downloads = FileRef(tempDirectory.resolve("downloads").toString()),
                fonts = FileRef(tempDirectory.resolve("fonts").toString()),
                logs = FileRef(tempDirectory.resolve("logs").toString()),
            )
        }
        single<PlatformServices>(createdAtStart = true) {
            FakePlatformServices(
                tokenStore = FakeTokenStore(),
                secureStorage = FakeSecureStorage(),
                settingsStore = FakeSettingsStore(),
                systemLanguageProvider = FakeSystemLanguageProvider("zh-CN"),
                systemAppearanceProvider = FixedSystemAppearanceProvider(),
                networkMonitor = FakeNetworkMonitor(),
                fileSystem = fileSystem,
                logger = FakeAppLogger(),
                crashReporter = NoopCrashReporter,
            )
        }
        single<TokenStore> { get<PlatformServices>().tokenStore }
        single<SecureStorage> { get<PlatformServices>().secureStorage }
        single<SettingsStore> { get<PlatformServices>().settingsStore }
        single<SystemLanguageProvider> { get<PlatformServices>().systemLanguageProvider }
        single<SystemAppearanceProvider> { get<PlatformServices>().systemAppearanceProvider }
        single<NetworkMonitor> { get<PlatformServices>().networkMonitor }
        single<AppFileSystem> { get<PlatformServices>().fileSystem }
        single<AppLogger> { get<PlatformServices>().logger }
        single<CrashReporter> { get<PlatformServices>().crashReporter }
        single<DiagnosticBundleExporter> { exporter }
        single { ServerTokenResolver(get(), get()) }
        single<ImageRequestPolicy> { TestImageRequestPolicy }
        single<SqlDriver> { JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) }
        single { SqlCacheLifecycle(YanamixCache(get<SqlDriver>())) }
        single<LogStorage> { InMemoryLogStorage() }
        if (logLevelController != null) {
            single { logLevelController }
        }
    }

    @Test
    fun detachedLogViewerExportFeedbackShowsInDetachedSnackbarHost() =
        runDesktopComposeUiTest(width = 800, height = 600) {
            val tempDir = Files.createTempDirectory("app-detached-export-")
            val exportedPath = tempDir.resolve("downloads/yanamix-diagnostics-test.zip").toString()
            var exportCalls = 0
            var capturedRequest: DiagnosticBundleRequest? = null
            val logLevelController = LogLevelController(defaultLevel = LogLevel.Info)
            val fakeExporter = object : DiagnosticBundleExporter {
                override suspend fun export(request: DiagnosticBundleRequest): DiagnosticExportResult {
                    exportCalls += 1
                    capturedRequest = request
                    return DiagnosticExportResult.Saved(
                        bundlePath = FileRef(exportedPath),
                        summaryText = "Diagnostic summary",
                        revealedDirectory = true,
                        showLocationDialog = false,
                    )
                }
            }
            val application = createTestYanamixApplication(
                platformModule = testPlatformModule(tempDir, fakeExporter, logLevelController),
            )
            val platformServices = application.koin.get<PlatformServices>()
            val logStorage = application.koin.get<LogStorage>()
            val mainWindowManager = AppSnackbarManager()
            val globalTheme = AppGlobalTheme(
                themeMode = ThemeMode.Dark,
                systemInDark = true,
                seed = Color(0xFF6366F1),
                amoledBlack = false,
                systemAccentArgb = null,
                colorScheme = DarkColorScheme,
            )
            val exportCd = resolveAppString(
                AppLanguageSettings.lockedDisplayLanguage,
                AppStrings.log_viewer_export_bundle,
            )
            val expectedToast = resolveAppString(
                AppLanguageSettings.lockedDisplayLanguage,
                AppStrings.diagnostics_export_saved_toast,
                exportedPath,
            )

            try {
                setContent {
                    KoinIsolatedContext(context = application) {
                        val scope = rememberCoroutineScope()
                        val renderer: DetachedWindowRenderer = { spec -> spec.content() }
                        val detachedState = rememberAppDetachedLogViewerState(
                            appScope = scope,
                            logStorage = logStorage,
                            mpvLogStore = null,
                            detachedWindowRenderer = renderer,
                            onFailure = { _, _ -> },
                        )
                        SideEffect { detachedState.detachedState.value = true }

                        CompositionLocalProvider(LocalAppSnackbarManager provides mainWindowManager) {
                            AppDetachedLogViewerHost(
                                state = detachedState,
                                detachedWindowRenderer = renderer,
                                globalTheme = globalTheme,
                                uiFormFactor = UiFormFactor.Desktop,
                                platformServices = platformServices,
                                platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
                                dataDiagnosticsConfig = DataDiagnosticsConfig.fake(),
                                networkState = NetworkState(isOnline = true, type = NetworkType.Wifi),
                                logStorage = logStorage,
                                mpvLogStore = null,
                                logLevelController = logLevelController,
                            )
                        }
                    }
                }

                waitForIdle()
                onNodeWithContentDescription(exportCd).performClick()

                waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        onNodeWithText(expectedToast).assertIsDisplayed()
                        true
                    }.getOrDefault(false)
                }
                assertEquals(1, exportCalls)
                assertEquals("Info", capturedRequest?.manifestInfo?.activeLogLevel)
                assertEquals(false, capturedRequest?.manifestInfo?.diagnosticVerboseOverride)

                // Selecting a gated filter level (Debug) while activeCaptureMinLevel is Info shows AppSnackbar hint
                val lang = AppLanguageSettings.lockedDisplayLanguage
                val filterCd = resolveAppString(lang, AppStrings.log_viewer_filter_level_cd)
                val gatedDebugLabel = resolveAppString(
                    lang,
                    AppStrings.log_viewer_level_not_captured,
                    resolveAppString(lang, AppStrings.log_viewer_level_debug),
                )
                val expectedGatedToast = resolveAppString(
                    lang,
                    AppStrings.log_viewer_filter_gated_toast,
                    resolveAppString(lang, AppStrings.log_viewer_level_info),
                )
                onNodeWithContentDescription(filterCd).performClick()
                waitForIdle()
                onNodeWithText(gatedDebugLabel).assertIsDisplayed().performClick()

                waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        onNodeWithText(expectedGatedToast).assertIsDisplayed()
                        true
                    }.getOrDefault(false)
                }
            } finally {
                application.close()
                tempDir.toFile().deleteRecursively()
            }
        }
}

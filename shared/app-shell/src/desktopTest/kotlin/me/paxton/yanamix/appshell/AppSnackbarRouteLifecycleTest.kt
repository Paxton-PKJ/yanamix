package me.paxton.yanamix.appshell

import androidx.compose.material3.SnackbarDuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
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
import kotlin.test.assertNotNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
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
import me.paxton.yanamix.data.dataFakeModule
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.appearance.FixedSystemAppearanceProvider
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import org.koin.compose.KoinIsolatedContext
import org.koin.core.module.Module
import org.koin.dsl.module

@OptIn(ExperimentalTestApi::class)
class AppSnackbarRouteLifecycleTest {

    private class InMemoryLogStorage : LogStorage {
        private val _changes = MutableStateFlow(Unit)
        override val changes: Flow<Unit> = _changes
        override suspend fun readRecentLogs(maxCount: Int, minLevel: LogLevel?): List<LogEntry> = emptyList()
        override suspend fun readLogsByTag(tag: String, maxCount: Int, minLevel: LogLevel?): List<LogEntry> = emptyList()
        override suspend fun clearAllLogs() = Unit
        override suspend fun getLogCount(): Long = 0L
    }

    private fun testPlatformModule(tempDirectory: Path): Module = module {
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
        single { ServerTokenResolver(get(), get()) }
        single<ImageRequestPolicy> { TestImageRequestPolicy }
        single<SqlDriver> { JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) }
        single { SqlCacheLifecycle(YanamixCache(get<SqlDriver>())) }
        single<LogStorage> { InMemoryLogStorage() }
    }

    @Test
    fun changingCurrentRouteInYanamixAppClearsActiveSnackbarPerAdr0065() =
        runDesktopComposeUiTest(width = 1100, height = 760) {
            val tempDir = Files.createTempDirectory("app-snackbar-route-")
            val platformModule = testPlatformModule(tempDir)
            val application = createTestYanamixApplication(platformModule = platformModule)
            val settingsLabel = resolveAppString(
                AppLanguageSettings.lockedDisplayLanguage,
                AppStrings.app_shell_nav_settings,
            )
            var capturedManager: AppSnackbarManager? = null

            try {
                setContent {
                    YanamixApp(
                        platformModule = platformModule,
                        dataModule = dataFakeModule,
                        datasourceModule = null,
                        playerBackendModule = fakePlayerBackendModule,
                        application = application,
                        platformDiagnosticsConfig = PlatformDiagnosticsConfig.fake(),
                        playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
                        windowOverlay = {
                            val manager = LocalAppSnackbarManager.current
                            SideEffect { capturedManager = manager }
                        },
                    )
                }

                waitUntil(timeoutMillis = 10_000L) {
                    capturedManager != null &&
                        runCatching {
                            onNodeWithContentDescription(settingsLabel).assertIsDisplayed()
                            true
                        }.getOrDefault(false)
                }

                val snackbarManager = assertNotNull(capturedManager)
                runBlocking {
                    snackbarManager.show(
                        AppSnackbarMessage(
                            text = "Route-scoped notice",
                            severity = AppSnackbarSeverity.Warning,
                            duration = SnackbarDuration.Indefinite,
                        ),
                    )
                }
                waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        onNodeWithText("Route-scoped notice").assertIsDisplayed()
                        true
                    }.getOrDefault(false)
                }

                // Navigating to Settings changes currentRoute and must clear the active snackbar.
                onNodeWithContentDescription(settingsLabel).performClick()
                waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        onNodeWithText("Route-scoped notice").assertDoesNotExist()
                        true
                    }.getOrDefault(false)
                }
            } finally {
                application.close()
                tempDir.toFile().deleteRecursively()
            }
        }

    @Test
    fun detachedLogViewerHostMountsWithIndependentSnackbarHostOverlay() =
        runDesktopComposeUiTest(width = 800, height = 600) {
            val tempDir = Files.createTempDirectory("app-snackbar-detached-")
            val platformModule = testPlatformModule(tempDir)
            val application = createTestYanamixApplication(platformModule = platformModule)
            val mainWindowManager = AppSnackbarManager()
            val logStorage = InMemoryLogStorage()
            val globalTheme = AppGlobalTheme(
                themeMode = ThemeMode.Dark,
                systemInDark = true,
                seed = Color(0xFF6366F1),
                amoledBlack = false,
                systemAccentArgb = null,
                colorScheme = DarkColorScheme,
            )
            val detachedSpecHolder = mutableStateOf<DetachedWindowSpec?>(null)

            try {
                setContent {
                    KoinIsolatedContext(context = application) {
                        val scope = rememberCoroutineScope()
                        val renderer: DetachedWindowRenderer = { spec ->
                            SideEffect { detachedSpecHolder.value = spec }
                            spec.content()
                        }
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
                            )
                        }
                    }
                }

                waitForIdle()
                assertNotNull(detachedSpecHolder.value)

                // Messages enqueued on the main window manager must not leak into the detached log viewer host.
                runBlocking {
                    mainWindowManager.show(
                        AppSnackbarMessage(
                            text = "Main window only",
                            severity = AppSnackbarSeverity.Info,
                            duration = SnackbarDuration.Indefinite,
                        ),
                    )
                }
                waitForIdle()
                onNodeWithText("Main window only").assertDoesNotExist()
            } finally {
                application.close()
                tempDir.toFile().deleteRecursively()
            }
        }
}

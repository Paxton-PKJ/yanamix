package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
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
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.appearance.FixedSystemAppearanceProvider
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogLevelController
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.network.NetworkType
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LayoutProfile
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.adaptive.WindowSizeClass
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import org.koin.compose.KoinIsolatedContext
import org.koin.core.KoinApplication
import org.koin.core.module.Module
import org.koin.dsl.module

@OptIn(ExperimentalTestApi::class)
class AppDiagnosticsVerboseToggleTest {

    private fun testPlatformModule(
        tempDirectory: Path,
        settingsStore: SettingsStore,
        logLevelController: LogLevelController,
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
                settingsStore = settingsStore,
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
        single { logLevelController }
        single { ServerTokenResolver(get(), get()) }
        single<ImageRequestPolicy> { TestImageRequestPolicy }
        single<SqlDriver> { JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) }
        single { SqlCacheLifecycle(YanamixCache(get<SqlDriver>())) }
    }

    @Composable
    private fun DiagnosticsTestHarness(
        application: KoinApplication,
        platformServices: PlatformServices,
        snackbarManager: AppSnackbarManager,
        logLevelController: LogLevelController,
    ) {
        KoinIsolatedContext(context = application) {
            YanamixTheme(colorScheme = DarkColorScheme) {
                CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                    val navScope = rememberCoroutineScope()
                    val nav = remember(navScope) { AppNavigationState(holderScope = navScope) }
                    Box(Modifier.fillMaxSize()) {
                        DiagnosticsEntryContent(
                            nav = nav,
                            padding = PaddingValues(0.dp),
                            strings = resolveAppShellStrings(),
                            navigationLayout = YanamixNavigationLayout.Rail,
                            windowContentTopPadding = 0.dp,
                            orientationUi = OrientationUi.LandscapeUi,
                            uiFormFactor = UiFormFactor.Desktop,
                            windowSizeClass = WindowSizeClass.Expanded,
                            layoutProfile = LayoutProfile.DualPane,
                            inputProfile = InputProfile.Pointer,
                            adaptiveLayoutSize = AdaptiveLayoutSize.Pointer,
                            isTv = false,
                            platformServices = platformServices,
                            platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
                            dataDiagnosticsConfig = DataDiagnosticsConfig.fake(),
                            networkState = NetworkState(isOnline = true, type = NetworkType.Wifi),
                            logStorage = null,
                            mpvLogStore = null,
                            snackbarManager = snackbarManager,
                            logLevelController = logLevelController,
                        )
                        AppSnackbarHost(
                            manager = snackbarManager,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun togglingVerboseSwitchUpdatesCaptureLevelPersistsSettingAndShowsSnackbar() =
        runDesktopComposeUiTest(width = 900, height = 900) {
            val tempDir = Files.createTempDirectory("app-diag-verbose-")
            val settingsStore = FakeSettingsStore()
            val logLevelController = LogLevelController(
                defaultLevel = LogLevel.Info,
                settingsStore = settingsStore,
            )
            val application = createTestYanamixApplication(
                platformModule = testPlatformModule(tempDir, settingsStore, logLevelController),
            )
            val platformServices = application.koin.get<PlatformServices>()
            val snackbarManager = AppSnackbarManager()
            val lang = AppLanguageSettings.lockedDisplayLanguage
            val toggleTitle = resolveAppString(lang, AppStrings.diagnostics_verbose_logging_title)
            val enabledToast = resolveAppString(lang, AppStrings.diagnostics_verbose_logging_enabled_toast)
            val disabledToast = resolveAppString(lang, AppStrings.diagnostics_verbose_logging_disabled_toast)

            try {
                setContent {
                    DiagnosticsTestHarness(
                        application = application,
                        platformServices = platformServices,
                        snackbarManager = snackbarManager,
                        logLevelController = logLevelController,
                    )
                }

                waitForIdle()
                onNodeWithText("Info").performScrollTo().assertIsDisplayed()
                onNodeWithText(toggleTitle).performScrollTo().assertIsOff().performClick()

                waitUntil(timeoutMillis = 5_000L) {
                    logLevelController.currentLevel == LogLevel.Verbose
                }
                assertTrue(logLevelController.diagnosticVerboseEnabled.value)
                assertEquals(
                    true,
                    runBlocking { settingsStore.readBoolean(LogLevelController.DIAGNOSTIC_VERBOSE_OVERRIDE_KEY) },
                )
                onNodeWithText("Verbose").performScrollTo().assertIsDisplayed()
                onNodeWithText(toggleTitle).performScrollTo().assertIsOn()
                waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        onNodeWithText(enabledToast).assertIsDisplayed()
                        true
                    }.getOrDefault(false)
                }
                snackbarManager.tryDismissCurrent()
                waitForIdle()

                onNodeWithText(toggleTitle).performScrollTo().performClick()
                waitUntil(timeoutMillis = 5_000L) {
                    logLevelController.currentLevel == LogLevel.Info
                }
                assertFalse(logLevelController.diagnosticVerboseEnabled.value)
                assertEquals(
                    false,
                    runBlocking { settingsStore.readBoolean(LogLevelController.DIAGNOSTIC_VERBOSE_OVERRIDE_KEY) },
                )
                waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        onNodeWithText(disabledToast).assertIsDisplayed()
                        true
                    }.getOrDefault(false)
                }
            } finally {
                application.close()
                tempDir.toFile().deleteRecursively()
            }
        }

    @Test
    fun persistenceWriteFailureShowsSessionOnlyWarningSnackbarAndAppliesInMemoryOverride() =
        runDesktopComposeUiTest(width = 900, height = 900) {
            val tempDir = Files.createTempDirectory("app-diag-verbose-fail-")
            val failingSettingsStore = object : SettingsStore {
                override suspend fun readString(key: String): String? = null
                override suspend fun writeString(key: String, value: String?) = Unit
                override suspend fun readBoolean(key: String): Boolean? = null
                override suspend fun writeBoolean(key: String, value: Boolean?) {
                    throw IllegalStateException("disk read-only")
                }
            }
            var failureReported = false
            val logLevelController = LogLevelController(
                defaultLevel = LogLevel.Info,
                settingsStore = failingSettingsStore,
                onFailure = { _, _ -> failureReported = true },
            )
            val application = createTestYanamixApplication(
                platformModule = testPlatformModule(tempDir, failingSettingsStore, logLevelController),
            )
            val platformServices = application.koin.get<PlatformServices>()
            val snackbarManager = AppSnackbarManager()
            val lang = AppLanguageSettings.lockedDisplayLanguage
            val toggleTitle = resolveAppString(lang, AppStrings.diagnostics_verbose_logging_title)
            val persistFailedToast = resolveAppString(lang, AppStrings.diagnostics_verbose_logging_persist_failed_toast)

            try {
                setContent {
                    DiagnosticsTestHarness(
                        application = application,
                        platformServices = platformServices,
                        snackbarManager = snackbarManager,
                        logLevelController = logLevelController,
                    )
                }

                waitForIdle()
                onNodeWithText(toggleTitle).performScrollTo().performClick()

                waitUntil(timeoutMillis = 5_000L) {
                    logLevelController.currentLevel == LogLevel.Verbose && failureReported
                }
                waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        onNodeWithText(persistFailedToast).assertIsDisplayed()
                        true
                    }.getOrDefault(false)
                }
            } finally {
                application.close()
                tempDir.toFile().deleteRecursively()
            }
        }
}

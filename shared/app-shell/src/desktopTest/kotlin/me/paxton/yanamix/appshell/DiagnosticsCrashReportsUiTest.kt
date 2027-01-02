package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import me.paxton.yanamix.appshell.di.FakeAppLogger
import me.paxton.yanamix.appshell.di.FakeNetworkMonitor
import me.paxton.yanamix.appshell.di.FakePlatformServices
import me.paxton.yanamix.appshell.di.FakeSecureStorage
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.di.FakeSystemLanguageProvider
import me.paxton.yanamix.appshell.di.FakeTokenStore
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.appearance.FixedSystemAppearanceProvider
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.file.JvmAppFileSystem
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.network.NetworkType
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LayoutProfile
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.adaptive.WindowSizeClass
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication

@OptIn(ExperimentalTestApi::class)
class DiagnosticsCrashReportsUiTest {

    @Test
    fun displaysSavedCrashReportStatsAndClearsCrashFilesOnAction() = runDesktopComposeUiTest {
        val tempRoot = Files.createTempDirectory("yanamix-diag-ui-crashes-").toFile()
        val koinApp = koinApplication {}
        val holderScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val logsDir = File(tempRoot, "logs").apply { mkdirs() }
            val appLog = File(logsDir, "app-log-20270101-100000.txt").apply {
                writeText("app-log-entry\n", StandardCharsets.UTF_8)
            }
            val crash1 = File(logsDir, "crash-20270101-100100.txt").apply {
                writeText("crash-report-one-" + "a".repeat(200), StandardCharsets.UTF_8)
            }
            val crash2 = File(logsDir, "crash-20270101-100200.txt").apply {
                writeText("crash-report-two-" + "b".repeat(200), StandardCharsets.UTF_8)
            }
            val expectedCrashBytes = crash1.length() + crash2.length()

            val tempDirectories = AppDirectories(
                cache = FileRef(File(tempRoot, "cache").absolutePath),
                database = FileRef(File(tempRoot, "database").absolutePath),
                settings = FileRef(File(tempRoot, "settings").absolutePath),
                downloads = FileRef(File(tempRoot, "downloads").absolutePath),
                fonts = FileRef(File(tempRoot, "fonts").absolutePath),
                logs = FileRef(logsDir.absolutePath),
            )
            val tempFileSystem = object : JvmAppFileSystem() {
                override val directories: AppDirectories = tempDirectories
            }
            val platformServices = FakePlatformServices(
                tokenStore = FakeTokenStore(),
                settingsStore = FakeSettingsStore(),
                secureStorage = FakeSecureStorage(),
                systemLanguageProvider = FakeSystemLanguageProvider(),
                systemAppearanceProvider = FixedSystemAppearanceProvider(false),
                networkMonitor = FakeNetworkMonitor(),
                fileSystem = tempFileSystem,
                logger = FakeAppLogger(),
                crashReporter = NoopCrashReporter,
            )
            val snackbarManager = AppSnackbarManager()
            val nav = AppNavigationState(holderScope = holderScope)
            val language = AppLanguageSettings.lockedDisplayLanguage
            val clearActionLabel = resolveAppString(language, AppStrings.diagnostics_clear_crash_reports_action)
            val crashCountLabel = resolveAppString(language, AppStrings.diagnostics_label_crash_report_count)
            val crashFootprintLabel = resolveAppString(language, AppStrings.diagnostics_label_crash_report_disk_footprint)

            setContent {
                KoinIsolatedContext(context = koinApp) {
                    MaterialTheme {
                        DiagnosticsEntryContent(
                            nav = nav,
                            padding = PaddingValues(0.dp),
                            strings = resolveAppShellStrings(language),
                            navigationLayout = YanamixNavigationLayout.Rail,
                            windowContentTopPadding = 0.dp,
                            orientationUi = OrientationUi.LandscapeUi,
                            uiFormFactor = UiFormFactor.Desktop,
                            windowSizeClass = WindowSizeClass.Expanded,
                            layoutProfile = LayoutProfile.Grid,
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
                        )
                    }
                }
            }

            waitUntil(timeoutMillis = 5_000) {
                runCatching {
                    onNodeWithText("$expectedCrashBytes B").fetchSemanticsNode()
                    true
                }.getOrDefault(false)
            }

            onNodeWithText(crashCountLabel).performScrollTo().assertIsDisplayed()
            onNodeWithText("2").performScrollTo().assertIsDisplayed()
            onNodeWithText(crashFootprintLabel).performScrollTo().assertIsDisplayed()
            onNodeWithText("$expectedCrashBytes B").performScrollTo().assertIsDisplayed()

            onNodeWithText(clearActionLabel)
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
                .performClick()

            waitUntil(timeoutMillis = 5_000) {
                !crash1.exists() && !crash2.exists() &&
                    runCatching {
                        onNodeWithText("0 B").fetchSemanticsNode()
                        true
                    }.getOrDefault(false)
            }

            assertFalse(crash1.exists(), "Expected crash1 to be deleted")
            assertFalse(crash2.exists(), "Expected crash2 to be deleted")
            assertTrue(appLog.isFile, "Expected app-log-*.txt to remain untouched")
            assertEquals(0, logsDir.listFiles()?.count { it.name.startsWith("crash-") } ?: 0)

            onNodeWithText(clearActionLabel)
                .performScrollTo()
                .assertIsNotEnabled()
        } finally {
            holderScope.cancel()
            koinApp.close()
            tempRoot.deleteRecursively()
        }
    }
}

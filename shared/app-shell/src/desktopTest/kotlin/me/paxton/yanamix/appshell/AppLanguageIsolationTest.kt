package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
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
import me.paxton.yanamix.data.dataFakeModule
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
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
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.resolveAppString
import org.koin.compose.getKoin
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Independent language-isolation regression tests around the real [YanamixApp] entry point.
 *
 * Design boundaries verified here (without introducing any process-level mutable state):
 * - Default Composable entries and non-Composable entries consistently agree on
 *   [AppLanguageSettings.lockedDisplayLanguage] (`SimplifiedChinese`) regardless of the
 *   injected [SystemLanguageProvider] tag or host JVM [Locale.getDefault].
 * - Interleaved mounting and unmounting (both forward A->B->unmount A->unmount B and
 *   reverse A->B->unmount B->unmount A) of two real [YanamixApp] roots never mutates
 *   [Locale.getDefault] and never perturbs the surviving root's container or language state.
 * - The [YanamixApp] `detachedWindowRenderer` slot test exercises a **nested subtree** inside
 *   `runDesktopComposeUiTest`, explicitly distinct from a real OS native desktop window
 *   (`app/desktop/.../DesktopDetachedWindow.kt` calling Compose Desktop `Window(...)`).
 */
@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class AppLanguageIsolationTest {

    private class InMemoryLogStorage : LogStorage {
        private val _changes = MutableStateFlow(Unit)
        override val changes: Flow<Unit> = _changes
        override suspend fun readRecentLogs(maxCount: Int, minLevel: LogLevel?): List<LogEntry> = emptyList()
        override suspend fun readLogsByTag(tag: String, maxCount: Int, minLevel: LogLevel?): List<LogEntry> = emptyList()
        override suspend fun clearAllLogs() = Unit
        override suspend fun getLogCount(): Long = 0L
    }

    private fun isolatedPlatformModule(
        systemLanguageTag: String,
        tempDirectory: Path,
        includeLogStorage: Boolean = false,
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
                systemLanguageProvider = FakeSystemLanguageProvider(systemLanguageTag),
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
        // Match dev's LibraryAppColdStartupTest / AppLifetimeTest wiring when mounting YanamixApp with dataFakeModule.
        single { ServerTokenResolver(get(), get()) }
        single<ImageRequestPolicy> { TestImageRequestPolicy }
        single<SqlDriver> { JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) }
        single { SqlCacheLifecycle(YanamixCache(get<SqlDriver>())) }
        if (includeLogStorage) {
            single<LogStorage> { InMemoryLogStorage() }
        }
    }

    private fun assertNonComposableLanguageConsistent(platformServices: PlatformServices) {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)
        assertEquals("设置", resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.app_shell_nav_settings))
        assertEquals("设置", resolveAppShellStrings().backToSettings.removePrefix("返回"))

        val playerConfig = PlayerBackendDiagnosticsConfig.mediamp()
        val dataConfig = DataDiagnosticsConfig.emby(playerConfig)
        val expectedDescription = dataConfig.resolveStageDescription(AppDisplayLanguage.SimplifiedChinese)
        assertEquals(expectedDescription, dataConfig.resolveStageDescription())
        assertEquals(expectedDescription, dataConfig.stageDescription)

        val diagnosticsUiState = platformServices.toDiagnosticsUiState(
            platformDiagnosticsConfig = PlatformDiagnosticsConfig.fake(),
            dataDiagnosticsConfig = dataConfig,
            networkState = NetworkState(isOnline = true),
        )
        assertEquals(expectedDescription, diagnosticsUiState.stageDescription)
    }

    private fun deleteDirectoryRecursively(directory: Path) {
        if (Files.exists(directory)) {
            Files.walk(directory).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
            }
        }
    }

    @Test
    fun realAppEntryAndNonComposableApisAgreeOnLockedLanguageWithoutMutatingHostLocale() =
        runDesktopComposeUiTest(width = 1100, height = 760) {
            val initialHostLocale = Locale.getDefault()
            val tempDir = Files.createTempDirectory("app-language-isolation-single-")
            val platformModule = isolatedPlatformModule(
                systemLanguageTag = "en-US",
                tempDirectory = tempDir,
            )
            val application = createTestYanamixApplication(
                platformModule = platformModule,
            )
            var capturedKoin: Koin? = null
            var overlayLocalizedText: String? = null
            var overlayShellStrings: AppShellStrings? = null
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
                            val koin = getKoin()
                            val text = appStringResource(AppStrings.app_shell_nav_settings)
                            val strings = appShellStrings()
                            SideEffect {
                                capturedKoin = koin
                                overlayLocalizedText = text
                                overlayShellStrings = strings
                            }
                        },
                    )
                }
                waitForIdle()
                mainClock.advanceTimeBy(1_100)
                waitUntil { capturedKoin != null }
                waitForIdle()

                assertEquals(initialHostLocale, Locale.getDefault())
                assertSame(application.koin, capturedKoin)
                assertEquals("en-US", application.koin.get<SystemLanguageProvider>().currentLanguageTag())
                assertEquals("设置", overlayLocalizedText)
                assertEquals(resolveAppShellStrings(), overlayShellStrings)
                assertNonComposableLanguageConsistent(application.koin.get<PlatformServices>())
                assertTrue(
                    onAllNodes(hasText("设置")).fetchSemanticsNodes().isNotEmpty(),
                    "Real YanamixApp entry must render locked SimplifiedChinese navigation labels",
                )
            } finally {
                runOnUiThread { scene.setContent {} }
                waitForIdle()
                application.close()
                deleteDirectoryRecursively(tempDir)
            }

            assertEquals(initialHostLocale, Locale.getDefault())
            assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)
            assertEquals("设置", resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.app_shell_nav_settings))
        }

    @Test
    fun interleavedTwoAppRootsForwardUnmountPreservesHostLocaleAndSurvivingRoot() =
        verifyInterleavedTwoAppRoots(unmountFirstRootBeforeSecond = true)

    @Test
    fun interleavedTwoAppRootsReverseUnmountPreservesHostLocaleAndSurvivingRoot() =
        verifyInterleavedTwoAppRoots(unmountFirstRootBeforeSecond = false)

    private fun verifyInterleavedTwoAppRoots(unmountFirstRootBeforeSecond: Boolean) =
        runDesktopComposeUiTest(width = 1280, height = 760) {
            val initialHostLocale = Locale.getDefault()
            val tempDirA = Files.createTempDirectory("app-language-isolation-root-a-")
            val tempDirB = Files.createTempDirectory("app-language-isolation-root-b-")
            val platformModuleA = isolatedPlatformModule(
                systemLanguageTag = "en-US",
                tempDirectory = tempDirA,
            )
            val platformModuleB = isolatedPlatformModule(
                systemLanguageTag = "ja-JP",
                tempDirectory = tempDirB,
            )
            val appA = createTestYanamixApplication(
                platformModule = platformModuleA,
            )
            val appB = createTestYanamixApplication(
                platformModule = platformModuleB,
            )
            val mountA = mutableStateOf(true)
            val mountB = mutableStateOf(false)

            var koinA: Koin? = null
            var koinB: Koin? = null
            var textA: String? = null
            var textB: String? = null
            var disposedA = false
            var disposedB = false

            try {
                setContent {
                    Row(Modifier.fillMaxSize()) {
                        if (mountA.value) {
                            Box(Modifier.weight(1f)) {
                                DisposableEffect(Unit) {
                                    onDispose { disposedA = true }
                                }
                                YanamixApp(
                                    platformModule = platformModuleA,
                                    dataModule = dataFakeModule,
                                    datasourceModule = null,
                                    playerBackendModule = fakePlayerBackendModule,
                                    application = appA,
                                    platformDiagnosticsConfig = PlatformDiagnosticsConfig.fake(),
                                    playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
                                    windowOverlay = {
                                        val koin = getKoin()
                                        val text = appStringResource(AppStrings.app_shell_nav_library)
                                        SideEffect {
                                            koinA = koin
                                            textA = text
                                        }
                                    },
                                )
                            }
                        }
                        if (mountB.value) {
                            Box(Modifier.weight(1f)) {
                                DisposableEffect(Unit) {
                                    onDispose { disposedB = true }
                                }
                                YanamixApp(
                                    platformModule = platformModuleB,
                                    dataModule = dataFakeModule,
                                    datasourceModule = null,
                                    playerBackendModule = fakePlayerBackendModule,
                                    application = appB,
                                    platformDiagnosticsConfig = PlatformDiagnosticsConfig.fake(),
                                    playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
                                    windowOverlay = {
                                        val koin = getKoin()
                                        val text = appStringResource(AppStrings.app_shell_nav_search)
                                        SideEffect {
                                            koinB = koin
                                            textB = text
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                // 1. Mount root A first
                waitForIdle()
                mainClock.advanceTimeBy(1_100)
                waitUntil { koinA != null }
                assertEquals(initialHostLocale, Locale.getDefault())

                // 2. Mount root B while root A is still active
                runOnUiThread { mountB.value = true }
                waitForIdle()
                mainClock.advanceTimeBy(1_100)
                waitUntil { koinB != null }
                waitForIdle()

                val resolvedKoinA = assertNotNull(koinA)
                val resolvedKoinB = assertNotNull(koinB)
                val settingsA = resolvedKoinA.get<SettingsRepository>()
                val settingsB = resolvedKoinB.get<SettingsRepository>()
                assertSame(appA.koin, resolvedKoinA)
                assertSame(appB.koin, resolvedKoinB)
                assertNotSame(resolvedKoinA, resolvedKoinB)
                assertNotSame(settingsA, settingsB)
                assertEquals("en-US", resolvedKoinA.get<SystemLanguageProvider>().currentLanguageTag())
                assertEquals("ja-JP", resolvedKoinB.get<SystemLanguageProvider>().currentLanguageTag())
                assertEquals("媒体库", textA)
                assertEquals("搜索", textB)
                assertEquals(initialHostLocale, Locale.getDefault())
                assertNonComposableLanguageConsistent(appA.koin.get<PlatformServices>())
                assertNonComposableLanguageConsistent(appB.koin.get<PlatformServices>())

                // 3. Unmount either A (forward) or B (reverse) without touching the surviving root
                if (unmountFirstRootBeforeSecond) {
                    runOnUiThread { mountA.value = false }
                    waitForIdle()
                    assertTrue(disposedA, "Root A must leave composition")
                    assertFalse(disposedB, "Root B must remain mounted")
                    assertSame(appB.koin, koinB)
                    assertSame(settingsB, resolvedKoinB.get<SettingsRepository>())
                    assertEquals("ja-JP", resolvedKoinB.get<SystemLanguageProvider>().currentLanguageTag())
                    assertEquals("搜索", textB)
                    assertEquals(initialHostLocale, Locale.getDefault())
                    assertNonComposableLanguageConsistent(appB.koin.get<PlatformServices>())
                    assertTrue(
                        onAllNodes(hasText("设置")).fetchSemanticsNodes().isNotEmpty(),
                        "Surviving root B must continue rendering SimplifiedChinese UI",
                    )

                    runOnUiThread { mountB.value = false }
                    waitForIdle()
                    assertTrue(disposedB, "Root B must leave composition")
                } else {
                    runOnUiThread { mountB.value = false }
                    waitForIdle()
                    assertTrue(disposedB, "Root B must leave composition")
                    assertFalse(disposedA, "Root A must remain mounted")
                    assertSame(appA.koin, koinA)
                    assertSame(settingsA, resolvedKoinA.get<SettingsRepository>())
                    assertEquals("en-US", resolvedKoinA.get<SystemLanguageProvider>().currentLanguageTag())
                    assertEquals("媒体库", textA)
                    assertEquals(initialHostLocale, Locale.getDefault())
                    assertNonComposableLanguageConsistent(appA.koin.get<PlatformServices>())
                    assertTrue(
                        onAllNodes(hasText("设置")).fetchSemanticsNodes().isNotEmpty(),
                        "Surviving root A must continue rendering SimplifiedChinese UI",
                    )

                    runOnUiThread { mountA.value = false }
                    waitForIdle()
                    assertTrue(disposedA, "Root A must leave composition")
                }
            } finally {
                runOnUiThread { scene.setContent {} }
                waitForIdle()
                appA.close()
                appB.close()
                deleteDirectoryRecursively(tempDirA)
                deleteDirectoryRecursively(tempDirB)
            }

            assertEquals(initialHostLocale, Locale.getDefault())
            assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)
            assertEquals("设置", resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.app_shell_nav_settings))
        }

    /**
     * Verifies the `detachedWindowRenderer` slot contract on [YanamixApp].
     *
     * Note on scope distinction: here `detachedWindowRenderer` renders [DetachedWindowSpec.content]
     * as a **nested subtree** inside `runDesktopComposeUiTest`, NOT a real OS native window.
     * Real second-window creation lives in `app/desktop/.../DesktopDetachedWindow.kt` (`Window(...)`)
     * and requires a non-headless desktop display; both share the same parent-child composition
     * relationship where the detached log viewer inherits the main root's Koin container.
     */
    @Test
    fun detachedLogViewerNestedSubtreeInheritsRootContainerAndClosesWithoutMutatingHostLocale() =
        runDesktopComposeUiTest(width = 1100, height = 760) {
            val initialHostLocale = Locale.getDefault()
            val tempDir = Files.createTempDirectory("app-language-isolation-detached-")
            val platformModule = isolatedPlatformModule(
                systemLanguageTag = "en-US",
                tempDirectory = tempDir,
                includeLogStorage = true,
            )
            val application = createTestYanamixApplication(
                platformModule = platformModule,
            )
            var mainRootKoin: Koin? = null
            var detachedSubtreeKoin: Koin? = null
            var latestDetachedSpec: DetachedWindowSpec? = null
            var detachedSubtreeMounted = false
            var detachedSubtreeDisposed = false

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
                            val koin = getKoin()
                            SideEffect { mainRootKoin = koin }
                        },
                        detachedWindowRenderer = { spec ->
                            DisposableEffect(Unit) {
                                detachedSubtreeMounted = true
                                onDispose {
                                    detachedSubtreeMounted = false
                                    detachedSubtreeDisposed = true
                                }
                            }
                            val koin = getKoin()
                            SideEffect {
                                latestDetachedSpec = spec
                                detachedSubtreeKoin = koin
                            }
                            spec.content()
                        },
                    )
                }

                waitForIdle()
                mainClock.advanceTimeBy(1_100)
                waitUntil { mainRootKoin != null }
                waitForIdle()

                val mainSettings = mainRootKoin!!.get<SettingsRepository>()

                // Navigate to Settings -> Log Viewer -> Detach into detachedWindowRenderer slot
                onAllNodes(hasText("设置") and hasClickAction())[0].performClick()
                waitForIdle()
                waitUntil { onAllNodes(hasText("日志查看器")).fetchSemanticsNodes().isNotEmpty() }
                onAllNodes(hasText("日志查看器"))[0].performClick()
                waitForIdle()
                waitUntil {
                    onAllNodes(hasContentDescription("弹出为独立窗口")).fetchSemanticsNodes().isNotEmpty()
                }
                onAllNodes(hasContentDescription("弹出为独立窗口"))[0].performClick()
                waitForIdle()
                waitUntil { detachedSubtreeMounted && latestDetachedSpec != null }

                val spec = assertNotNull(latestDetachedSpec)
                assertEquals("日志查看器", spec.title)
                assertSame(mainRootKoin, detachedSubtreeKoin)
                assertEquals(initialHostLocale, Locale.getDefault())
                assertNonComposableLanguageConsistent(application.koin.get<PlatformServices>())

                // Close/reclaim the nested detached subtree and verify main root & host Locale stay intact
                runOnUiThread { spec.onCloseRequest() }
                waitForIdle()
                assertTrue(detachedSubtreeDisposed, "Detached nested subtree must dispose on close request")
                assertFalse(detachedSubtreeMounted)
                assertSame(mainRootKoin, application.koin)
                assertSame(mainSettings, application.koin.get<SettingsRepository>())
                assertEquals(initialHostLocale, Locale.getDefault())
                assertNonComposableLanguageConsistent(application.koin.get<PlatformServices>())
            } finally {
                runOnUiThread { scene.setContent {} }
                waitForIdle()
                application.close()
                deleteDirectoryRecursively(tempDir)
            }

            assertEquals(initialHostLocale, Locale.getDefault())
        }
}

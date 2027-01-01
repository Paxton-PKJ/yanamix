package me.paxton.yanamix.appshell.theme

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.appshell.ResolvedYanamixTheme
import me.paxton.yanamix.appshell.YanamixApplicationContext
import me.paxton.yanamix.appshell.createTestYanamixApplication
import me.paxton.yanamix.appshell.di.FakeAppFileSystem
import me.paxton.yanamix.appshell.di.FakeAppLogger
import me.paxton.yanamix.appshell.di.FakeNetworkMonitor
import me.paxton.yanamix.appshell.di.FakePlatformServices
import me.paxton.yanamix.appshell.di.FakeSecureStorage
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.di.FakeSystemLanguageProvider
import me.paxton.yanamix.appshell.di.FakeTokenStore
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import org.koin.dsl.module

@OptIn(ExperimentalTestApi::class)
class ResolvedYanamixThemeDarkCallbackTest {
    private class MutableSystemAppearanceProvider(
        initialDark: Boolean,
    ) : SystemAppearanceProvider {
        val darkFlow = MutableStateFlow(initialDark)
        override val isSystemInDarkTheme: StateFlow<Boolean> = darkFlow
        override val systemAccentColorArgb: StateFlow<Long?> = MutableStateFlow(null)
    }

    @Test
    fun resolvedThemeEmitsEffectiveDarkStateOnThemeModeAndSystemChanges() = runDesktopComposeUiTest {
        val appearance = MutableSystemAppearanceProvider(initialDark = false)
        val platformServices = FakePlatformServices(
            tokenStore = FakeTokenStore(),
            secureStorage = FakeSecureStorage(),
            settingsStore = FakeSettingsStore(),
            systemAppearanceProvider = appearance,
            systemLanguageProvider = FakeSystemLanguageProvider(),
            networkMonitor = FakeNetworkMonitor(),
            fileSystem = FakeAppFileSystem(),
            logger = FakeAppLogger(),
            crashReporter = NoopCrashReporter,
        )
        val platformModule = module {
            single<PlatformServices> { platformServices }
            single { platformServices.fileSystem }
            single { platformServices.settingsStore }
            single { platformServices.tokenStore }
            single { platformServices.secureStorage }
            single { platformServices.networkMonitor }
            single { platformServices.systemAppearanceProvider }
            single { platformServices.systemLanguageProvider }
            single { platformServices.logger }
            single { platformServices.crashReporter }
        }
        val application = createTestYanamixApplication(platformModule = platformModule)
        val settingsRepository = application.koin.get<SettingsRepository>()
        val observed = mutableListOf<Boolean>()

        try {
            setContent {
                YanamixApplicationContext(
                    application = application,
                    createApplication = { error("Pre-built KoinApplication must be reused") },
                ) {
                    ResolvedYanamixTheme(
                        onDarkThemeChanged = { observed += it },
                    ) {}
                }
            }
            waitForIdle()
            assertEquals(listOf(false), observed, "Initial Auto + system light should emit false")

            // OS switches to dark while ThemeMode.Auto is active.
            runOnIdle { appearance.darkFlow.value = true }
            waitForIdle()
            assertEquals(listOf(false, true), observed, "Auto mode should react to OS dark switch")

            // User explicitly chooses Light while OS is still dark.
            runBlocking { settingsRepository.setThemeMode(ThemeMode.Light) }
            waitForIdle()
            assertEquals(listOf(false, true, false), observed, "Explicit Light should override OS dark")

            // OS toggles back to light while explicit Light is active: no spurious toggle.
            runOnIdle { appearance.darkFlow.value = false }
            waitForIdle()
            assertEquals(listOf(false, true, false), observed, "Explicit Light should ignore OS change")

            // User explicitly chooses Dark while OS is light.
            runBlocking { settingsRepository.setThemeMode(ThemeMode.Dark) }
            waitForIdle()
            assertEquals(listOf(false, true, false, true), observed, "Explicit Dark should override OS light")

            // User returns to Auto while OS is light.
            runBlocking { settingsRepository.setThemeMode(ThemeMode.Auto) }
            waitForIdle()
            assertEquals(listOf(false, true, false, true, false), observed, "Returning to Auto should follow OS light")
        } finally {
            application.close()
        }
    }
}

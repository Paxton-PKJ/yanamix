package me.paxton.yanamix

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.os.LocaleListCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.Locale
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.appshell.ProvideAppLocale
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.appshell.rememberActiveAppLocaleTag
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.videoplayer.backend.mediamp.MediampVideoSurface

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val app = application as YanamixApplication
        val settingsRepository = app.container.koin.get<SettingsRepository>()
        setContent {
            val activeLocaleTag = rememberActiveAppLocaleTag(settingsRepository)
            val locale = remember(activeLocaleTag) {
                LocaleListCompat.forLanguageTags(activeLocaleTag)[0]
                    ?: Locale.forLanguageTag(activeLocaleTag)
            }
            SideEffect {
                if (Locale.getDefault() != locale) {
                    Locale.setDefault(locale)
                }
            }
            val baseConfiguration = LocalConfiguration.current
            val localizedConfiguration = remember(baseConfiguration, locale) {
                Configuration(baseConfiguration).apply {
                    setLocale(locale)
                    setLayoutDirection(locale)
                }
            }
            ProvideAppLocale(activeLocaleTag) {
                CompositionLocalProvider(
                    LocalConfiguration provides localizedConfiguration,
                ) {
                    YanamixApp(
                    application = app.container,
                    platformModule = app.platformModule,
                    dataModule = app.dataModule,
                    datasourceModule = app.datasourceModule,
                    playerBackendModule = app.playerBackendModule,
                    playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.mediampAndroid(),
                    playerVideoSurface = { player, modifier -> MediampVideoSurface(player, modifier) },
                    platformDiagnosticsConfig = PlatformDiagnosticsConfig.android(),
                    inputMode = InputMode.Touch,
                    uiFormFactor = UiFormFactor.Handheld,
                    systemBackHandler = { enabled, onBack ->
                        BackHandler(
                            enabled = enabled,
                            onBack = onBack,
                        )
                    },
                    // 移动端全屏语义：沉浸式隐藏系统栏 + 锁横屏；退出时恢复系统栏与自动方向。
                    onPlayerFullscreenChanged = { fullscreen ->
                        applyFullscreen(fullscreen)
                    },
                )
                }
            }
        }
    }

    private fun applyFullscreen(fullscreen: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (fullscreen) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

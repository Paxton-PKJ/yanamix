package me.paxton.yanamix

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.videoplayer.backend.mediamp.MediampVideoSurface

internal fun shouldUseLightSystemBars(
    isDarkTheme: Boolean,
    fullscreen: Boolean,
): Boolean = !isDarkTheme && !fullscreen

internal fun fullscreenRequestedOrientation(fullscreen: Boolean): Int =
    if (fullscreen) {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    } else {
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

class MainActivity : ComponentActivity() {
    private var isDarkTheme: Boolean = false
    private var isFullscreen: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val app = application as YanamixApplication
        setContent {
            YanamixApp(
                application = app.container,
                hasRealDataSource = true,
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
                onDarkThemeChanged = { darkTheme ->
                    isDarkTheme = darkTheme
                    applySystemBarAppearance()
                },
                // 移动端全屏语义：沉浸式隐藏系统栏 + 双向传感器横屏；退出时恢复系统栏、图标对比度与自动方向。
                onPlayerFullscreenChanged = { fullscreen ->
                    isFullscreen = fullscreen
                    applyFullscreen(fullscreen)
                },
            )
        }
    }

    private fun applySystemBarAppearance() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        val useLightBars = shouldUseLightSystemBars(
            isDarkTheme = isDarkTheme,
            fullscreen = isFullscreen,
        )
        controller.isAppearanceLightStatusBars = useLightBars
        controller.isAppearanceLightNavigationBars = useLightBars
    }

    private fun applyFullscreen(fullscreen: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (fullscreen) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        requestedOrientation = fullscreenRequestedOrientation(fullscreen)
        applySystemBarAppearance()
    }
}

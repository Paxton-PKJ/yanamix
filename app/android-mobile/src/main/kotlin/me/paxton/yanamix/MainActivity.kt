package me.paxton.yanamix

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

internal interface SystemBarsController {
    var systemBarsBehavior: Int
    var isAppearanceLightStatusBars: Boolean
        get() = false
        set(_) {}
    var isAppearanceLightNavigationBars: Boolean
        get() = false
        set(_) {}
    fun hide(types: Int)
    fun show(types: Int)
}

internal fun shouldUseLightSystemBars(
    isDarkTheme: Boolean,
    fullscreen: Boolean,
): Boolean = !isDarkTheme && !fullscreen

internal fun applySystemBarAppearance(
    controller: SystemBarsController,
    isDarkTheme: Boolean,
    fullscreen: Boolean,
) {
    val useLightBars = shouldUseLightSystemBars(
        isDarkTheme = isDarkTheme,
        fullscreen = fullscreen,
    )
    controller.isAppearanceLightStatusBars = useLightBars
    controller.isAppearanceLightNavigationBars = useLightBars
}

internal fun applyMobileFullscreen(
    fullscreen: Boolean,
    systemBarsController: SystemBarsController,
) {
    if (fullscreen) {
        systemBarsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        systemBarsController.hide(WindowInsetsCompat.Type.systemBars())
    } else {
        systemBarsController.show(WindowInsetsCompat.Type.systemBars())
    }
}

internal fun applyFullscreenSystemBars(
    controller: SystemBarsController,
    isDarkTheme: Boolean,
    fullscreen: Boolean,
) {
    applyMobileFullscreen(
        fullscreen = fullscreen,
        systemBarsController = controller,
    )
    applySystemBarAppearance(
        controller = controller,
        isDarkTheme = isDarkTheme,
        fullscreen = fullscreen,
    )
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
                // 移动端全屏语义：仅沉浸式隐藏/恢复系统栏并同步图标对比度，不强制锁定屏幕方向，由系统决定方向。
                onPlayerFullscreenChanged = { fullscreen ->
                    isFullscreen = fullscreen
                    applyFullscreen(fullscreen)
                },
            )
        }
    }

    private fun systemBarsController(): SystemBarsController {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        return object : SystemBarsController {
            override var systemBarsBehavior: Int
                get() = controller.systemBarsBehavior
                set(value) {
                    controller.systemBarsBehavior = value
                }

            override var isAppearanceLightStatusBars: Boolean
                get() = controller.isAppearanceLightStatusBars
                set(value) {
                    controller.isAppearanceLightStatusBars = value
                }

            override var isAppearanceLightNavigationBars: Boolean
                get() = controller.isAppearanceLightNavigationBars
                set(value) {
                    controller.isAppearanceLightNavigationBars = value
                }

            override fun hide(types: Int) {
                controller.hide(types)
            }

            override fun show(types: Int) {
                controller.show(types)
            }
        }
    }

    private fun applySystemBarAppearance() {
        applySystemBarAppearance(
            controller = systemBarsController(),
            isDarkTheme = isDarkTheme,
            fullscreen = isFullscreen,
        )
    }

    private fun applyFullscreen(fullscreen: Boolean) {
        applyFullscreenSystemBars(
            controller = systemBarsController(),
            isDarkTheme = isDarkTheme,
            fullscreen = fullscreen,
        )
    }
}

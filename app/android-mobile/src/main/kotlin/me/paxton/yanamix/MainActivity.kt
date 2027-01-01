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

class MainActivity : ComponentActivity() {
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
                // 移动端全屏语义：沉浸式隐藏系统栏（不锁定屏幕方向）；退出时恢复系统栏。
                onPlayerFullscreenChanged = { fullscreen ->
                    applyFullscreen(fullscreen)
                },
            )
        }
    }

    private fun applyFullscreen(fullscreen: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        applyMobileFullscreen(
            fullscreen = fullscreen,
            systemBarsController = object : SystemBarsController {
                override var systemBarsBehavior: Int
                    get() = controller.systemBarsBehavior
                    set(value) {
                        controller.systemBarsBehavior = value
                    }

                override fun hide(types: Int) {
                    controller.hide(types)
                }

                override fun show(types: Int) {
                    controller.show(types)
                }
            },
        )
    }
}

internal interface SystemBarsController {
    var systemBarsBehavior: Int
    fun hide(types: Int)
    fun show(types: Int)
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

package me.paxton.yanamix

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.remember
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.appshell.yanamixAppVersion
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.platform.android.androidPlatformModule
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.videoplayer.backend.mpv.mpvPlayerBackendModule

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            val platformModule = remember { androidPlatformModule(applicationContext) }
            val datasourceModule = remember { embyDatasourceModule(version = yanamixAppVersion) }
            val playerBackendModule = remember { mpvPlayerBackendModule() }
            YanamixApp(
                platformModule = platformModule,
                datasourceModule = datasourceModule,
                playerBackendModule = playerBackendModule,
                playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.mpv(),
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

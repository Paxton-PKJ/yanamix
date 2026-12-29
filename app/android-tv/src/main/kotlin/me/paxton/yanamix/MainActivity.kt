package me.paxton.yanamix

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
                platformDiagnosticsConfig = PlatformDiagnosticsConfig.android(
                    platformType = "Android TV 实现 (shared/platform/android)",
                ),
                inputMode = InputMode.Remote,
                uiFormFactor = UiFormFactor.Tv,
                systemBackHandler = { enabled, onBack ->
                    BackHandler(
                        enabled = enabled,
                        onBack = onBack,
                    )
                },
                // TV 全屏语义：进入播放器即自动全屏，沉浸式隐藏系统栏；不锁横屏（TV 固定横屏）。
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
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

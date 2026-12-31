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
                platformModule = app.platformModule,
                dataModule = app.dataModule,
                datasourceModule = app.datasourceModule,
                playerBackendModule = app.playerBackendModule,
                playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.mediampAndroid(),
                playerVideoSurface = { player, modifier -> MediampVideoSurface(player, modifier) },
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

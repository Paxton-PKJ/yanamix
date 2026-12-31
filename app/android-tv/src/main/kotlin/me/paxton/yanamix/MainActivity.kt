package me.paxton.yanamix

import android.os.Bundle
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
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
                platformDiagnosticsConfig = PlatformDiagnosticsConfig.androidTv(),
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isTvRemoteForwardedKey(event.keyCode)) {
            val composeHost = findComposeHostView()
            if (composeHost != null && (currentFocus == null || currentFocus is SurfaceView || !composeHost.hasFocus())) {
                composeHost.requestFocus()
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun findComposeHostView(): View? {
        val content = findViewById<ViewGroup>(android.R.id.content) ?: return null
        return if (content.childCount > 0) content.getChildAt(0) else null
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

internal fun isTvRemoteForwardedKey(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_CENTER,
    KeyEvent.KEYCODE_DPAD_UP,
    KeyEvent.KEYCODE_DPAD_DOWN,
    KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT,
    KeyEvent.KEYCODE_ENTER,
    KeyEvent.KEYCODE_NUMPAD_ENTER,
    KeyEvent.KEYCODE_MENU,
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    KeyEvent.KEYCODE_MEDIA_PLAY,
    KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_MEDIA_STOP,
    KeyEvent.KEYCODE_MEDIA_REWIND,
    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
    KeyEvent.KEYCODE_MEDIA_NEXT,
    KeyEvent.KEYCODE_MEDIA_PREVIOUS,
    KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD,
    KeyEvent.KEYCODE_MEDIA_STEP_FORWARD,
    KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
    KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
    KeyEvent.KEYCODE_HEADSETHOOK,
    -> true

    else -> false
}

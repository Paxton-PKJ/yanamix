package me.paxton.yanamix

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.remember
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.appshell.YanamixApp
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
            val datasourceModule = remember { embyDatasourceModule() }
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
            )
        }
    }
}

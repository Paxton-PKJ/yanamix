package me.paxton.yanamix

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.platform.android.androidPlatformModule

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            YanamixApp(
                platformModule = androidPlatformModule(applicationContext),
                datasourceModule = embyDatasourceModule(),
                platformDiagnosticsConfig = PlatformDiagnosticsConfig.android(
                    platformType = "Android TV 实现 (shared/platform/android)",
                ),
            )
        }
    }
}

@Preview
@Composable
fun AppAndroidPreview() {
    YanamixApp()
}

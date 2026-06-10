package me.paxton.yanamix

import androidx.compose.runtime.remember
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.platform.desktop.desktopPlatformModule
import me.paxton.yanamix.videoplayer.backend.mpv.mpvPlayerBackendModule
import java.awt.Dimension

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Yanamix",
    ) {
        window.minimumSize = Dimension(960, 640)
        val platformModule = remember { desktopPlatformModule() }
        val datasourceModule = remember { embyDatasourceModule() }
        val playerBackendModule = remember { mpvPlayerBackendModule() }
        YanamixApp(
            platformModule = platformModule,
            datasourceModule = datasourceModule,
            playerBackendModule = playerBackendModule,
            playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.mpv(),
            platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
        )
    }
}

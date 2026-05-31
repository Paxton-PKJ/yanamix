package me.paxton.yanamix

import androidx.compose.runtime.remember
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.platform.desktop.desktopPlatformModule
import java.awt.Dimension

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Yanamix",
    ) {
        window.minimumSize = Dimension(960, 640)
        val platformModule = remember { desktopPlatformModule() }
        val datasourceModule = remember { embyDatasourceModule() }
        YanamixApp(
            platformModule = platformModule,
            datasourceModule = datasourceModule,
            platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
        )
    }
}

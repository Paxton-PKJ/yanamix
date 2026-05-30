package me.paxton.yanamix

import androidx.compose.runtime.remember
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.platform.desktop.desktopPlatformModule
import java.awt.Dimension

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Yanamix",
    ) {
        window.minimumSize = Dimension(960, 640)
        val platformModule = remember { desktopPlatformModule() }
        YanamixApp(
            platformModule = platformModule,
            platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
        )
    }
}

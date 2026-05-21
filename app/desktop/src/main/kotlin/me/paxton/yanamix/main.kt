package me.paxton.yanamix

import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import me.paxton.yanamix.appshell.App

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Yanamix",
    ) {
        App()
    }
}

package me.paxton.yanamix.platform.api.file

import java.awt.Desktop
import java.io.File
import me.paxton.yanamix.platform.api.logging.reportLogStorageFailureToStderr

actual val canRevealDirectory: Boolean
    get() = Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)

actual fun revealDirectory(directory: FileRef): Boolean {
    if (!canRevealDirectory) return false
    return try {
        Desktop.getDesktop().open(File(directory.value))
        true
    } catch (e: Throwable) {
        reportLogStorageFailureToStderr("revealDirectory failed for ${directory.value}", e)
        false
    }
}

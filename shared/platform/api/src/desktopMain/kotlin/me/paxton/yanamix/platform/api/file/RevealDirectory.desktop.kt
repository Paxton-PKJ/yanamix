package me.paxton.yanamix.platform.api.file

import java.awt.Desktop
import java.io.File
import java.util.Locale
import me.paxton.yanamix.platform.api.logging.reportLogStorageFailureToStderr

actual val canRevealDirectory: Boolean
    get() = resolveCanRevealDirectory(
        desktopOpenSupported = isDesktopOpenSupported(),
        osName = System.getProperty("os.name").orEmpty(),
        pathEnv = System.getenv("PATH"),
    )

actual fun revealDirectory(directory: FileRef): Boolean {
    if (!canRevealDirectory) return false
    val desktopSupported = isDesktopOpenSupported()
    if (desktopSupported) {
        try {
            Desktop.getDesktop().open(File(directory.value))
            return true
        } catch (e: Throwable) {
            if (isLinuxOs() && isXdgOpenAvailable()) {
                return revealDirectoryWithXdgOpen(directory)
            }
            reportLogStorageFailureToStderr("revealDirectory failed for ${directory.value}", e)
            return false
        }
    }
    if (isLinuxOs() && isXdgOpenAvailable()) {
        return revealDirectoryWithXdgOpen(directory)
    }
    return false
}

internal fun isDesktopOpenSupported(): Boolean =
    Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)

internal fun isLinuxOs(osName: String = System.getProperty("os.name").orEmpty()): Boolean =
    osName.lowercase(Locale.ROOT).contains("linux")

internal fun isXdgOpenAvailable(
    pathEnv: String? = System.getenv("PATH"),
    pathSeparator: String = File.pathSeparator,
): Boolean = findExecutableInPath("xdg-open", pathEnv, pathSeparator) != null

internal fun findExecutableInPath(
    command: String,
    pathEnv: String? = System.getenv("PATH"),
    pathSeparator: String = File.pathSeparator,
): File? {
    if (pathEnv.isNullOrBlank()) return null
    for (dir in pathEnv.split(pathSeparator)) {
        if (dir.isBlank()) continue
        val candidate = File(dir, command)
        if (candidate.isFile && candidate.canExecute()) {
            return candidate
        }
    }
    return null
}

internal fun resolveCanRevealDirectory(
    desktopOpenSupported: Boolean,
    osName: String,
    pathEnv: String?,
    pathSeparator: String = File.pathSeparator,
): Boolean = desktopOpenSupported || (isLinuxOs(osName) && isXdgOpenAvailable(pathEnv, pathSeparator))

private fun revealDirectoryWithXdgOpen(directory: FileRef): Boolean = try {
    ProcessBuilder("xdg-open", directory.value)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    true
} catch (e: Throwable) {
    reportLogStorageFailureToStderr("revealDirectory failed for ${directory.value}", e)
    false
}

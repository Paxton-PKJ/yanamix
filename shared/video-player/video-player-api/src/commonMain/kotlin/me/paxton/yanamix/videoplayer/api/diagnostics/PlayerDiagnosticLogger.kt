package me.paxton.yanamix.videoplayer.api.diagnostics

enum class PlayerDiagnosticLogLevel {
    Debug,
    Info,
    Warning,
    Error,
}

/**
 * Lightweight diagnostic logger callback at the `:shared:video-player:video-player-api` boundary.
 *
 * Allows player backends to emit structured diagnostics without depending on `:shared:platform:api`.
 */
fun interface PlayerDiagnosticLogger {
    fun log(
        level: PlayerDiagnosticLogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
    )

    companion object {
        val Noop: PlayerDiagnosticLogger = PlayerDiagnosticLogger { _, _, _, _ -> }
    }
}

fun PlayerDiagnosticLogger.debug(tag: String, message: String, cause: Throwable? = null) {
    log(PlayerDiagnosticLogLevel.Debug, tag, message, cause)
}

fun PlayerDiagnosticLogger.info(tag: String, message: String, cause: Throwable? = null) {
    log(PlayerDiagnosticLogLevel.Info, tag, message, cause)
}

fun PlayerDiagnosticLogger.warn(tag: String, message: String, cause: Throwable? = null) {
    log(PlayerDiagnosticLogLevel.Warning, tag, message, cause)
}

fun PlayerDiagnosticLogger.error(tag: String, message: String, cause: Throwable? = null) {
    log(PlayerDiagnosticLogLevel.Error, tag, message, cause)
}

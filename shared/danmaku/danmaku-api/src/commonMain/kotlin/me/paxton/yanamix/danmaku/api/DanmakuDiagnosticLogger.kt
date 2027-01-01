package me.paxton.yanamix.danmaku.api

enum class DanmakuDiagnosticLogLevel {
    Debug,
    Info,
    Warning,
    Error,
}

/**
 * Lightweight diagnostic logger callback at the `:shared:danmaku:danmaku-api` boundary.
 *
 * Allows danmaku UI components to emit structured diagnostics without depending on `:shared:platform:api`.
 */
fun interface DanmakuDiagnosticLogger {
    fun log(
        level: DanmakuDiagnosticLogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
    )

    companion object {
        val Noop: DanmakuDiagnosticLogger = DanmakuDiagnosticLogger { _, _, _, _ -> }
    }
}

fun DanmakuDiagnosticLogger.debug(tag: String, message: String, cause: Throwable? = null) {
    log(DanmakuDiagnosticLogLevel.Debug, tag, message, cause)
}

fun DanmakuDiagnosticLogger.info(tag: String, message: String, cause: Throwable? = null) {
    log(DanmakuDiagnosticLogLevel.Info, tag, message, cause)
}

fun DanmakuDiagnosticLogger.warn(tag: String, message: String, cause: Throwable? = null) {
    log(DanmakuDiagnosticLogLevel.Warning, tag, message, cause)
}

fun DanmakuDiagnosticLogger.error(tag: String, message: String, cause: Throwable? = null) {
    log(DanmakuDiagnosticLogLevel.Error, tag, message, cause)
}

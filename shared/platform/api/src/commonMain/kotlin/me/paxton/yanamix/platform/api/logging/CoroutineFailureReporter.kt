package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.CancellationException

/**
 * Routes an uncaught non-cancellation coroutine failure into [AppLogger] at [LogLevel.Error]
 * (with the original [Throwable]) and into [CrashReporter.record].
 *
 * When DI is unavailable (`logger == null`) or logging itself throws, invokes [fallback] so
 * stderr / Logcat diagnostics are preserved without throwing.
 */
fun reportUncaughtCoroutineFailure(
    logger: AppLogger?,
    crashReporter: CrashReporter?,
    tag: String,
    source: String,
    message: String,
    cause: Throwable,
    domain: LogDomain? = null,
    fallback: (message: String, cause: Throwable) -> Unit = ::reportCoroutineFailureToStderr,
) {
    if (cause is CancellationException) return

    var logged = false
    if (logger != null) {
        try {
            logger.log(
                level = LogLevel.Error,
                tag = tag,
                message = message,
                cause = cause,
                context = domain?.let { LogContext(domain = it) },
            )
            logged = true
        } catch (_: Throwable) {
            logged = false
        }
    }

    if (!logged) {
        runCatching {
            fallback(message, cause)
        }
    }

    if (crashReporter != null) {
        try {
            crashReporter.record(
                error = cause,
                context = mapOf(
                    "source" to source,
                    "tag" to tag,
                ),
            )
        } catch (recordFailure: Throwable) {
            runCatching {
                reportCrashWriterFailureToStderr("Failed to record coroutine failure ($source)", recordFailure)
            }
        }
    }
}

private fun reportCoroutineFailureToStderr(message: String, cause: Throwable) {
    val sanitizedMessage = CrashDiagnosticSanitizer.sanitizeText(LogRedactor.redact(message))
    val sanitizedCauseMessage = cause.message?.let { CrashDiagnosticSanitizer.sanitizeText(LogRedactor.redact(it)) }
    System.err.println("[CoroutineFailure] $sanitizedMessage: ${cause::class.simpleName}: $sanitizedCauseMessage")
    System.err.println(
        StackTraceFormatter.formatBounded(
            throwable = cause,
            maxLines = StackTraceFormatter.DEFAULT_CRASH_MAX_LINES,
            maxChars = StackTraceFormatter.DEFAULT_CRASH_MAX_CHARS,
        ),
    )
}

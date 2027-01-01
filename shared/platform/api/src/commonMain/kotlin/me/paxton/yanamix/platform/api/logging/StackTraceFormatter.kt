package me.paxton.yanamix.platform.api.logging

import java.io.PrintWriter
import java.io.StringWriter

/**
 * Formats [Throwable] stack traces into bounded, UTF-8-safe single-newline strings
 * suitable for both log persistence and crash files without adding third-party dependencies.
 */
object StackTraceFormatter {
    /**
     * Default stack trace bounds for [LogEntry.stackTrace] in [StorageBackedLogger].
     *
     * Rationale: `InMemoryLogStorage` retains up to 2000 entries by default; capping each
     * Warning/Error stack trace at 64 lines and 4096 chars preserves the top frames and cause
     * headers while keeping worst-case in-memory and disk log growth bounded.
     */
    const val DEFAULT_LOG_MAX_LINES: Int = 64
    const val DEFAULT_LOG_MAX_CHARS: Int = 4096

    /**
     * Default stack trace bounds for standalone `crash-*.txt` files in [FileCrashReporter].
     *
     * Rationale: Fatal crash reports are written once per crash event, so a larger cap (256 lines,
     * 16 KiB) preserves deep coroutine/cause chains while still bounding runaway `StackOverflowError`
     * dumps on disk.
     */
    const val DEFAULT_CRASH_MAX_LINES: Int = 256
    const val DEFAULT_CRASH_MAX_CHARS: Int = 16_384

    private const val TRUNCATED_SUFFIX = "... (truncated)"

    fun formatBounded(
        throwable: Throwable,
        maxLines: Int = DEFAULT_LOG_MAX_LINES,
        maxChars: Int = DEFAULT_LOG_MAX_CHARS,
        alreadyRedacted: Boolean = false,
    ): String {
        require(maxLines > 0) { "maxLines must be > 0, was $maxLines" }
        require(maxChars > 0) { "maxChars must be > 0, was $maxChars" }

        val target = if (alreadyRedacted) throwable else LogRedactor.redactThrowable(throwable)
        val raw = runCatching {
            val writer = StringWriter()
            PrintWriter(writer).use { printWriter ->
                target.printStackTrace(printWriter)
            }
            writer.toString()
        }.getOrElse {
            "${target::class.qualifiedName ?: target::class.simpleName ?: "Throwable"}: ${target.message.orEmpty()}"
        }

        val sanitized = CrashDiagnosticSanitizer.sanitizeText(raw)

        val normalized = sanitized
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trimEnd('\n')

        val allLines = normalized.split('\n')
        val lineTruncated = allLines.size > maxLines
        val candidate = if (lineTruncated) {
            if (maxLines == 1) {
                allLines.first()
            } else {
                val kept = allLines.take(maxLines - 1)
                val omitted = allLines.size - kept.size
                (kept + "... ($omitted more lines truncated)").joinToString("\n")
            }
        } else {
            normalized
        }

        if (candidate.length <= maxChars) {
            return candidate
        }

        if (maxChars <= TRUNCATED_SUFFIX.length) {
            return candidate.take(maxChars)
        }

        val prefixBudget = maxChars - TRUNCATED_SUFFIX.length - 1
        val clipped = if (prefixBudget > 0) {
            val slice = candidate.substring(0, prefixBudget).trimEnd('\n')
            "$slice\n$TRUNCATED_SUFFIX"
        } else {
            candidate.take(maxChars)
        }

        // Ensure line count still respects maxLines after adding the truncation marker.
        val clippedLines = clipped.split('\n')
        return if (clippedLines.size <= maxLines) {
            clipped
        } else if (maxLines == 1) {
            val budget = maxChars - TRUNCATED_SUFFIX.length
            if (budget > 0) clippedLines.first().take(budget) + TRUNCATED_SUFFIX else clippedLines.first().take(maxChars)
        } else {
            (clippedLines.take(maxLines - 1) + TRUNCATED_SUFFIX).joinToString("\n").take(maxChars)
        }
    }
}

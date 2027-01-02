package me.paxton.yanamix.platform.api.diagnostics

import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogEntryLineCodec
import me.paxton.yanamix.platform.api.logging.LogRedactor as CanonicalLogRedactor

/**
 * Redacts sensitive tokens, authorization headers, URL credentials, query parameter values,
 * OS home directory usernames, and private server secrets before writing log content to
 * diagnostic bundles, mpv snapshots, or the clipboard.
 *
 * Delegates to [CanonicalLogRedactor] with [CanonicalLogRedactor.UrlQueryPolicy.ALL_VALUES] so
 * export and clipboard boundaries stay in sync with the canonical redaction engine.
 */
object LogRedactor {
    const val REDACTED: String = CanonicalLogRedactor.REDACTED

    /**
     * Redacts sensitive data from an arbitrary log text block (single or multi-line).
     */
    fun redactText(input: String): String =
        CanonicalLogRedactor.redact(input, CanonicalLogRedactor.UrlQueryPolicy.ALL_VALUES)

    /**
     * Redacts a structured [LogEntry] across its message, throwable, stack trace, operation, and extras.
     */
    fun redactLogEntry(entry: LogEntry): LogEntry {
        val redactedContext = CanonicalLogRedactor.redactContext(
            context = entry.context,
            urlQueryPolicy = CanonicalLogRedactor.UrlQueryPolicy.ALL_VALUES,
        )
        return entry.copy(
            message = redactText(entry.message),
            throwableMessage = entry.throwableMessage?.let(::redactText),
            stackTrace = entry.stackTrace?.let(::redactText),
            context = redactedContext,
        )
    }

    /**
     * Redacts a single line from an `app-log-*.txt` file.
     *
     * `LogEntryLineCodec` escapes `=` as `\e` inside field values, so decoding first ensures
     * query parameters and key-value secrets inside encoded fields are fully redacted before
     * re-encoding. Unparsable/truncated lines fall back to raw [redactText].
     */
    fun redactPersistedLogLine(line: String): String {
        if (line.isEmpty()) return line
        val decoded = LogEntryLineCodec.decode(line)
        return if (decoded != null) {
            LogEntryLineCodec.encode(redactLogEntry(decoded))
        } else {
            redactText(line)
        }
    }
}

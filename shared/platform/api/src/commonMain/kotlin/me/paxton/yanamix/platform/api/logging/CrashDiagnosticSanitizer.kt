package me.paxton.yanamix.platform.api.logging

/**
 * Dependency-free sanitizer for crash reports and persisted exception diagnostics.
 *
 * Delegates to [LogRedactor] so crash reports use the same canonical redaction rules for URLs,
 * HTTP headers, auth schemes, key-value / JSON assignments, OS home paths, and sensitive context
 * keys while preserving exception class names and stack frames.
 */
internal object CrashDiagnosticSanitizer {
    const val REDACTED: String = LogRedactor.REDACTED

    fun sanitizeText(text: String): String = LogRedactor.redact(text)

    fun sanitizeContextValue(key: String, value: String): String =
        if (LogRedactor.isSensitiveExtraKey(key)) {
            REDACTED
        } else {
            LogRedactor.redact(value)
        }
}

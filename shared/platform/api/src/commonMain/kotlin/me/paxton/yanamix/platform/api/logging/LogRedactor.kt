package me.paxton.yanamix.platform.api.logging

/**
 * Dependency-free centralized log redactor for application logs, URLs, throwables, and structured
 * extras.
 *
 * Keeps `shared/platform/api` free of third-party dependencies, preserves benign diagnostic text
 * (including Chinese/bilingual messages, HTTP methods/paths, status codes, and non-sensitive query
 * parameters), and avoids arbitrary truncation.
 */
object LogRedactor {
    const val REDACTED: String = "[REDACTED]"

    // URL userinfo: scheme://user:pass@host -> scheme://[REDACTED]@host
    private val URL_USERINFO_REGEX = Regex(
        """([a-zA-Z][a-zA-Z0-9+.-]*://)([^\s/@"'<>?#]+)@""",
    )

    // Sensitive or signed URL query parameters (preserves benign params such as ItemId, maxWidth, quality, tag).
    private val SENSITIVE_QUERY_PARAM_REGEX = Regex(
        """(?i)([?&](?:api[_-]?key|x[-_]emby[-_]token|access[_-]?token|refresh[_-]?token|auth[_-]?token|token|auth|x[-_]amz[-_]signature|x[-_]amz[-_]credential|x[-_]amz[-_]security[-_]token|x[-_]goog[-_]signature|x[-_]goog[-_]credential|signature|sig|sign|policy|key[-_]pair[-_]id|secret|password|passwd|pwd|pw|client[_-]?secret|x[-_]signature|x[-_]appid|x[-_]api[-_]key|session[_-]?token)=)([^&\s"'<>#]+)""",
    )

    // Multi-token HTTP headers (may contain spaces, commas, semicolons, or quoted parameters).
    private val MULTI_TOKEN_HEADER_REGEX = Regex(
        """(?im)(\b(?:proxy[-_]|x[-_]emby[-_])?authorization["']?\s*[:=]\s*|\b(?:set[-_])?cookie["']?\s*[:=]\s*)("[^"]*"|'[^']*'|[^\r\n<}\])]+)""",
    )

    // Standalone auth scheme values: Bearer / Basic / Digest.
    private val AUTH_SCHEME_VALUE_REGEX = Regex(
        """(?i)\b(Bearer|Basic|Digest)\s+([^\s,;'"&<>}\])]+)""",
    )

    // Credential and token key-value pairs in plain text, headers, query fragments, or JSON-like output.
    private val CREDENTIAL_PAIR_REGEX = Regex(
        """(?i)(\b(?:x[-_]emby[-_]token|x[-_]signature|x[-_]appid|x[-_]api[-_]key|access[-_]?token|refresh[-_]?token|auth[-_]?token|api[-_]?key|client[-_]?secret|app[-_]?secret|app[-_]?id|session[-_]?token|token|password|passwd|pwd|pw|secret|signature|sign)["']?\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s&,;'"<>}\])]+)""",
    )

    // Windows home directory prefix: C:\Users\<user> or C:/Users/<user>
    private val WINDOWS_HOME_PATH_REGEX = Regex(
        """(?i)\b([A-Za-z]:[\\/]+Users[\\/]+)([^\\/\s"'<>|,;)\]}]+)""",
    )

    // Linux home directory prefix: /home/<user>
    private val LINUX_HOME_PATH_REGEX = Regex(
        """(?<![A-Za-z0-9_.:/-])(/home/)([^/\s"'<>|,;)\]}]+)""",
    )

    // macOS home directory prefix: /Users/<user>
    // Excludes URLs/subpaths (preceded by host/path chars) and HTTP method lines like "GET /Users/AuthenticateByName".
    private val MACOS_HOME_PATH_REGEX = Regex(
        """(?<![A-Za-z0-9_.:/-])(?<!\b(?:GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\s)(/Users/)([^/\s"'<>|,;)\]}]+)""",
    )

    private val SENSITIVE_EXTRA_KEY_TOKENS = setOf(
        "authorization",
        "proxyauthorization",
        "xembyauthorization",
        "xembytoken",
        "apikey",
        "accesstoken",
        "refreshtoken",
        "authtoken",
        "token",
        "password",
        "passwd",
        "pwd",
        "pw",
        "secret",
        "clientsecret",
        "appsecret",
        "xsignature",
        "xappid",
        "signature",
        "cookie",
        "setcookie",
    )

    fun redact(input: String): String {
        if (input.isEmpty()) return input
        var result = URL_USERINFO_REGEX.replace(input) { match ->
            "${match.groupValues[1]}$REDACTED@"
        }
        result = SENSITIVE_QUERY_PARAM_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        result = MULTI_TOKEN_HEADER_REGEX.replace(result) { match ->
            val prefix = match.groupValues[1]
            val value = match.groupValues[2]
            prefix + replacePreservingQuotes(value)
        }
        result = AUTH_SCHEME_VALUE_REGEX.replace(result) { match ->
            "${match.groupValues[1]} $REDACTED"
        }
        result = CREDENTIAL_PAIR_REGEX.replace(result) { match ->
            val prefix = match.groupValues[1]
            val value = match.groupValues[2]
            prefix + replacePreservingQuotes(value)
        }
        result = WINDOWS_HOME_PATH_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        result = LINUX_HOME_PATH_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        result = MACOS_HOME_PATH_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        return result
    }

    fun redactNullable(input: String?): String? = input?.let(::redact)

    fun redactUrl(url: String): String = redact(url)

    fun redactExtras(extras: Map<String, String>?): Map<String, String>? {
        if (extras == null) return null
        if (extras.isEmpty()) return extras
        var changed = false
        val sanitized = LinkedHashMap<String, String>(extras.size)
        for ((key, value) in extras) {
            val redactedValue = if (isSensitiveExtraKey(key)) REDACTED else redact(value)
            if (redactedValue != value) changed = true
            sanitized[key] = redactedValue
        }
        return if (changed) sanitized else extras
    }

    fun redactContext(context: LogContext?): LogContext? {
        if (context == null) return null
        val sanitizedExtras = redactExtras(context.extras)
        return if (sanitizedExtras === context.extras) {
            context
        } else {
            context.copy(extras = sanitizedExtras)
        }
    }

    fun maskIdentifier(identifier: String?): String {
        if (identifier == null) return "null"
        val trimmed = identifier.trim()
        if (trimmed.isEmpty()) return REDACTED
        return if (trimmed.length > 4) {
            trimmed.take(4) + "***"
        } else {
            "***"
        }
    }

    fun redactThrowable(throwable: Throwable): Throwable =
        redactThrowableInternal(
            throwable = throwable,
            inProgress = mutableListOf(),
            memo = mutableListOf(),
        )

    private fun redactThrowableInternal(
        throwable: Throwable,
        inProgress: MutableList<Throwable>,
        memo: MutableList<Pair<Throwable, Throwable>>,
    ): Throwable {
        memo.firstOrNull { it.first === throwable }?.let { return it.second }
        if (inProgress.any { it === throwable }) {
            return createRedactedThrowable(
                original = throwable,
                redactedMessage = throwable.message?.let(::redact),
                redactedCause = null,
            )
        }
        inProgress.add(throwable)
        try {
            val originalMessage = throwable.message
            val redactedMessage = originalMessage?.let(::redact)
            val originalCause = throwable.cause
            val redactedCause = originalCause?.let { redactThrowableInternal(it, inProgress, memo) }
            val originalSuppressed = throwable.suppressed
            val redactedSuppressed = if (originalSuppressed.isEmpty()) {
                emptyArray()
            } else {
                Array(originalSuppressed.size) { index ->
                    redactThrowableInternal(originalSuppressed[index], inProgress, memo)
                }
            }

            val unchanged = redactedMessage == originalMessage &&
                redactedCause === originalCause &&
                redactedSuppressed.indices.all { redactedSuppressed[it] === originalSuppressed[it] }
            val result = if (unchanged) {
                throwable
            } else {
                createRedactedThrowable(
                    original = throwable,
                    redactedMessage = redactedMessage,
                    redactedCause = redactedCause,
                ).also { wrapped ->
                    redactedSuppressed.forEach(wrapped::addSuppressed)
                }
            }
            memo.add(throwable to result)
            return result
        } finally {
            inProgress.removeAt(inProgress.lastIndex)
        }
    }

    private fun createRedactedThrowable(
        original: Throwable,
        redactedMessage: String?,
        redactedCause: Throwable?,
    ): RedactedThrowable {
        val originalClassName = original::class.qualifiedName
            ?: original::class.simpleName
            ?: "Throwable"
        return RedactedThrowable(
            originalClassName = originalClassName,
            redactedMessage = redactedMessage,
            redactedCause = redactedCause,
            originalStackTrace = original.stackTrace,
        )
    }

    private fun isSensitiveExtraKey(key: String): Boolean {
        val normalized = key.filter(Char::isLetterOrDigit).lowercase()
        return normalized in SENSITIVE_EXTRA_KEY_TOKENS
    }

    private fun replacePreservingQuotes(value: String): String = when {
        value.length >= 2 && value.first() == '"' && value.last() == '"' -> "\"$REDACTED\""
        value.length >= 2 && value.first() == '\'' && value.last() == '\'' -> "'$REDACTED'"
        else -> REDACTED
    }

    private class RedactedThrowable(
        private val originalClassName: String,
        redactedMessage: String?,
        redactedCause: Throwable?,
        originalStackTrace: Array<StackTraceElement>,
    ) : Throwable(redactedMessage, redactedCause) {
        init {
            stackTrace = originalStackTrace
        }

        override fun toString(): String {
            val msg = message
            return if (msg != null) "$originalClassName: $msg" else originalClassName
        }
    }
}

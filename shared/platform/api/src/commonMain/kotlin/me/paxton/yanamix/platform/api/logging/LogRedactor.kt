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

    /**
     * Controls how URL query parameters are redacted.
     *
     * - [SENSITIVE_ONLY]: Redacts known sensitive/signed query parameters while preserving benign
     *   diagnostic parameters such as `ItemId`, `maxWidth`, `quality`, and `tag`.
     * - [ALL_VALUES]: Redacts every query parameter value across HTTP(S) and media/network URL
     *   schemes (`rtsp://`, `rtsps://`, `rtmp://`, `srt://`, etc.) while keeping parameter names
     *   readable for diagnostic exports, clipboard copies, and mpv snapshots.
     */
    enum class UrlQueryPolicy {
        SENSITIVE_ONLY,
        ALL_VALUES,
    }

    // URL query strings across HTTP(S) and media/network schemes (rtsp://, rtsps://, rtmp://,
    // rtmps://, rtp://, srt://, smb://, mms://, etc.): redact all query parameter values while
    // preserving names. Matches the full query segment up to whitespace, fragment '#', quotes,
    // or angle brackets so valid query characters such as ')' do not truncate redaction.
    private val URL_ALL_QUERY_REGEX = Regex(
        """([a-zA-Z][a-zA-Z0-9+.-]*://[^\s?#"'<>]+)\?([^\s#"'<>]+)""",
    )

    // URL userinfo: scheme://user:pass@host -> scheme://[REDACTED]@host
    private val URL_USERINFO_REGEX = Regex(
        """([a-zA-Z][a-zA-Z0-9+.-]*://)([^\s/@"'<>?#]+)@""",
    )

    // Sensitive or signed URL query parameters (preserves benign params such as ItemId, maxWidth, quality, tag).
    private val SENSITIVE_QUERY_PARAM_REGEX = Regex(
        """(?i)([?&](?:api[_-]?key|x[-_]emby[-_]token|x[-_]emby[-_]authorization|x[-_]mediabrowser[-_]token|x[-_]mediabrowser[-_]authorization|access[_-]?token|refresh[_-]?token|auth[_-]?token|id[_-]?token|token|auth|ticket|x[-_]amz[-_]signature|x[-_]amz[-_]credential|x[-_]amz[-_]security[-_]token|x[-_]goog[-_]signature|x[-_]goog[-_]credential|signature|sig|sign|policy|key[-_]pair[-_]id|secret|password|passwd|pwd|pw|client[_-]?secret|app[_-]?secret|server[_-]?secret|private[_-]?key|x[-_]signature|x[-_]appid|x[-_]api[-_]key|session[_-]?token|session[_-]?id|credentials?|cookie|authorization)=)([^&\s"'<>#]+)""",
    )

    // Multi-token HTTP headers (may contain spaces, commas, semicolons, or quoted parameters).
    private val MULTI_TOKEN_HEADER_REGEX = Regex(
        """(?im)(\b(?:proxy[-_]|x[-_]emby[-_]|x[-_]mediabrowser[-_])?authorization["']?\s*[:=]\s*|\b(?:set[-_])?cookie["']?\s*[:=]\s*)(\[REDACTED\]|"[^"\r\n]*"|'[^'\r\n]*'|[^\r\n<}\])]+)""",
    )

    // Standalone auth scheme values: Bearer / Basic / Digest.
    private val AUTH_SCHEME_VALUE_REGEX = Regex(
        """(?i)\b(Bearer|Basic|Digest)\s+(?:\[REDACTED\]|[^\s,;'"&<>}\])]+)""",
    )

    // Credential and token key-value pairs in plain text, headers, inline MediaBrowser Token="...",
    // query fragments, or JSON-like output.
    private val CREDENTIAL_PAIR_REGEX = Regex(
        """(?i)(\b(?:x[-_]emby[-_]token|x[-_]emby[-_]authorization|x[-_]mediabrowser[-_]token|x[-_]mediabrowser[-_]authorization|x[-_]amz[-_]signature|x[-_]amz[-_]credential|x[-_]amz[-_]security[-_]token|x[-_]goog[-_]signature|x[-_]goog[-_]credential|x[-_]signature|x[-_]appid|x[-_]api[-_]key|access[-_]?token|refresh[-_]?token|auth[-_]?token|id[-_]?token|api[-_]?key|client[-_]?secret|app[-_]?secret|server[-_]?secret|private[-_]?key|app[-_]?id|session[-_]?token|session[-_]?id|token|auth|ticket|credentials?|password|passwd|pwd|pw|secret|signature|sig|sign)\b["']?\s*[:=]\s*)(\[REDACTED\]|"[^"\r\n]*"|'[^'\r\n]*'|[^\s&,;'"<>}\])]+)""",
    )

    // Windows home directory prefix: C:\Users\<user> or C:/Users/<user>
    private val WINDOWS_HOME_PATH_REGEX = Regex(
        """(?i)\b([A-Za-z]:[\\/]+Users[\\/]+)(?:\[REDACTED\]|[^\\/\s"'<>|,;)\]}]+)""",
    )

    // Linux home directory prefix: /home/<user>
    private val LINUX_HOME_PATH_REGEX = Regex(
        """(?<![A-Za-z0-9_.:/-])(/home/)(?:\[REDACTED\]|[^/\s"'<>|,;)\]}]+)""",
    )

    // macOS home directory prefix: /Users/<user>
    // Excludes URLs/subpaths (preceded by host/path chars) and HTTP method lines like "GET /Users/AuthenticateByName".
    private val MACOS_HOME_PATH_REGEX = Regex(
        """(?<![A-Za-z0-9_.:/-])(?<!\b(?:GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\s)(/Users/)(?:\[REDACTED\]|[^/\s"'<>|,;)\]}]+)""",
    )

    private val SENSITIVE_EXTRA_KEY_TOKENS = setOf(
        "authorization",
        "proxyauthorization",
        "xembyauthorization",
        "xmediabrowserauthorization",
        "xembytoken",
        "xmediabrowsertoken",
        "apikey",
        "xapikey",
        "accesstoken",
        "refreshtoken",
        "authtoken",
        "idtoken",
        "sessiontoken",
        "sessionid",
        "token",
        "auth",
        "ticket",
        "credential",
        "credentials",
        "password",
        "passwd",
        "pwd",
        "pw",
        "secret",
        "clientsecret",
        "appsecret",
        "serversecret",
        "privatekey",
        "xsignature",
        "xappid",
        "signature",
        "sig",
        "cookie",
        "setcookie",
    )

    private val SENSITIVE_EXTRA_KEY_SUFFIXES = listOf(
        "token",
        "secret",
        "password",
        "passwd",
        "apikey",
        "authorization",
        "cookie",
    )

    fun redact(input: String): String = redact(input, UrlQueryPolicy.SENSITIVE_ONLY)

    fun redact(input: String, urlQueryPolicy: UrlQueryPolicy): String {
        if (input.isEmpty()) return input
        var result = input
        if (urlQueryPolicy == UrlQueryPolicy.ALL_VALUES) {
            // Run before URL userinfo redaction so credentials in the authority do not affect matching.
            result = URL_ALL_QUERY_REGEX.replace(result) { match ->
                val baseUrl = match.groupValues[1]
                val rawQuery = match.groupValues[2]
                "$baseUrl?${redactQueryString(rawQuery)}"
            }
        }
        result = URL_USERINFO_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED@"
        }
        if (urlQueryPolicy == UrlQueryPolicy.SENSITIVE_ONLY) {
            result = SENSITIVE_QUERY_PARAM_REGEX.replace(result) { match ->
                "${match.groupValues[1]}$REDACTED"
            }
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

    fun redactExtras(
        extras: Map<String, String>?,
        urlQueryPolicy: UrlQueryPolicy = UrlQueryPolicy.SENSITIVE_ONLY,
    ): Map<String, String>? {
        if (extras == null) return null
        if (extras.isEmpty()) return extras
        var changed = false
        val sanitized = LinkedHashMap<String, String>(extras.size)
        for ((key, value) in extras) {
            val redactedValue = if (isSensitiveExtraKey(key)) REDACTED else redact(value, urlQueryPolicy)
            if (redactedValue != value) changed = true
            sanitized[key] = redactedValue
        }
        return if (changed) sanitized else extras
    }

    fun redactContext(
        context: LogContext?,
        urlQueryPolicy: UrlQueryPolicy = UrlQueryPolicy.SENSITIVE_ONLY,
    ): LogContext? {
        if (context == null) return null
        val sanitizedOperation = context.operation?.let { redact(it, urlQueryPolicy) }
        val sanitizedExtras = redactExtras(context.extras, urlQueryPolicy)
        return if (sanitizedOperation == context.operation && sanitizedExtras === context.extras) {
            context
        } else {
            context.copy(
                operation = sanitizedOperation,
                extras = sanitizedExtras,
            )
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

    internal fun isSensitiveExtraKey(key: String): Boolean {
        val normalized = key.filter(Char::isLetterOrDigit).lowercase()
        if (normalized in SENSITIVE_EXTRA_KEY_TOKENS) return true
        return SENSITIVE_EXTRA_KEY_SUFFIXES.any { suffix -> normalized.endsWith(suffix) }
    }

    private fun redactQueryString(rawQuery: String): String {
        if (rawQuery.isEmpty()) return rawQuery
        return rawQuery.split('&').joinToString("&") { part ->
            val eqIndex = part.indexOf('=')
            if (eqIndex > 0) {
                "${part.substring(0, eqIndex)}=$REDACTED"
            } else if (part.isNotEmpty()) {
                REDACTED
            } else {
                ""
            }
        }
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

package me.paxton.yanamix.platform.api.diagnostics

import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogEntryLineCodec

/**
 * Redacts sensitive tokens, authorization headers, URL credentials, query parameter values,
 * and private server secrets before writing log content to diagnostic bundles or the clipboard.
 *
 * Uses pure Kotlin / standard regex with zero extra dependencies, preserving the leaf-module
 * constraint of `shared/platform/api`.
 */
object LogRedactor {
    const val REDACTED: String = "<redacted>"

    // HTTP auth / session headers: e.g. "Authorization: Bearer abc", "X-Emby-Token: xyz",
    // "X-Emby-Authorization: MediaBrowser Client=..., Token=\"abc\""
    private val AUTH_HEADER_REGEX = Regex(
        pattern = """(?i)\b(authorization|proxy-authorization|x-emby-authorization|x-emby-token|x-mediabrowser-token|x-api-key|cookie|set-cookie)\b(\s*[:=]\s*)([^\r\n]+)""",
    )

    // Auth scheme tokens that may appear outside a header prefix, e.g. "Bearer eyJ..." or "Basic dXNlcjpwYXNz".
    private val AUTH_SCHEME_REGEX = Regex(
        pattern = """(?i)\b(Bearer|Basic|Digest)\s+([A-Za-z0-9._~+/=-]{4,})""",
    )

    // MediaBrowser header Token="..." or Token=... parameter if embedded inline.
    private val MEDIABROWSER_TOKEN_REGEX = Regex(
        pattern = """(?i)\b(Token)(\s*=\s*)(?:"([^"]*)"|'([^']*)'|([^\s,&;'"}\]]+))""",
    )

    // URL userinfo credentials: scheme://user:pass@host or scheme://token@host
    private val URL_CREDENTIALS_REGEX = Regex(
        pattern = """([a-zA-Z][a-zA-Z0-9+.-]*://)([^\s/@]+)@""",
    )

    // URL query strings across HTTP(S) and media/network schemes (rtsp://, rtmps://, rtp://,
    // srt://, smb://, mms://, etc.): redact all query parameter values while preserving names.
    // Matches ?... up to whitespace, fragment '#', quote, closing bracket/paren, or arrow,
    // while tolerating existing `<redacted>` placeholders so repeated redaction is idempotent.
    private val URL_QUERY_REGEX = Regex(
        pattern = """([a-zA-Z][a-zA-Z0-9+.-]*://[^\s?#"'<>]+)\?((?:<redacted>|[^\s#"'<>)\]])+)""",
    )

    // Sensitive key=value, key: value, or "key": "value" pairs in text/JSON/log messages.
    private val SENSITIVE_KEY_NAMES = listOf(
        "access_token",
        "accessToken",
        "refresh_token",
        "refreshToken",
        "id_token",
        "idToken",
        "api_key",
        "apiKey",
        "app_secret",
        "appSecret",
        "client_secret",
        "clientSecret",
        "server_secret",
        "serverSecret",
        "private_key",
        "privateKey",
        "auth_token",
        "authToken",
        "auth",
        "ticket",
        "session_token",
        "sessionToken",
        "session_id",
        "sessionId",
        "password",
        "passwd",
        "pwd",
        "secret",
        "token",
        "signature",
        "sig",
        "x-emby-token",
        "x-mediabrowser-token",
        "x-api-key",
    ).joinToString("|")

    private val SENSITIVE_JSON_PAIR_REGEX = Regex(
        pattern = """(?i)("(?:$SENSITIVE_KEY_NAMES)"\s*:\s*)"([^"]*)"""",
    )

    private val SENSITIVE_KV_PAIR_REGEX = Regex(
        pattern = """(?i)\b($SENSITIVE_KEY_NAMES)(\s*[:=]\s*)(?:"([^"]*)"|'([^']*)'|<redacted>|([^\s,&;'"}\]]+))""",
    )

    /**
     * Redacts sensitive data from an arbitrary log text block (single or multi-line).
     */
    fun redactText(input: String): String {
        if (input.isEmpty()) return input
        var result = input

        // 1. Redact URL query parameter values (?k1=v1&k2=v2 -> ?k1=<redacted>&k2=<redacted>)
        // Run before URL credentials redaction so `<redacted>@` in the authority does not stop
        // the base URL match (`[^\s?#"'<>]+`).
        result = URL_QUERY_REGEX.replace(result) { match ->
            val baseUrl = match.groupValues[1]
            val rawQuery = match.groupValues[2]
            "$baseUrl?${redactQueryString(rawQuery)}"
        }

        // 2. Redact URL credentials (scheme://user:pass@host -> scheme://<redacted>@host)
        result = URL_CREDENTIALS_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED@"
        }

        // 3. Redact sensitive HTTP headers to end of line
        result = AUTH_HEADER_REGEX.replace(result) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}$REDACTED"
        }

        // 4. Redact Bearer/Basic/Digest scheme values
        result = AUTH_SCHEME_REGEX.replace(result) { match ->
            "${match.groupValues[1]} $REDACTED"
        }

        // 5. Redact MediaBrowser Token="..."
        result = MEDIABROWSER_TOKEN_REGEX.replace(result) { match ->
            val key = match.groupValues[1]
            val sep = match.groupValues[2]
            when {
                match.groups[3] != null -> "$key$sep\"$REDACTED\""
                match.groups[4] != null -> "$key$sep'$REDACTED'"
                else -> "$key$sep$REDACTED"
            }
        }

        // 6. Redact JSON "secret": "value"
        result = SENSITIVE_JSON_PAIR_REGEX.replace(result) { match ->
            "${match.groupValues[1]}\"$REDACTED\""
        }

        // 7. Redact key=value / key: value pairs
        result = SENSITIVE_KV_PAIR_REGEX.replace(result) { match ->
            val key = match.groupValues[1]
            val sep = match.groupValues[2]
            when {
                match.groups[3] != null -> "$key$sep\"$REDACTED\""
                match.groups[4] != null -> "$key$sep'$REDACTED'"
                else -> "$key$sep$REDACTED"
            }
        }

        return result
    }

    /**
     * Redacts a structured [LogEntry] across its message, throwable, stack trace, operation, and extras.
     */
    fun redactLogEntry(entry: LogEntry): LogEntry {
        val redactedContext = entry.context?.let { ctx ->
            val redactedExtras = ctx.extras?.mapValues { (k, v) ->
                if (isSensitiveKeyName(k)) REDACTED else redactText(v)
            }
            LogContext(
                domain = ctx.domain,
                operation = ctx.operation?.let(::redactText),
                extras = redactedExtras,
            )
        }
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

    private fun isSensitiveKeyName(key: String): Boolean {
        val lower = key.lowercase()
        return lower.contains("token") ||
            lower.contains("secret") ||
            lower.contains("password") ||
            lower.contains("passwd") ||
            lower.contains("api_key") ||
            lower.contains("apikey") ||
            lower.contains("authorization") ||
            lower.contains("cookie") ||
            lower == "auth" ||
            lower == "ticket" ||
            lower == "sig" ||
            lower == "signature"
    }
}

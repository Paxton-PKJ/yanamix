package me.paxton.yanamix.domain.http

/**
 * Structured RFC 9110 HTTP header validation failure.
 *
 * [safeReason] never includes raw header values or unvalidated header names so credentials
 * (such as `Authorization` or `X-Emby-Token`) and injected control characters cannot leak
 * into error messages or logs.
 */
sealed interface HttpHeaderValidationFailure {
    val safeReason: String

    data object EmptyName : HttpHeaderValidationFailure {
        override val safeReason: String = "HTTP header name must not be empty."
    }

    data object InvalidName : HttpHeaderValidationFailure {
        override val safeReason: String = "HTTP header name contains non-token RFC 9110 characters."
    }

    data class InvalidValue(
        val headerName: String,
    ) : HttpHeaderValidationFailure {
        override val safeReason: String = "HTTP header '$headerName' value contains disallowed control or non-ASCII characters."
    }

    data class DisallowedCommaInValue(
        val headerName: String,
    ) : HttpHeaderValidationFailure {
        override val safeReason: String =
            "HTTP header '$headerName' value contains a comma disallowed by libmpv http-header-fields."
    }
}

sealed interface HttpHeaderValidationResult {
    data class Valid(
        val headers: Map<String, String>,
    ) : HttpHeaderValidationResult

    data class Invalid(
        val failure: HttpHeaderValidationFailure,
    ) : HttpHeaderValidationResult
}

/**
 * Validates HTTP header names and values against RFC 9110 rules, failing closed without
 * stripping or rewriting malformed bytes.
 *
 * When [rejectCommasExceptUserAgentAndReferer] is true (Desktop MediaMP / libmpv path),
 * commas (`,`) are rejected in all header values except exact `"User-Agent"` and `"Referer"`,
 * because MediaMP `0.5.1` `JvmMpvMediampPlayer.openImpl` calls `Map.remove("User-Agent")` and
 * `Map.remove("Referer")` (case-sensitive) and joins all remaining entries with unescaped commas
 * into libmpv `http-header-fields`.
 */
fun validateHttpHeaders(
    headers: Map<String, String>,
    rejectCommasExceptUserAgentAndReferer: Boolean = false,
): HttpHeaderValidationResult {
    if (headers.isEmpty()) {
        return HttpHeaderValidationResult.Valid(emptyMap())
    }
    val validated = LinkedHashMap<String, String>(headers.size)
    for ((name, value) in headers) {
        if (name.isEmpty()) {
            return HttpHeaderValidationResult.Invalid(HttpHeaderValidationFailure.EmptyName)
        }
        if (!isValidHttpHeaderName(name)) {
            return HttpHeaderValidationResult.Invalid(HttpHeaderValidationFailure.InvalidName)
        }
        if (!isValidHttpHeaderValue(value)) {
            return HttpHeaderValidationResult.Invalid(HttpHeaderValidationFailure.InvalidValue(name))
        }
        if (rejectCommasExceptUserAgentAndReferer && ',' in value && !isLibmpvSeparateOptionHeader(name)) {
            return HttpHeaderValidationResult.Invalid(HttpHeaderValidationFailure.DisallowedCommaInValue(name))
        }
        validated[name] = value
    }
    return HttpHeaderValidationResult.Valid(validated)
}

/**
 * RFC 9110 Section 5.6.2 `token = 1*tchar`.
 */
fun isValidHttpHeaderName(name: String): Boolean {
    if (name.isEmpty()) return false
    for (index in name.indices) {
        if (!isRfc9110TokenChar(name[index])) return false
    }
    return true
}

/**
 * RFC 9110 US-ASCII header field value characters: horizontal tab (`0x09`) and printable ASCII (`0x20`..`0x7E`).
 * Rejects CR (`\r`), LF (`\n`), NUL (`\u0000`), DEL (`0x7F`), other control characters, and non-ASCII bytes.
 */
fun isValidHttpHeaderValue(value: String): Boolean {
    for (index in value.indices) {
        val code = value[index].code
        if (code != 0x09 && code !in 0x20..0x7E) return false
    }
    return true
}

private fun isRfc9110TokenChar(ch: Char): Boolean = when (ch) {
    in '0'..'9',
    in 'A'..'Z',
    in 'a'..'z',
    '!', '#', '$', '%', '&', '\'', '*', '+', '-', '.', '^', '_', '`', '|', '~',
    -> true
    else -> false
}

// MediaMP 0.5.1 JvmMpvMediampPlayer.openImpl removes only exact-case "User-Agent" and "Referer"
// before joining remaining entries with "," into libmpv `http-header-fields`.
private fun isLibmpvSeparateOptionHeader(name: String): Boolean =
    name == "User-Agent" || name == "Referer"

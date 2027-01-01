package me.paxton.yanamix.platform.api.logging

/**
 * Dependency-free sanitizer for crash reports and persisted exception diagnostics.
 *
 * Redacts credentials in URLs, HTTP headers, auth schemes, key-value / JSON assignments,
 * and sensitive crash context entries while preserving exception class names and stack frames.
 */
internal object CrashDiagnosticSanitizer {
    const val REDACTED: String = "[REDACTED]"

    private val sensitiveContextKeys = setOf(
        "authorization",
        "proxyauthorization",
        "xembyauthorization",
        "xmediabrowserauthorization",
        "xembytoken",
        "xmediabrowsertoken",
        "accesstoken",
        "refreshtoken",
        "authtoken",
        "idtoken",
        "token",
        "apikey",
        "xapikey",
        "password",
        "passwd",
        "pwd",
        "pw",
        "secret",
        "clientsecret",
        "appsecret",
        "signature",
        "sig",
        "xsignature",
        "cookie",
        "setcookie",
        "credential",
        "credentials",
    )

    private val urlUserInfoRegex = Regex(
        """(?i)\b([a-z][a-z0-9+.-]*://)([^/\s@:]+:[^/\s@]*@)""",
    )

    private val queryParamRegex = Regex(
        """(?i)([?&](?:x[-_](?:emby|mediabrowser)[-_](?:token|authorization)|x[-_]amz[-_](?:signature|credential|security[-_]token)|(?:access|refresh|auth|id)[-_]?token|api[-_]?key|token|password|passwd|pwd|pw|(?:client|app)[-_]?secret|secret|signature|sig|cookie|authorization)=)(?:\[REDACTED\]|[^&#\s"'<>)\]}]+)""",
    )

    private val cookieHeaderRegex = Regex(
        """(?im)(\b(?:set[-_])?cookie["']?\s*[:=]\s*)(?:\[REDACTED\]|"[^"\r\n]*"|'[^'\r\n]*'|[^\r\n)\]}<]+)""",
    )

    private val authHeaderRegex = Regex(
        """(?im)(\b(?:proxy[-_])?authorization|\bx[-_](?:emby|mediabrowser)[-_](?:authorization|token)|\bx[-_](?:signature|api[-_]key))(["']?\s*[:=]\s*)(?:\[REDACTED\]|"[^"\r\n]*"|'[^'\r\n]*'|[^\r\n,;\])}<]+)""",
    )

    private val bearerTokenRegex = Regex(
        """(?i)\b(Bearer)(\s+)(?:\[REDACTED\]|[^\s,;)\]}"'<>]+)""",
    )

    private val credentialAssignmentRegex = Regex(
        """(?i)(["']?\b(?:x[-_](?:emby|mediabrowser)[-_]token|x[-_]amz[-_](?:signature|credential|security[-_]token)|(?:access|refresh|auth|id)[-_]?token|api[-_]?key|token|password|passwd|pwd|pw|(?:client|app)[-_]?secret|secret|signature)\b["']?\s*[:=]\s*)(?:\[REDACTED\]|"[^"\r\n]*"|'[^'\r\n]*'|[^\s&"'<>)\]},;]+)""",
    )

    fun sanitizeText(text: String): String {
        if (text.isEmpty()) return text
        var result = urlUserInfoRegex.replace(text) { it.groupValues[1] + REDACTED + "@" }
        result = queryParamRegex.replace(result) { it.groupValues[1] + REDACTED }
        result = cookieHeaderRegex.replace(result) { it.groupValues[1] + REDACTED }
        result = authHeaderRegex.replace(result) { it.groupValues[1] + it.groupValues[2] + REDACTED }
        result = bearerTokenRegex.replace(result) { it.groupValues[1] + it.groupValues[2] + REDACTED }
        result = credentialAssignmentRegex.replace(result) { it.groupValues[1] + REDACTED }
        return result
    }

    fun sanitizeContextValue(key: String, value: String): String {
        val normalizedKey = key.filter(Char::isLetterOrDigit).lowercase()
        return if (normalizedKey in sensitiveContextKeys) {
            REDACTED
        } else {
            sanitizeText(value)
        }
    }
}

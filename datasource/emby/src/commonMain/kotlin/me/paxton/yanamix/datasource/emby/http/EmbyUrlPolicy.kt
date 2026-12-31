package me.paxton.yanamix.datasource.emby.http

internal data class EmbyHttpOrigin(
    val scheme: String,
    val host: String,
    val effectivePort: Int,
)

private val SENSITIVE_HEADER_NAMES: Set<String> = setOf(
    "x-emby-token",
    "authorization",
    "cookie",
)

private val SCHEME_PREFIX_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

internal fun hasUriScheme(candidate: String): Boolean = SCHEME_PREFIX_REGEX.containsMatchIn(candidate)

/**
 * Strictly parses an absolute `http` or `https` URL into its normalized origin `(scheme, host, effectivePort)`.
 * Rejects non-HTTP(S) schemes, protocol-relative URLs, userinfo (`@`), backslashes in authority,
 * ASCII control characters, invalid ports, and malformed hosts.
 */
internal fun parseStrictHttpOrigin(rawUrl: String): EmbyHttpOrigin? {
    if (rawUrl.isEmpty()) return null
    for (i in rawUrl.indices) {
        val ch = rawUrl[i]
        if (ch < ' ' || ch == '\u007F') return null
    }
    val schemeEnd = rawUrl.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = rawUrl.substring(0, schemeEnd).lowercase()
    if (scheme != "http" && scheme != "https") return null

    val afterScheme = rawUrl.substring(schemeEnd + 3)
    val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { idx ->
        if (idx < 0) afterScheme.length else idx
    }
    val authority = afterScheme.substring(0, authorityEnd)
    if (authority.isEmpty()) return null
    if (authority.any { it == '@' || it == '\\' || it == ' ' }) return null

    val defaultPort = if (scheme == "https") 443 else 80
    val host: String
    val port: Int
    if (authority.startsWith("[")) {
        val closeBracket = authority.indexOf(']')
        if (closeBracket <= 1) return null
        val ipv6Inner = authority.substring(1, closeBracket)
        if (!ipv6Inner.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) {
            return null
        }
        host = authority.substring(0, closeBracket + 1).lowercase()
        val remainder = authority.substring(closeBracket + 1)
        port = when {
            remainder.isEmpty() -> defaultPort
            remainder.startsWith(":") -> parseStrictPort(remainder.substring(1)) ?: return null
            else -> return null
        }
    } else {
        if (authority.contains('[') || authority.contains(']')) return null
        val colonIndex = authority.indexOf(':')
        if (colonIndex < 0) {
            host = authority.lowercase()
            port = defaultPort
        } else {
            if (authority.indexOf(':', colonIndex + 1) >= 0) return null
            host = authority.substring(0, colonIndex).lowercase()
            port = parseStrictPort(authority.substring(colonIndex + 1)) ?: return null
        }
        if (!isValidHostName(host)) return null
    }
    return EmbyHttpOrigin(scheme = scheme, host = host, effectivePort = port)
}

internal fun sanitizeEmbyHttpHeaders(
    headers: Map<String, String>,
    targetUrl: String,
    allowedOriginUrl: String?,
): Map<String, String> {
    if (headers.isEmpty()) return emptyMap()
    val targetOrigin = parseStrictHttpOrigin(targetUrl)
    val allowedOrigin = allowedOriginUrl?.let(::parseStrictHttpOrigin)
    val allowSensitive = targetOrigin != null && (allowedOrigin == null || targetOrigin == allowedOrigin)
    return buildMap {
        for ((rawName, value) in headers) {
            if (!isValidHttpHeaderName(rawName)) continue
            if (!isValidHttpHeaderValue(value)) continue
            if (!allowSensitive && rawName.lowercase() in SENSITIVE_HEADER_NAMES) continue
            put(rawName, value)
        }
    }
}

private fun parseStrictPort(portText: String): Int? {
    if (portText.isEmpty() || !portText.all { it in '0'..'9' }) return null
    val parsed = portText.toIntOrNull() ?: return null
    return parsed.takeIf { it in 1..65535 }
}

private fun isValidHostName(host: String): Boolean {
    if (host.isEmpty() || host.startsWith('.') || host.endsWith('.')) return false
    val labels = host.split('.')
    for (label in labels) {
        if (label.isEmpty() || label.startsWith('-') || label.endsWith('-')) return false
        if (!label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) return false
    }
    return true
}

private fun isValidHttpHeaderName(name: String): Boolean {
    if (name.isEmpty()) return false
    return name.all { ch ->
        ch in '!'..'~' && ch !in "()<>@,;:\\\"/[]?={}"
    }
}

private fun isValidHttpHeaderValue(value: String): Boolean {
    for (i in value.indices) {
        val ch = value[i]
        if (ch == '\r' || ch == '\n' || ch == '\u0000') return false
    }
    return true
}

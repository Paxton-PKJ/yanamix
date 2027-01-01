package me.paxton.yanamix.data.icon

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.takeFrom

internal sealed interface RemoteUrlValidationResult {
    data class Valid(val url: String) : RemoteUrlValidationResult
    data class Invalid(val reason: String) : RemoteUrlValidationResult
}

internal suspend fun validateRemoteIconPackUrl(
    rawUrl: String,
    resolveHostAddresses: suspend (String) -> List<ByteArray>,
): RemoteUrlValidationResult {
    val syntaxResult = validateRemoteUrlSyntax(rawUrl)
    val parsed = when (syntaxResult) {
        is SyntaxValidationResult.Valid -> syntaxResult
        is SyntaxValidationResult.Invalid -> return RemoteUrlValidationResult.Invalid(syntaxResult.reason)
    }
    if (!parsed.isIpLiteral) {
        val resolvedAddresses = resolveHostAddresses(parsed.host)
        for (address in resolvedAddresses) {
            if (!isPublicIpAddress(address)) {
                return RemoteUrlValidationResult.Invalid("resolved_non_public_ip")
            }
        }
    }
    return RemoteUrlValidationResult.Valid(parsed.normalizedUrl)
}

internal fun resolveRedirectLocation(currentUrl: String, rawLocation: String): String? {
    val location = rawLocation.trim()
    if (location.isBlank()) return null
    if (location.any { it.code < 0x20 || it.code == 0x7F }) return null
    val schemeEnd = location.indexOf("://")
    if (schemeEnd > 0) {
        val schemePrefix = location.substring(0, schemeEnd)
        if (schemePrefix.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) {
            return location
        }
    }
    if (location.startsWith("//")) {
        val currentScheme = currentUrl.substringBefore("://", "").lowercase()
        if (currentScheme != "http" && currentScheme != "https") return null
        return "$currentScheme:$location"
    }
    return try {
        URLBuilder(currentUrl).takeFrom(location).buildString()
    } catch (_: Throwable) {
        null
    }
}

internal fun isPublicIpAddress(bytes: ByteArray): Boolean = when (bytes.size) {
    4 -> isPublicIpv4(bytes)
    16 -> isPublicIpv6(bytes)
    else -> false
}

private sealed interface SyntaxValidationResult {
    data class Valid(
        val normalizedUrl: String,
        val host: String,
        val isIpLiteral: Boolean,
    ) : SyntaxValidationResult

    data class Invalid(val reason: String) : SyntaxValidationResult
}

private fun validateRemoteUrlSyntax(rawUrl: String): SyntaxValidationResult {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank()) return SyntaxValidationResult.Invalid("blank_url")
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) {
        return SyntaxValidationResult.Invalid("control_or_whitespace")
    }

    val schemeSeparator = trimmed.indexOf("://")
    if (schemeSeparator <= 0) return SyntaxValidationResult.Invalid("missing_scheme")
    val rawScheme = trimmed.substring(0, schemeSeparator).lowercase()
    if (rawScheme != "http" && rawScheme != "https") {
        return SyntaxValidationResult.Invalid("disallowed_scheme")
    }

    val afterScheme = trimmed.substring(schemeSeparator + 3)
    val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { idx ->
        if (idx == -1) afterScheme.length else idx
    }
    val rawAuthority = afterScheme.substring(0, authorityEnd)
    if (rawAuthority.isBlank()) return SyntaxValidationResult.Invalid("missing_host")
    if ('@' in rawAuthority) return SyntaxValidationResult.Invalid("embedded_credentials")
    if ('\\' in rawAuthority) return SyntaxValidationResult.Invalid("invalid_authority")

    val parsed = try {
        Url(trimmed)
    } catch (_: Throwable) {
        return SyntaxValidationResult.Invalid("malformed_url")
    }
    val protocolName = parsed.protocol.name.lowercase()
    if (protocolName != "http" && protocolName != "https") {
        return SyntaxValidationResult.Invalid("disallowed_scheme")
    }
    if (parsed.user != null || parsed.password != null) {
        return SyntaxValidationResult.Invalid("embedded_credentials")
    }

    val rawHost = parsed.host.trim()
    if (rawHost.isBlank()) return SyntaxValidationResult.Invalid("missing_host")

    val isBracketed = rawAuthority.startsWith("[") || rawHost.startsWith("[") || rawHost.endsWith("]")
    if (isBracketed || ':' in rawHost) {
        val unbracketed = rawHost.removePrefix("[").removeSuffix("]")
        if ('%' in unbracketed) return SyntaxValidationResult.Invalid("ipv6_zone_id")
        val ipv6 = parseIpv6Literal(unbracketed)
            ?: return SyntaxValidationResult.Invalid("malformed_ipv6")
        if (!isPublicIpv6(ipv6)) {
            return SyntaxValidationResult.Invalid("non_public_ipv6")
        }
        return SyntaxValidationResult.Valid(
            normalizedUrl = trimmed,
            host = unbracketed.lowercase(),
            isIpLiteral = true,
        )
    }

    val normalizedHost = rawHost.lowercase().trimEnd('.')
    if (normalizedHost.isBlank() || ".." in normalizedHost) {
        return SyntaxValidationResult.Invalid("invalid_host")
    }
    if (isDisallowedHostname(normalizedHost)) {
        return SyntaxValidationResult.Invalid("disallowed_hostname")
    }

    val ipv4Check = parseIpv4Literal(normalizedHost)
    when (ipv4Check) {
        is Ipv4ParseResult.Parsed -> {
            if (!isPublicIpv4(ipv4Check.bytes)) {
                return SyntaxValidationResult.Invalid("non_public_ipv4")
            }
            return SyntaxValidationResult.Valid(
                normalizedUrl = trimmed,
                host = normalizedHost,
                isIpLiteral = true,
            )
        }
        Ipv4ParseResult.MalformedNumeric -> return SyntaxValidationResult.Invalid("malformed_ipv4")
        Ipv4ParseResult.NotAnIpLiteral -> Unit
    }

    return SyntaxValidationResult.Valid(
        normalizedUrl = trimmed,
        host = normalizedHost,
        isIpLiteral = false,
    )
}

private fun isDisallowedHostname(host: String): Boolean =
    host == "localhost" ||
        host.endsWith(".localhost") ||
        host == "local" ||
        host.endsWith(".local") ||
        host == "internal" ||
        host.endsWith(".internal") ||
        host == "localdomain" ||
        host.endsWith(".localdomain")

private sealed interface Ipv4ParseResult {
    data class Parsed(val bytes: ByteArray) : Ipv4ParseResult
    data object MalformedNumeric : Ipv4ParseResult
    data object NotAnIpLiteral : Ipv4ParseResult
}

/**
 * Parses standard dotted-quad IPv4 literals as well as non-standard numeric/octal/hex/shorthand
 * IPv4 representations (e.g. `2130706433`, `0x7f000001`, `127.1`, `0177.0.0.1`) that OS resolvers
 * may accept as IPv4 addresses.
 */
private fun parseIpv4Literal(host: String): Ipv4ParseResult {
    val parts = host.split('.')
    if (parts.isEmpty() || parts.size > 4 || parts.any { it.isEmpty() }) {
        return Ipv4ParseResult.NotAnIpLiteral
    }
    val lastPart = parts.last()
    val looksNumeric = parts.all { part ->
        part.startsWith("0x") || part.startsWith("0X") || part.all { it.isDigit() }
    }
    if (!looksNumeric) {
        // Also catch single-part hex/decimal or dotted forms where the last label is numeric
        // (valid DNS TLDs cannot be purely numeric).
        if (lastPart.all { it.isDigit() } || lastPart.startsWith("0x") || lastPart.startsWith("0X")) {
            return Ipv4ParseResult.MalformedNumeric
        }
        return Ipv4ParseResult.NotAnIpLiteral
    }

    val values = LongArray(parts.size)
    for (i in parts.indices) {
        val parsed = parseIpv4Part(parts[i]) ?: return Ipv4ParseResult.MalformedNumeric
        values[i] = parsed
    }

    val address: Long = when (values.size) {
        1 -> {
            if (values[0] !in 0L..0xFFFF_FFFFL) return Ipv4ParseResult.MalformedNumeric
            values[0]
        }
        2 -> {
            if (values[0] !in 0L..0xFFL || values[1] !in 0L..0xFF_FFFFL) return Ipv4ParseResult.MalformedNumeric
            (values[0] shl 24) or values[1]
        }
        3 -> {
            if (values[0] !in 0L..0xFFL || values[1] !in 0L..0xFFL || values[2] !in 0L..0xFFFFL) {
                return Ipv4ParseResult.MalformedNumeric
            }
            (values[0] shl 24) or (values[1] shl 16) or values[2]
        }
        4 -> {
            if (values.any { it !in 0L..0xFFL }) return Ipv4ParseResult.MalformedNumeric
            (values[0] shl 24) or (values[1] shl 16) or (values[2] shl 8) or values[3]
        }
        else -> return Ipv4ParseResult.MalformedNumeric
    }

    return Ipv4ParseResult.Parsed(
        byteArrayOf(
            ((address ushr 24) and 0xFFL).toByte(),
            ((address ushr 16) and 0xFFL).toByte(),
            ((address ushr 8) and 0xFFL).toByte(),
            (address and 0xFFL).toByte(),
        ),
    )
}

private fun parseIpv4Part(part: String): Long? {
    if (part.isEmpty()) return null
    return when {
        part.startsWith("0x") || part.startsWith("0X") -> {
            val hex = part.substring(2)
            if (hex.isEmpty() || hex.length > 8) null else hex.toLongOrNull(16)
        }
        part.length > 1 && part.startsWith("0") -> {
            if (part.any { it !in '0'..'7' }) null else part.toLongOrNull(8)
        }
        else -> part.toLongOrNull(10)
    }
}

internal fun parseIpv6Literal(literal: String): ByteArray? {
    if (literal.isBlank()) return null
    val doubleColonIndex = literal.indexOf("::")
    if (doubleColonIndex != -1 && literal.indexOf("::", doubleColonIndex + 2) != -1) {
        return null // Only one "::" compression is valid.
    }

    val leftRaw = if (doubleColonIndex == -1) literal else literal.substring(0, doubleColonIndex)
    val rightRaw = if (doubleColonIndex == -1) "" else literal.substring(doubleColonIndex + 2)

    val leftGroups = if (leftRaw.isEmpty()) emptyList() else parseIpv6Side(leftRaw, allowEmbeddedIpv4 = doubleColonIndex == -1) ?: return null
    val rightGroups = if (rightRaw.isEmpty()) emptyList() else parseIpv6Side(rightRaw, allowEmbeddedIpv4 = true) ?: return null

    val totalGroups = leftGroups.size + rightGroups.size
    val groups = if (doubleColonIndex == -1) {
        if (totalGroups != 8) return null
        leftGroups
    } else {
        if (totalGroups >= 8) return null
        val zeros = List(8 - totalGroups) { 0 }
        leftGroups + zeros + rightGroups
    }

    val bytes = ByteArray(16)
    for (i in 0 until 8) {
        val group = groups[i]
        bytes[i * 2] = ((group ushr 8) and 0xFF).toByte()
        bytes[i * 2 + 1] = (group and 0xFF).toByte()
    }
    return bytes
}

private fun parseIpv6Side(side: String, allowEmbeddedIpv4: Boolean): List<Int>? {
    val tokens = side.split(':')
    val result = ArrayList<Int>(tokens.size + 1)
    for (i in tokens.indices) {
        val token = tokens[i]
        if (token.isEmpty()) return null
        if ('.' in token) {
            if (!allowEmbeddedIpv4 || i != tokens.lastIndex) return null
            val ipv4Parts = token.split('.')
            if (ipv4Parts.size != 4) return null
            val octets = IntArray(4)
            for (j in 0 until 4) {
                val octet = ipv4Parts[j].toIntOrNull() ?: return null
                if (octet !in 0..255) return null
                octets[j] = octet
            }
            result += (octets[0] shl 8) or octets[1]
            result += (octets[2] shl 8) or octets[3]
        } else {
            if (token.length > 4) return null
            val group = token.toIntOrNull(16) ?: return null
            if (group !in 0..0xFFFF) return null
            result += group
        }
    }
    return result
}

private fun isPublicIpv4(bytes: ByteArray): Boolean {
    if (bytes.size != 4) return false
    val b0 = bytes[0].toInt() and 0xFF
    val b1 = bytes[1].toInt() and 0xFF
    val b2 = bytes[2].toInt() and 0xFF

    if (b0 == 0) return false // 0.0.0.0/8 (unspecified / current network)
    if (b0 == 10) return false // 10.0.0.0/8 (RFC 1918 private)
    if (b0 == 100 && b1 in 64..127) return false // 100.64.0.0/10 (CGNAT / shared)
    if (b0 == 127) return false // 127.0.0.0/8 (loopback)
    if (b0 == 169 && b1 == 254) return false // 169.254.0.0/16 (link-local / metadata)
    if (b0 == 172 && b1 in 16..31) return false // 172.16.0.0/12 (RFC 1918 private)
    if (b0 == 192 && b1 == 0 && b2 == 0) return false // 192.0.0.0/24 (IETF protocol)
    if (b0 == 192 && b1 == 0 && b2 == 2) return false // 192.0.2.0/24 (TEST-NET-1)
    if (b0 == 192 && b1 == 168) return false // 192.168.0.0/16 (RFC 1918 private)
    if (b0 == 198 && (b1 == 18 || b1 == 19)) return false // 198.18.0.0/15 (benchmarking)
    if (b0 == 198 && b1 == 51 && b2 == 100) return false // 198.51.100.0/24 (TEST-NET-2)
    if (b0 == 203 && b1 == 0 && b2 == 113) return false // 203.0.113.0/24 (TEST-NET-3)
    if (b0 >= 224) return false // 224.0.0.0/4 multicast & 240.0.0.0/4 reserved / broadcast

    return true
}

private fun isPublicIpv6(bytes: ByteArray): Boolean {
    if (bytes.size != 16) return false
    val b0 = bytes[0].toInt() and 0xFF
    val b1 = bytes[1].toInt() and 0xFF

    // ::/128 (unspecified) and ::1/128 (loopback) and ::/96 (deprecated IPv4-compatible)
    val first12Zero = (0 until 12).all { bytes[it].toInt() == 0 }
    if (first12Zero) return false

    // ::ffff:0:0/96 (IPv4-mapped IPv6, e.g. ::ffff:127.0.0.1)
    val isIpv4Mapped = (0 until 10).all { bytes[it].toInt() == 0 } &&
        (bytes[10].toInt() and 0xFF) == 0xFF &&
        (bytes[11].toInt() and 0xFF) == 0xFF
    if (isIpv4Mapped) return false

    // 64:ff9b::/96 (NAT64 well-known prefix)
    val isNat64 = b0 == 0x00 && b1 == 0x64 &&
        (bytes[2].toInt() and 0xFF) == 0xFF && (bytes[3].toInt() and 0xFF) == 0x9B &&
        (4 until 12).all { bytes[it].toInt() == 0 }
    if (isNat64) return false

    // 100::/64 (discard-only)
    if (b0 == 0x01 && b1 == 0x00 && (2 until 8).all { bytes[it].toInt() == 0 }) return false

    // 2001:db8::/32 (documentation)
    if (b0 == 0x20 && b1 == 0x01 &&
        (bytes[2].toInt() and 0xFF) == 0x0D && (bytes[3].toInt() and 0xFF) == 0xB8
    ) {
        return false
    }

    // fc00::/7 (Unique Local Addresses: fc00:: - fdff::)
    if ((b0 and 0xFE) == 0xFC) return false

    // fe80::/10 (Link-local: fe80:: - febf::)
    if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return false

    // fec0::/10 (Deprecated site-local)
    if (b0 == 0xFE && (b1 and 0xC0) == 0xC0) return false

    // ff00::/8 (Multicast)
    if (b0 == 0xFF) return false

    return true
}

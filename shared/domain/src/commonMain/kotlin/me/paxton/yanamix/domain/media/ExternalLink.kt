package me.paxton.yanamix.domain.media

/**
 * 媒体条目的外部链接（Emby BaseItemDto.ExternalUrls 校验后透传）。
 * [name] 为服务端返回的展示名（如 IMDb、TheMovieDb、Trakt），[url] 为对应外链地址。
 * 不自造 URL 模板；name 为空或 url 非合法 HTTP(S) 外链的项在映射层与缓存读取层被丢弃。
 */
data class ExternalLink(
    val name: String,
    val url: String,
)

private val ILLEGAL_EXTERNAL_URL_CHARS = charArrayOf('<', '>', '"', '{', '}', '|', '\\', '^', '`')

/**
 * 校验并规范化外部链接，仅允许带非空主机的 `http` / `https`（大小写不敏感）URL。
 *
 * 拒绝控制字符、内嵌空白、相对协议（`//...`）、缺失主机（`https:///...`）以及非法端口或非法 URI 字符。
 * 合法时返回去除首尾空白且 scheme 规范为小写的 URL；不合法时返回 `null`。
 */
fun sanitizeExternalHttpUrl(raw: String): String? {
    if (raw.any { it.isISOControl() && it != '\t' }) return null
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.any { it.isISOControl() || it.isWhitespace() || it in ILLEGAL_EXTERNAL_URL_CHARS }) {
        return null
    }

    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = trimmed.substring(0, schemeEnd).lowercase()
    if (scheme != "http" && scheme != "https") return null

    val rest = trimmed.substring(schemeEnd + 3)
    if (rest.isEmpty()) return null

    val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        .let { if (it == -1) rest.length else it }
    val authority = rest.substring(0, authorityEnd)
    if (authority.isEmpty()) return null
    if (authority.count { it == '@' } > 1) return null

    val hostPort = authority.substringAfterLast('@')
    if (hostPort.isEmpty()) return null

    if (!isValidHostPort(hostPort)) return null

    return scheme + trimmed.substring(schemeEnd)
}

private fun isValidHostPort(hostPort: String): Boolean {
    if (hostPort.startsWith('[')) {
        val closingBracket = hostPort.indexOf(']')
        if (closingBracket <= 1) return false
        val ipv6Host = hostPort.substring(1, closingBracket)
        if (ipv6Host.isEmpty() || !ipv6Host.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) {
            return false
        }
        val remainder = hostPort.substring(closingBracket + 1)
        if (remainder.isEmpty()) return true
        if (!remainder.startsWith(':')) return false
        return isValidPort(remainder.substring(1))
    }

    val colonIndex = hostPort.indexOf(':')
    val host: String
    if (colonIndex >= 0) {
        if (hostPort.indexOf(':', colonIndex + 1) >= 0) return false
        host = hostPort.substring(0, colonIndex)
        if (!isValidPort(hostPort.substring(colonIndex + 1))) return false
    } else {
        host = hostPort
    }

    if (host.isEmpty() || host.startsWith('.') || host.contains("..")) return false
    return host.all { ch ->
        ch in 'a'..'z' ||
            ch in 'A'..'Z' ||
            ch in '0'..'9' ||
            ch == '-' ||
            ch == '.' ||
            ch == '_' ||
            ch.code > 0x7F
    }
}

private fun isValidPort(portStr: String): Boolean {
    if (portStr.isEmpty() || !portStr.all { it in '0'..'9' }) return false
    val port = portStr.toIntOrNull() ?: return false
    return port in 1..65535
}

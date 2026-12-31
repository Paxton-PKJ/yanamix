package me.paxton.yanamix.platform.api.network

/**
 * Normalized HTTP origin (`scheme://host[:non-default-port]`) shared by URL ownership matching
 * and redirect security guards so all transports agree on origin equivalence.
 */
data class HttpOrigin private constructor(
    val scheme: String,
    val host: String,
    val port: Int,
    val isDefaultPort: Boolean,
) {
    /** Canonical `scheme://host[:port]` string with lowercase scheme/host and default port omitted. */
    val normalized: String = if (isDefaultPort) "$scheme://$host" else "$scheme://$host:$port"

    fun isSameOrigin(other: HttpOrigin): Boolean = this == other

    /**
     * Returns true iff [target] is a same-host `http` -> `https` upgrade on matching ports
     * (either both using their protocol's default port 80/443, or preserving the exact same port).
     */
    fun isHttpsUpgradeTo(target: HttpOrigin): Boolean =
        scheme == "http" &&
            target.scheme == "https" &&
            host == target.host &&
            ((isDefaultPort && target.isDefaultPort) || port == target.port)

    fun isSameOriginOrHttpsUpgrade(target: HttpOrigin): Boolean =
        isSameOrigin(target) || isHttpsUpgradeTo(target)

    override fun toString(): String = normalized

    companion object {
        fun from(
            scheme: String,
            host: String,
            port: Int,
            defaultPort: Int,
        ): HttpOrigin? {
            val normalizedScheme = scheme.trim().lowercase()
            val normalizedHost = host.trim().lowercase()
            if (normalizedScheme.isEmpty() || normalizedHost.isEmpty()) return null
            if (port <= 0) return null
            return HttpOrigin(
                scheme = normalizedScheme,
                host = normalizedHost,
                port = port,
                isDefaultPort = port == defaultPort,
            )
        }
    }
}

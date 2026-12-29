package me.paxton.yanamix.datasource.emby.http

import me.paxton.yanamix.domain.image.ImageRequestPolicy

/** Both independently owned transports read these same settings. Neither sets a total request timeout. */
internal object EmbyImageRequestPolicy : ImageRequestPolicy {
    // TCP connection establishment limit, preserving the API and image clients' existing setting.
    override val connectTimeoutMillis: Long = 15_000L

    // Socket read-idle limit, preserving the existing CDN workaround: the default 10s was observed
    // to reject a slow first byte after a 307 redirect. 60s remains an estimate, not a total duration.
    override val socketTimeoutMillis: Long = 60_000L

    override val accessTokenHeaderName: String = EmbyHeaders.token

    override fun authenticationHeaders(accessToken: String): Map<String, String> =
        EmbyHeaders.accessTokenHeaders(accessToken)
}

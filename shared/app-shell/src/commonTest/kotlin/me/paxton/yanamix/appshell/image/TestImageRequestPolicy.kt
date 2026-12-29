package me.paxton.yanamix.appshell.image

import me.paxton.yanamix.domain.image.ImageRequestPolicy

internal object TestImageRequestPolicy : ImageRequestPolicy {
    override val connectTimeoutMillis: Long = 1_234L
    override val socketTimeoutMillis: Long = 5_678L
    override val accessTokenHeaderName: String = "X-Test-Token"
    override fun authenticationHeaders(accessToken: String): Map<String, String> =
        mapOf(accessTokenHeaderName to accessToken)
}

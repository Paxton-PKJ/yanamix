package me.paxton.yanamix.domain.image

/** Request settings supplied by the media source; image consumers keep their own transport. */
interface ImageRequestPolicy {
    val connectTimeoutMillis: Long
    val socketTimeoutMillis: Long
    val accessTokenHeaderName: String

    fun authenticationHeaders(accessToken: String): Map<String, String>
}

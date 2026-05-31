package me.paxton.yanamix.datasource.emby.http

import io.ktor.http.HttpMethod

internal data class EmbyRequest(
    val method: HttpMethod,
    val endpoint: EmbyEndpoint,
    val queryParameters: List<EmbyQueryParameter> = emptyList(),
    val unauthorizedStrategy: EmbyUnauthorizedStrategy = EmbyUnauthorizedStrategy.InvalidSession,
) {
    companion object
}

internal data class EmbyQueryParameter(
    val name: String,
    val value: String,
)

internal enum class EmbyUnauthorizedStrategy {
    AuthenticationFailed,
    InvalidSession,
}

internal fun embyQueryParameter(name: String, value: String?): EmbyQueryParameter? =
    value?.let { EmbyQueryParameter(name, it) }
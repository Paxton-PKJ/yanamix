package me.paxton.yanamix.datasource.api

sealed interface DatasourceError {
    val message: String

    data class AuthenticationFailed(
        override val message: String,
    ) : DatasourceError

    data class NetworkFailure(
        override val message: String,
        val cause: String? = null,
    ) : DatasourceError

    data class PermissionDenied(
        override val message: String,
    ) : DatasourceError

    data class ResponseFailure(
        override val message: String,
        val statusCode: Int? = null,
    ) : DatasourceError

    data class Unsupported(
        override val message: String,
    ) : DatasourceError

    data class InvalidSession(
        override val message: String,
    ) : DatasourceError
}

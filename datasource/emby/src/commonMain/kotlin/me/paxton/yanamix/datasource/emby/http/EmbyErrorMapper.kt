package me.paxton.yanamix.datasource.emby.http

import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.errors.IOException
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.domain.retry.isTransientHttpStatus

internal object EmbyErrorMapper {
    internal enum class Classification {
        Transient,
        Permanent,
        Authentication,
        Unknown,
    }

    internal fun classify(statusCode: Int): Classification = when {
        statusCode.isTransientHttpStatus() -> Classification.Transient
        statusCode == HttpStatusCode.BadRequest.value || statusCode == HttpStatusCode.NotFound.value -> Classification.Permanent
        statusCode == HttpStatusCode.Unauthorized.value || statusCode == HttpStatusCode.Forbidden.value -> Classification.Authentication
        else -> Classification.Unknown
    }

    fun fromStatus(status: HttpStatusCode, request: EmbyRequest): DatasourceError = when (classify(status.value)) {
        Classification.Authentication -> when (status.value) {
            HttpStatusCode.Unauthorized.value -> when (request.unauthorizedStrategy) {
                EmbyUnauthorizedStrategy.AuthenticationFailed -> DatasourceError.AuthenticationFailed(
                    message = "Emby authentication failed with HTTP ${status.value}.",
                )
                EmbyUnauthorizedStrategy.InvalidSession -> DatasourceError.InvalidSession(
                    message = "Emby session is invalid or expired.",
                )
            }
            else -> DatasourceError.PermissionDenied(
                message = "Emby denied access with HTTP ${status.value}.",
            )
        }
        Classification.Transient,
        Classification.Permanent,
        Classification.Unknown,
        -> DatasourceError.ResponseFailure(
            message = "Emby returned HTTP ${status.value} ${status.description}.",
            statusCode = status.value,
        )
    }

    fun fromNetworkFailure(error: IOException): DatasourceError.NetworkFailure = DatasourceError.NetworkFailure(
        message = "Failed to reach Emby server.",
        cause = error.message,
    )

    fun fromSerializationFailure(
        status: HttpStatusCode?,
        error: SerializationException,
    ): DatasourceError.ResponseFailure = DatasourceError.ResponseFailure(
        message = "Failed to decode Emby response: ${error.message.orEmpty()}",
        statusCode = status?.value,
    )

    fun fromUnexpectedFailure(
        status: HttpStatusCode?,
        error: Throwable,
    ): DatasourceError.ResponseFailure = DatasourceError.ResponseFailure(
        message = "Unexpected Emby response failure: ${error.message.orEmpty()}",
        statusCode = status?.value,
    )
}

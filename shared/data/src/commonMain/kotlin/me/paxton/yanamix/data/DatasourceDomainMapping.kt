package me.paxton.yanamix.data

import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.domain.error.DomainError

internal fun DatasourceError.toDomainError(): DomainError = when (this) {
    is DatasourceError.AuthenticationFailed -> DomainError.Unauthorized(message)
    is DatasourceError.InvalidSession -> DomainError.Unauthorized(message)
    is DatasourceError.PermissionDenied -> DomainError.Unauthorized(message)
    is DatasourceError.Unsupported -> DomainError.Unsupported(message)
    is DatasourceError.NetworkFailure -> DomainError.NetworkFailure(message, cause)
    is DatasourceError.ResponseFailure -> DomainError.ResponseFailure(message, statusCode)
}

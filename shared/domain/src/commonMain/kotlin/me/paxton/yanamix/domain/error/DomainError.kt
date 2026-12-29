package me.paxton.yanamix.domain.error

sealed interface DomainError {
    val message: String

    data class NotFound(
        override val message: String,
    ) : DomainError

    data class Unauthorized(
        override val message: String,
    ) : DomainError

    data class Unsupported(
        override val message: String,
    ) : DomainError

    data class Validation(
        override val message: String,
    ) : DomainError

    data class ExternalFailure(
        override val message: String,
        val cause: String? = null,
    ) : DomainError

    data class NetworkFailure(
        override val message: String,
        val cause: String? = null,
    ) : DomainError

    data class ResponseFailure(
        override val message: String,
        val statusCode: Int? = null,
    ) : DomainError

    data class StorageFailure(
        override val message: String,
        val cause: String? = null,
    ) : DomainError
}

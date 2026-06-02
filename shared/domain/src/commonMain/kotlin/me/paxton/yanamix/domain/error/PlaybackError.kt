package me.paxton.yanamix.domain.error

sealed interface PlaybackError : DomainError {
    data class MissingSession(
        override val message: String,
    ) : PlaybackError

    data class ReporterUnsupported(
        override val message: String,
    ) : PlaybackError

    data class AuthenticationExpired(
        override val message: String,
    ) : PlaybackError

    data class NetworkFailure(
        override val message: String,
        val cause: String? = null,
    ) : PlaybackError

    data class ResponseFailure(
        override val message: String,
    ) : PlaybackError

    data class ResolverFailure(
        override val message: String,
        val cause: String? = null,
    ) : PlaybackError

    data class StorageFailure(
        override val message: String,
        val cause: String? = null,
    ) : PlaybackError
}
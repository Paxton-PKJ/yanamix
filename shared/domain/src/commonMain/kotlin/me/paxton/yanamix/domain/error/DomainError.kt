package me.paxton.yanamix.domain.error

sealed interface DomainError {
    val message: String
    val code: DomainErrorCode? get() = null

    data class NotFound(
        override val message: String,
        override val code: DomainErrorCode? = null,
    ) : DomainError

    data class Unauthorized(
        override val message: String,
        override val code: DomainErrorCode? = null,
    ) : DomainError

    /**
     * 已认证但服务器拒绝本操作（HTTP 403）。与 [Unauthorized] 区分：重新登录拿不到权限，
     * 故不触发登录引导或待同步队列的认证阻塞，只让该操作失败。
     */
    data class PermissionDenied(
        override val message: String,
        override val code: DomainErrorCode? = null,
    ) : DomainError

    data class Unsupported(
        override val message: String,
        override val code: DomainErrorCode? = null,
    ) : DomainError

    data class Validation(
        override val message: String,
        override val code: DomainErrorCode? = null,
    ) : DomainError

    data class ExternalFailure(
        override val message: String,
        val cause: String? = null,
        override val code: DomainErrorCode? = null,
    ) : DomainError

    data class NetworkFailure(
        override val message: String,
        val cause: String? = null,
        override val code: DomainErrorCode? = null,
    ) : DomainError

    data class ResponseFailure(
        override val message: String,
        val statusCode: Int? = null,
        override val code: DomainErrorCode? = null,
    ) : DomainError

    data class StorageFailure(
        override val message: String,
        val cause: String? = null,
        override val code: DomainErrorCode? = null,
    ) : DomainError
}

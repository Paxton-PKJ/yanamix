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
        val detail: ValidationDetail? = null,
    ) : DomainError

    sealed interface ValidationDetail {
        data class IconPackOccupiedByServers(val serverCount: Int) : ValidationDetail
    }

    data class ExternalFailure(
        override val message: String,
        val cause: String? = null,
        /**
         * 标记该失败源于会话切换或并发代际更替导致的在途结果失效（而非普通网络/服务端故障）。
         * 消费端应据此显式放弃旧批次提交，不得通过匹配错误文案判断。
         */
        val superseded: Boolean = false,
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

/**
 * 该错误是否表示在途结果因会话切换或并发代际更替而失效。
 * 供消费端与普通网络/服务端故障区分，避免旧会话整批内容覆盖当前会话状态。
 */
val DomainError.isSuperseded: Boolean
    get() = this is DomainError.ExternalFailure && superseded

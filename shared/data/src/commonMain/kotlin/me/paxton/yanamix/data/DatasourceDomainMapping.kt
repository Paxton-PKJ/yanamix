package me.paxton.yanamix.data

import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.domain.error.DomainError

// 403 与 404 的领域语义见 docs/adr/fda442c3-d651-4b68-ad56-19b9aa094fe0-queue-user-scope-blocking-and-permission-errors.md：
// 403 是 PermissionDenied（重新登录无效，不进认证阻塞）；远端 404 是 NotFound，供依赖「未找到」的回退分支使用。
// 只有 404 改变领域类型，其余状态码保留 ResponseFailure(statusCode) 供重试资格按 5xx 判断。
internal fun DatasourceError.toDomainError(): DomainError = when (this) {
    is DatasourceError.AuthenticationFailed -> DomainError.Unauthorized(message)
    is DatasourceError.InvalidSession -> DomainError.Unauthorized(message)
    is DatasourceError.PermissionDenied -> DomainError.PermissionDenied(message)
    is DatasourceError.Unsupported -> DomainError.Unsupported(message)
    is DatasourceError.NetworkFailure -> DomainError.NetworkFailure(message, cause)
    is DatasourceError.ResponseFailure -> if (statusCode == HttpNotFound) {
        DomainError.NotFound(message)
    } else {
        DomainError.ResponseFailure(message, statusCode)
    }
}

private const val HttpNotFound = 404

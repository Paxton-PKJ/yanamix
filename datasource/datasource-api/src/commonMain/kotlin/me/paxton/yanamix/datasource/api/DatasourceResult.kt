package me.paxton.yanamix.datasource.api

import kotlin.time.Instant

sealed interface DatasourceResult<out T> {
    data class Success<T>(
        val value: T,
        /** 服务端 HTTP Date；仅由实际响应提供，调用方不得用客户端时钟替代。 */
        val serverDate: Instant? = null,
    ) : DatasourceResult<T>

    data class Failure(
        val error: DatasourceError,
        /** Optional response Date is transport evidence only; its presence never means the request succeeded. */
        val serverDate: Instant? = null,
    ) : DatasourceResult<Nothing>
}

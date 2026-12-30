package me.paxton.yanamix.danmaku.api

interface DanmakuProvider {
    val id: String
    val capabilities: DanmakuProviderCapabilities

    /**
     * @param address 对于 baseUrl 可配的 provider（如 dandanplay-compatible），指定请求地址；
     *                固定地址的 provider（如 dandanplay 官方）忽略此参数。
     */
    suspend fun search(query: DanmakuSearchQuery, address: String? = null): DanmakuProviderResult<List<DanmakuMatch>>
    suspend fun fetch(episodeId: String): DanmakuProviderResult<List<Danmaku>>
}

enum class DanmakuProviderErrorCode {
    MissingAddress,
    InvalidEpisodeId,
    HttpFailure,
    ProviderError,
    NetworkOrRequestFailure,
    Unknown,
}

sealed interface DanmakuProviderResult<out T> {
    data class Success<T>(val data: T) : DanmakuProviderResult<T>
    data class Error(
        val message: String,
        val cause: Throwable? = null,
        val code: DanmakuProviderErrorCode = DanmakuProviderErrorCode.Unknown,
        val httpStatusCode: Int? = null,
    ) : DanmakuProviderResult<Nothing>
}

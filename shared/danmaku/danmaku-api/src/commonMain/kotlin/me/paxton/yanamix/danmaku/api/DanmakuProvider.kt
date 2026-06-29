package me.paxton.yanamix.danmaku.api

interface DanmakuProvider {
    val id: String
    val capabilities: DanmakuProviderCapabilities

    suspend fun search(query: DanmakuSearchQuery): DanmakuProviderResult<List<DanmakuMatch>>
    suspend fun fetch(episodeId: String): DanmakuProviderResult<List<Danmaku>>
}

sealed interface DanmakuProviderResult<out T> {
    data class Success<T>(val data: T) : DanmakuProviderResult<T>
    data class Error(val message: String, val cause: Throwable? = null) : DanmakuProviderResult<Nothing>
}

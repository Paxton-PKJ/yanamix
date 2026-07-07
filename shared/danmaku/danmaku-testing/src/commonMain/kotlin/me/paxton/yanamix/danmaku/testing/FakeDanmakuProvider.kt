package me.paxton.yanamix.danmaku.testing

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuProvider
import me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery

class FakeDanmakuProvider(
    override val id: String = "fake-provider",
    override val capabilities: DanmakuProviderCapabilities = DanmakuProviderCapabilities(),
    private val searchResults: MutableMap<String, List<DanmakuMatch>> = mutableMapOf(),
    private val fetchResults: MutableMap<String, List<Danmaku>> = mutableMapOf(),
    private var searchError: String? = null,
    private var fetchError: String? = null,
) : DanmakuProvider {

    val searchCalls = mutableListOf<Pair<DanmakuSearchQuery, String?>>()
    val fetchCalls = mutableListOf<String>()

    fun givenSearchResults(title: String, matches: List<DanmakuMatch>) {
        searchResults[title] = matches
    }

    fun givenFetchResults(episodeId: String, danmaku: List<Danmaku>) {
        fetchResults[episodeId] = danmaku
    }

    fun givenSearchError(message: String) {
        searchError = message
    }

    fun givenFetchError(message: String) {
        fetchError = message
    }

    override suspend fun search(query: DanmakuSearchQuery, address: String?): DanmakuProviderResult<List<DanmakuMatch>> {
        searchCalls += query to address
        searchError?.let { return DanmakuProviderResult.Error(it) }
        return DanmakuProviderResult.Success(searchResults[query.title] ?: emptyList())
    }

    override suspend fun fetch(episodeId: String): DanmakuProviderResult<List<Danmaku>> {
        fetchCalls += episodeId
        fetchError?.let { return DanmakuProviderResult.Error(it) }
        return DanmakuProviderResult.Success(fetchResults[episodeId] ?: emptyList())
    }
}

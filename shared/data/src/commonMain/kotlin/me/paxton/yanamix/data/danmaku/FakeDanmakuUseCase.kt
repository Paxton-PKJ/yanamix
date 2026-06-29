package me.paxton.yanamix.data.danmaku

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.domain.error.DomainResult

class FakeDanmakuUseCase : DanmakuUseCase {

    var resolveResult: DomainResult<List<Danmaku>> = DomainResult.Success(emptyList())
    var manualFetchResult: DomainResult<List<Danmaku>> = DomainResult.Success(emptyList())
    var searchResult: DomainResult<List<DanmakuMatch>> = DomainResult.Success(emptyList())

    override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<List<Danmaku>> = resolveResult

    override suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<List<Danmaku>> = manualFetchResult

    override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuMatch>> = searchResult
}

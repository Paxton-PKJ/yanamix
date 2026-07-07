package me.paxton.yanamix.data.danmaku

import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.domain.error.DomainResult

class FakeDanmakuUseCase : DanmakuUseCase {

    var resolveResult: DomainResult<DanmakuResolveOutcome> = DomainResult.Success(DanmakuResolveOutcome.Empty)
    var manualFetchResult: DomainResult<DanmakuResolveOutcome> = DomainResult.Success(DanmakuResolveOutcome.Empty)
    var searchResult: DomainResult<List<DanmakuSourceSearchResult>> = DomainResult.Success(emptyList())
    var countResult: DomainResult<Int> = DomainResult.Success(0)

    override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<DanmakuResolveOutcome> = resolveResult

    override suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<DanmakuResolveOutcome> = manualFetchResult

    override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> = searchResult

    override suspend fun countDanmaku(providerId: String, episodeId: String): DomainResult<Int> = countResult
}

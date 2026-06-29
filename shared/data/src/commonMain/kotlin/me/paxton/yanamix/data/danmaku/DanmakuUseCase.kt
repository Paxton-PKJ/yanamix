package me.paxton.yanamix.data.danmaku

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.domain.error.DomainResult

interface DanmakuUseCase {
    suspend fun resolve(query: DanmakuSearchQuery): DomainResult<List<Danmaku>>
    suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<List<Danmaku>>
    suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuMatch>>
}

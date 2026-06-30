package me.paxton.yanamix.data.danmaku

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.domain.error.DomainResult

interface DanmakuUseCase {
    suspend fun resolve(query: DanmakuSearchQuery): DomainResult<List<Danmaku>>
    suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<List<Danmaku>>
    suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>>
}

/**
 * 单个弹幕源的手动选集搜索结果（驱动播放器内按源分 Tab 展示）。
 *
 * - [matches] 成功时的匹配列表，失败/空时为 emptyList。
 * - [error] 失败时的错误信息，成功时为 null。
 */
data class DanmakuSourceSearchResult(
    val providerId: String,
    val sourceName: String,
    val matches: List<DanmakuMatch>,
    val error: String?,
)

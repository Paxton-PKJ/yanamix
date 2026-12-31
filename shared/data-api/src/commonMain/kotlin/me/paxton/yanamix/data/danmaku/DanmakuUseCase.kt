package me.paxton.yanamix.data.danmaku

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult

interface DanmakuUseCase {
    suspend fun resolve(query: DanmakuSearchQuery): DomainResult<DanmakuResolveOutcome>
    suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<DanmakuResolveOutcome>
    suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>>

    /**
     * 拉取某一集的弹幕并返回过滤后条数，仅用于手动选集列表展示「每条目弹幕数量」。
     * search/bangumi 接口不返回逐集弹幕数，故须对单集额外 fetch；调用方按需（切到该源 Tab）并发触发。
     */
    suspend fun countDanmaku(providerId: String, episodeId: String): DomainResult<Int>
}

/**
 * 一次成功匹配/拉取的结果：弹幕列表 + 命中来源信息，供 overlay 面板显示「当前弹幕：源 · 番名」。
 *
 * - [sourceName] 命中的弹幕源显示名（如「弹弹play」「我的自部署源」）。
 * - [animeTitle] 命中番剧标题（自动匹配时来自打分胜出候选；手动选集时来自所选条目）。
 * - [episodeTitle] 命中集标题，可空。
 * - [providerId] 命中 provider id，用于后续重拉/路由。
 * - 自动匹配未命中任何集时返回 [danmaku] 为空、其余信息为 null（非失败）。
 */
data class DanmakuResolveOutcome(
    val danmaku: List<Danmaku>,
    val sourceName: String? = null,
    val animeTitle: String? = null,
    val episodeTitle: String? = null,
    val providerId: String? = null,
) {
    companion object {
        val Empty = DanmakuResolveOutcome(danmaku = emptyList())
    }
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
    val errorCode: DomainErrorCode? = null,
)

/**
 * 日志用弹幕 episodeId 脱敏：兼容源（`dandanplay-compatible`）的真实 ID 为 `address|realId`，
 * 其中 `address` 可能包含自建服务器地址与查询参数；仅用于日志展示，不得用于修改真实请求或持久化绑定 ID。
 */
fun redactDanmakuEpisodeIdForLog(episodeId: String): String {
    val sepIdx = episodeId.indexOf('|')
    val candidate = if (sepIdx >= 0) {
        val realId = episodeId.substring(sepIdx + 1)
        if (realId.isBlank()) return "<redacted>"
        "<redacted-source>|$realId"
    } else {
        episodeId
    }
    return if ("://" in candidate || "?" in candidate) "<redacted>" else candidate
}

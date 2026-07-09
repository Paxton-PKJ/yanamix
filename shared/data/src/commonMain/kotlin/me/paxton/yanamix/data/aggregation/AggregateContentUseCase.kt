package me.paxton.yanamix.data.aggregation

import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult

/**
 * 聚合内容用例（ADR-0042）：把搜索 / 收藏 / 继续观看这三处「列表型」请求，向所有标记为
 * [me.paxton.yanamix.domain.server.ServerProfile.participatesInAggregation] 的服务器并发扇出，
 * 结果按来源服务器分区返回，不去重、不跨服务器判同（判同只在详情页，见 [FindSameMediaAcrossServersUseCase]）。
 *
 * 返回 [DomainResult]：
 * - 外层 [DomainResult.Failure] 表示连「参与聚合的服务器清单」都取不到（无法分区），是整体失败；
 * - 外层 [DomainResult.Success] 携带 [ServerPartitioned]，其中单台服务器失败在对应分区以
 *   [me.paxton.yanamix.domain.aggregation.PartitionStatus.Degraded] 显式暴露，不牵连其他分区、不吞错。
 *
 * 无任何服务器参与聚合时返回 `Success(ServerPartitioned(emptyList()))`，由上层呈现空态。
 */
interface AggregateContentUseCase {
    /** 聚合搜索：各参与服务器执行同一关键词查询，按服务器分区返回。 */
    suspend fun search(
        keyword: String,
        mediaTypes: Set<MediaType>,
        includePeople: Boolean,
    ): DomainResult<ServerPartitioned<SearchResult>>

    /** 聚合收藏：各参与服务器按同一类型（或演员）过滤收藏，按服务器分区返回。 */
    suspend fun favorites(
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
    ): DomainResult<ServerPartitioned<SearchResult>>

    /** 聚合继续观看：各参与服务器返回其继续观看列表，按服务器分区返回（聚合历史页专用）。 */
    suspend fun continueWatching(): DomainResult<ServerPartitioned<MediaItem>>
}

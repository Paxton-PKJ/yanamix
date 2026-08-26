package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 聚合内容用例（ADR-0042）：把搜索 / 收藏 / 继续观看这三处「列表型」请求，向所有标记为
 * [me.paxton.yanamix.domain.server.ServerProfile.participatesInAggregation] 的服务器并发扇出，
 * 结果按来源服务器分区返回，不去重、不跨服务器判同（判同只在详情页，见 [FindSameMediaAcrossServersUseCase]）。
 *
 * 返回 [DomainResult]：
 * - 外层 [DomainResult.Failure] 表示连「参与聚合的服务器清单」都取不到（无法分区），是整体失败；
 * - 外层 [DomainResult.Success] 先携带 [ServerPartitionUpdate.Initialized] 建立完整 [ServerPartitioned]
 *   骨架，再按完成顺序发出 [ServerPartitionUpdate.Updated]；单台服务器失败在对应分区以
 *   [me.paxton.yanamix.domain.aggregation.PartitionStatus.Degraded] 显式暴露，不牵连其他分区、不吞错。
 *
 * 无任何服务器参与聚合时只发出空的 Initialized，由上层呈现空态。
 */
interface AggregateContentUseCase {
    /** 聚合搜索：各参与服务器执行同一关键词查询，按服务器分区返回。 */
    fun search(
        keyword: String,
        mediaTypes: Set<MediaType>,
        includePeople: Boolean,
    ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>>

    suspend fun searchPartition(
        server: ServerProfile,
        keyword: String,
        mediaTypes: Set<MediaType>,
        includePeople: Boolean,
    ): ServerPartition<SearchResult>

    /**
     * 聚合收藏：各参与服务器按同一类型（或演员）过滤收藏，按服务器分区返回。
     *
     * @param cachePolicy 透传给每台服务器的 [me.paxton.yanamix.domain.repository.MediaRepository.favorites]
     *   与其内部的可见分类过滤（ADR-0054）。媒体收藏自本轮起是「缓存 + 永远重新校验」端点，故这个参数
     *   **不是可选装饰**：`Default` 才是「先给本地快照、再后台刷新」；手动刷新与脏标记重读必须传
     *   `ForceRefresh`，否则会拿本地缓存冒充一次刷新成功（ADR-0043 手动刷新契约）；
     *   后台刷新落库后的静默重读传 `CacheOnly` 以保证零网络。**演员页签（`favoritePeople = true`）
     *   自 ADR-0059 起同样是缓存端点**，本参数对它同等有效（本条此前写「不进缓存、该参数对它无效」，已过时）。
     */
    fun favorites(
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
        cachePolicy: CachePolicy,
    ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>>

    suspend fun favoritesPartition(
        server: ServerProfile,
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
        cachePolicy: CachePolicy,
    ): ServerPartition<SearchResult>

    /**
     * 聚合继续观看：各参与服务器返回其继续观看列表，按服务器分区返回（聚合历史页专用）。
     *
     * @param cachePolicy 同 [favorites]。继续观看自 ADR-0052 起即为「缓存 + 永远重新校验」端点，
     *   本参数补齐了当时漏掉的透传通道——在它存在之前，聚合历史页的页级手动刷新与每分区刷新
     *   都会立刻拿回同一份本地快照、看不出任何变化。
     */
    fun continueWatching(cachePolicy: CachePolicy): Flow<DomainResult<ServerPartitionUpdate<MediaItem>>>

    suspend fun continueWatchingPartition(
        server: ServerProfile,
        cachePolicy: CachePolicy,
    ): ServerPartition<MediaItem>
}

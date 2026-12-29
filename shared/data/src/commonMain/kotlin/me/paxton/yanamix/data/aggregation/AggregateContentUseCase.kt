package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.error.DomainError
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
     * 聚合收藏的响应式读（ADR-0066 §2 / P2d）：每台参与聚合的服务器订阅自己的
     * [me.paxton.yanamix.domain.repository.MediaRepository.observeFavorites]，各自携带一份
     * [me.paxton.yanamix.domain.repository.Resource]。
     *
     * 取代 `CachedContentRefreshed` 的事件重读：后台刷新落库后由该服务器的 SQL 订阅直接发出新值，
     * 页面不再需要收一条粗粒度事件再回头点查。[cachePolicy] 的含义与 [favoritesPartition] 一致，
     * 它决定的是**订阅建立时**这台服务器要不要回源，与后续由数据库变化驱动的发射无关。
     *
     * 默认 Unsupported：并列新增期间既有替身无需实现（ADR-0066 §6）。
     */
    fun observeFavorites(
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
        cachePolicy: CachePolicy,
    ): Flow<DomainResult<ServerResourceUpdate<SearchResult>>> =
        unsupportedResourceUpdateFlow("Reactive aggregate favorites are not supported by this use case.")

    /**
     * 聚合收藏的**单服务器一次性读**（分区重试用）：对该服务器的响应式读
     * （[me.paxton.yanamix.domain.repository.MediaRepository.observeFavorites] +
     * 可见分类过滤）按 [cachePolicy] 折叠一次（`awaitOnce`，规则见其 KDoc），
     * 而不是长期订阅——重试要的是「这次重读的终值」。
     *
     * @param cachePolicy 透传给每台服务器的 [me.paxton.yanamix.domain.repository.MediaRepository.observeFavorites]
     *   与其内部的可见分类过滤（ADR-0054）。`Default` 是「先给本地快照、再后台刷新」；
     *   手动刷新与分区重试必须传 `ForceRefresh`，否则会拿本地缓存冒充一次刷新成功
     *   （ADR-0043 手动刷新契约）。
     */
    suspend fun favoritesPartition(
        server: ServerProfile,
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
        cachePolicy: CachePolicy,
    ): ServerPartition<SearchResult>

    /**
     * 聚合继续观看的响应式读（ADR-0066 §2 / P2d）。语义同 [observeFavorites]，载荷为
     * [MediaItem]。默认 Unsupported，理由同上。
     */
    fun observeContinueWatching(
        cachePolicy: CachePolicy,
    ): Flow<DomainResult<ServerResourceUpdate<MediaItem>>> =
        unsupportedResourceUpdateFlow("Reactive aggregate continue watching is not supported by this use case.")

    /**
     * 聚合继续观看的**单服务器一次性读**（分区重试用），折叠规则同 [favoritesPartition]
     * （`awaitOnce`）。[cachePolicy] 同彼：本参数补齐了当时漏掉的透传通道——在它存在之前，
     * 聚合历史页的页级手动刷新与每分区刷新都会立刻拿回同一份本地快照、看不出任何变化。
     */
    suspend fun continueWatchingPartition(
        server: ServerProfile,
        cachePolicy: CachePolicy,
    ): ServerPartition<MediaItem>
}

/**
 * 并列新增期的默认实现：发一次显式 [DomainError.Unsupported]，**不伪造空服务器骨架**。
 * 空骨架会被上层当成「没有服务器参与聚合」而画出空态，把「这个替身没实现」静默成一个正常答复。
 */
private fun <T> unsupportedResourceUpdateFlow(
    message: String,
): Flow<DomainResult<ServerResourceUpdate<T>>> = flowOf(DomainResult.Failure(DomainError.Unsupported(message)))

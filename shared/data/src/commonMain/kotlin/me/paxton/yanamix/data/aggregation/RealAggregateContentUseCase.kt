package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.reconcile

/**
 * [AggregateContentUseCase] 的实现（ADR-0042）：组合既有单服务器 [MediaRepository] 方法与
 * [ServerRepository] 的服务器清单，经 [fanOutByServer] 并发扇出并按服务器分区收敛。
 *
 * 不新增任何数据源能力：聚合完全由 data 层「多次调用既有单服务器方法」组合而成，DTO 不上浮、
 * 领域契约不变（ADR-0042 决策）。参与聚合的服务器 = [ServerProfile.participatesInAggregation] 为真者，
 * 顺序沿用 [ServerRepository.servers] 返回顺序（即服务器管理页顺序）。
 *
 * 搜索、收藏与继续观看都按每服务器「被屏蔽媒体库分类」过滤（ADR-0034/0035）：与单服务器媒体库页
 * （`LibraryStateHolder`）、搜索页（`SearchStateHolder`）一致。归属判定沿用同一分层规则
 * （自身 libraryId 命中已知顶层库直接采信，否则经 [MediaRepository.resolveItemLibraryId] 缓存 + 祖先链解析；
 * 仍无法解析归属者保留，不误伤）。
 */
class RealAggregateContentUseCase(
    private val mediaRepository: MediaRepository,
    private val serverRepository: ServerRepository,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
) : AggregateContentUseCase {

    override fun search(
        keyword: String,
        mediaTypes: Set<MediaType>,
        includePeople: Boolean,
    ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = withParticipatingServers { servers ->
        fanOutByServer(servers) { server ->
            searchOnServer(server, keyword, mediaTypes, includePeople)
        }
    }

    override suspend fun searchPartition(
        server: ServerProfile,
        keyword: String,
        mediaTypes: Set<MediaType>,
        includePeople: Boolean,
    ): ServerPartition<SearchResult> = loadServerPartition(server) {
        searchOnServer(it, keyword, mediaTypes, includePeople)
    }

    override suspend fun favoritesPartition(
        server: ServerProfile,
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
        cachePolicy: CachePolicy,
    ): ServerPartition<SearchResult> = loadServerPartition(server) {
        // P7.1b（ADR-0070 §6 判据 1）：单服务器一次性读改经响应式读折叠（awaitOnce，
        // 规则见其 KDoc），可见分类过滤沿用响应式路径的同一条链。
        //
        // BR.2-F1：隐藏分类过滤读取本地库清单；收藏主查询仍沿用外层策略，避免离线时辅助
        // 联网失败丢弃已取得的本地收藏结果。
        mediaRepository.observeFavorites(
            MediaQuery(
                serverId = it.id,
                mediaTypes = mediaTypes,
                favoritePeople = favoritePeople,
                cachePolicy = cachePolicy,
            ),
        ).filterResourceByVisibleCategories(it, CachePolicy.CacheOnly) { searchResult ->
            (searchResult as? SearchResult.Media)?.item
        }.awaitOnce(cachePolicy)
    }

    override fun observeFavorites(
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
        cachePolicy: CachePolicy,
    ): Flow<DomainResult<ServerResourceUpdate<SearchResult>>> = withParticipatingServers { servers ->
        fanOutResourceByServer(servers) { server ->
            // BR.2-F1：隐藏分类过滤读取本地库清单；收藏主查询仍沿用外层策略，避免离线时
            // 辅助联网失败丢弃已取得的本地收藏结果。
            mediaRepository.observeFavorites(
                MediaQuery(
                    serverId = server.id,
                    mediaTypes = mediaTypes,
                    favoritePeople = favoritePeople,
                    cachePolicy = cachePolicy,
                ),
            ).filterResourceByVisibleCategories(server, CachePolicy.CacheOnly) { searchResult ->
                (searchResult as? SearchResult.Media)?.item
            }
        }
    }

    override fun observeContinueWatching(
        cachePolicy: CachePolicy,
    ): Flow<DomainResult<ServerResourceUpdate<MediaItem>>> = withParticipatingServers { servers ->
        fanOutResourceByServer(servers) { server ->
            mediaRepository.observeWatchHistory(
                MediaQuery(
                    serverId = server.id,
                    mediaTypes = setOf(MediaType.Movie, MediaType.Episode),
                    cachePolicy = cachePolicy,
                ),
            ).filterResourceByVisibleCategories(server, cachePolicy) { it }
        }
    }

    override suspend fun continueWatchingPartition(
        server: ServerProfile,
        cachePolicy: CachePolicy,
    ): ServerPartition<MediaItem> =
        loadServerPartition(server) {
            // P7.1b：同 favoritesPartition，折叠规则见 awaitOnce KDoc。
            mediaRepository.observeWatchHistory(
                MediaQuery(
                    serverId = it.id,
                    mediaTypes = setOf(MediaType.Movie, MediaType.Episode),
                    cachePolicy = cachePolicy,
                ),
            ).filterResourceByVisibleCategories(it, cachePolicy) { it }
                .awaitOnce(cachePolicy)
        }

    private suspend fun searchOnServer(
        server: ServerProfile,
        keyword: String,
        mediaTypes: Set<MediaType>,
        includePeople: Boolean,
    ): DomainResult<List<SearchResult>> {
        val result = mediaRepository.searchResults(
            SearchQuery(
                serverId = server.id,
                keyword = keyword,
                mediaTypes = mediaTypes,
                includePeople = includePeople,
            ),
        )
        return filterSuccessfulResult(server, result, CachePolicy.Default) { searchResult ->
            (searchResult as? SearchResult.Media)?.item
        }
    }

    /**
     * 按本服务器「可见分类」偏好过滤继续观看条目（与 `SearchStateHolder.filterByVisibleCategories` 同一规则，
     * ADR-0034 + ADR-0035 顶层库归属）：
     * - 非 Episode 媒体的自身 libraryId 命中已知顶层库集合时直接采信，否则走
     *   [MediaRepository.resolveItemLibraryId]（缓存 + 祖先链）；Episode 始终按 seriesRef 解析。
     * - 仍无法解析归属者保留（不误伤）。
     * - 偏好读取、库列表或归属解析失败时透传 Failure，由当前服务器分区显式降级。
     * - 无任何隐藏分类时原样返回，不触发归属解析。
     *
     * @param cachePolicy 同时透传给 [MediaRepository.libraries]（ADR-0054）：静默重读要求零网络，
     *   若这里仍按 `Default` 读库列表，一次陈旧命中就会偷偷发起后台刷新。
     *   `resolveItemLibraryId` 仍可能走祖先链联网——那只发生在「有隐藏分类且条目自身 libraryId 不指向
     *   已知顶层库」时，与 `LibraryStateHolder.reloadFromCacheSilently` 接受的是同一处权衡：
     *   为过滤正确性付这一小部分网络，而不是让隐藏的库漏出来。
     */
    private suspend fun <T> filterSuccessfulResult(
        server: ServerProfile,
        result: DomainResult<List<T>>,
        cachePolicy: CachePolicy,
        mediaItemOf: (T) -> MediaItem?,
    ): DomainResult<List<T>> {
        if (result is DomainResult.Failure) return result
        val items = (result as DomainResult.Success).value
        if (items.none { mediaItemOf(it) != null }) return DomainResult.Success(items)
        val hiddenContext = when (val context = loadHiddenLibraryContext(server, cachePolicy)) {
            is DomainResult.Success -> context.value
            is DomainResult.Failure -> return context
        }
        if (hiddenContext.hiddenIds.isEmpty()) return DomainResult.Success(items)

        val unresolvedIds = linkedSetOf<MediaId>()
        for (value in items) {
            val item = mediaItemOf(value) ?: continue
            unresolvedMediaId(item, hiddenContext.knownLibraryIds)?.let { unresolvedIds += it }
        }
        val resolvedById = if (unresolvedIds.isEmpty()) {
            emptyMap()
        } else {
            when (val batch = mediaRepository.resolveItemLibraryIds(server.id, unresolvedIds)) {
                is DomainResult.Success -> batch.value
                is DomainResult.Failure -> return batch
            }
        }
        val visible = mutableListOf<T>()
        for (value in items) {
            val item = mediaItemOf(value)
            if (item == null) {
                visible += value
                continue
            }
            when (
                val resolved = resolvedTopLevelLibraryId(
                    item = item,
                    knownLibraryIds = hiddenContext.knownLibraryIds,
                    resolvedById = resolvedById,
                )
            ) {
                is DomainResult.Success -> {
                    if (resolved.value == null || resolved.value !in hiddenContext.hiddenIds) visible += value
                }
                is DomainResult.Failure -> return resolved
            }
        }
        return DomainResult.Success(visible)
    }

    /**
     * 对每一次发射按本服务器「可见分类」偏好过滤，复用 [filterSuccessfulResult] 的同一条规则
     * （ADR-0034/0035），保证响应式路径与既有 suspend 路径的过滤结果一致。
     *
     * 过滤失败（偏好读取、库清单或归属解析失败）时把本次发射降为「本地无值 + 该失败」，
     * 而不是放行未过滤的列表：隐藏的库漏出来是可见的错误行为，显式失败才符合
     * AGENTS.md 的错误处理原则。这与单服务器收藏页 `FavoritesStateHolder.filterResource` 同形。
     *
     * [Resource.value] 为 null 时原样透传：没有本地值就没什么可过滤，也不该凭空造一个。
     */
    private fun <T> Flow<Resource<List<T>>>.filterResourceByVisibleCategories(
        server: ServerProfile,
        cachePolicy: CachePolicy,
        mediaItemOf: (T) -> MediaItem?,
    ): Flow<Resource<List<T>>> = map { resource ->
        val value = resource.value ?: return@map resource
        when (val filtered = filterSuccessfulResult(server, DomainResult.Success(value), cachePolicy, mediaItemOf)) {
            is DomainResult.Success -> resource.copy(value = filtered.value)
            is DomainResult.Failure -> Resource(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = false,
                lastFailure = filtered.error,
            )
        }
    }

    private data class HiddenLibraryContext(
        val hiddenIds: Set<LibraryId>,
        val knownLibraryIds: Set<LibraryId>,
    )

    private suspend fun loadHiddenLibraryContext(
        server: ServerProfile,
        cachePolicy: CachePolicy,
    ): DomainResult<HiddenLibraryContext> {
        val preference = when (val result = categoryPreferenceRepo.get(server.id)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val libraries = when (val result = mediaRepository.libraries(LibraryQuery(server.id, cachePolicy = cachePolicy))) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val reconciled = preference.reconcile(libraries)
        val hiddenIds = reconciled.preference.entries
            .filterNot { it.visible }
            .mapTo(mutableSetOf()) { it.libraryId }
        val knownLibraryIds = libraries.mapTo(mutableSetOf()) { it.id }
        return DomainResult.Success(HiddenLibraryContext(hiddenIds = hiddenIds, knownLibraryIds = knownLibraryIds))
    }

    private fun unresolvedMediaId(
        item: MediaItem,
        knownLibraryIds: Set<LibraryId>,
    ): MediaId? {
        val own = item.libraryId
        if (item.type != MediaType.Episode && own != null && own in knownLibraryIds) {
            return null
        }
        return when (item.type) {
            MediaType.Episode -> item.seriesRef?.mediaId
            else -> item.ref.mediaId
        }
    }

    private fun resolvedTopLevelLibraryId(
        item: MediaItem,
        knownLibraryIds: Set<LibraryId>,
        resolvedById: Map<MediaId, DomainResult<LibraryId?>>,
    ): DomainResult<LibraryId?> {
        val own = item.libraryId
        if (item.type != MediaType.Episode && own != null && own in knownLibraryIds) {
            return DomainResult.Success(own)
        }
        val idToResolve = when (item.type) {
            MediaType.Episode -> item.seriesRef?.mediaId ?: return DomainResult.Success(null)
            else -> item.ref.mediaId
        }
        return resolvedById[idToResolve]
            ?: DomainResult.Failure(DomainError.StorageFailure("Missing attribution result for ${idToResolve.value}."))
    }

    /**
     * 取参与聚合的服务器清单再执行 [block]。取不到服务器清单（连分区依据都没有）时整体失败，
     * 显式暴露 [ServerRepository.servers] 的错误，不伪造空结果（AGENTS.md 错误处理原则）。
     * 无参与服务器时 [block] 收到空列表，最终得到空分区结果，由上层呈现空态。
     */
    private fun <U> withParticipatingServers(
        block: (List<ServerProfile>) -> Flow<U>,
    ): Flow<DomainResult<U>> = flow {
        when (val servers = serverRepository.servers()) {
            is DomainResult.Success -> block(servers.value.filter { it.participatesInAggregation })
                .collect { update -> emit(DomainResult.Success(update)) }
            is DomainResult.Failure -> emit(DomainResult.Failure(servers.error))
        }
    }
}

package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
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
 * 继续观看按每服务器「被屏蔽媒体库分类」过滤（ADR-0034/0035）：与单服务器媒体库页（`LibraryStateHolder`）、
 * 搜索页（`SearchStateHolder`）一致——被本地屏蔽媒体库的继续观看条目不进聚合历史。归属判定沿用同一分层规则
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

    override fun favorites(
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
    ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = withParticipatingServers { servers ->
        fanOutByServer(servers) { server ->
            favoritesOnServer(server, mediaTypes, favoritePeople)
        }
    }

    override suspend fun favoritesPartition(
        server: ServerProfile,
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
    ): ServerPartition<SearchResult> = loadServerPartition(server) {
        favoritesOnServer(it, mediaTypes, favoritePeople)
    }

    override fun continueWatching(): Flow<DomainResult<ServerPartitionUpdate<MediaItem>>> =
        withParticipatingServers { servers ->
            fanOutByServer(servers) { server ->
                continueWatchingOnServer(server)
            }
        }

    override suspend fun continueWatchingPartition(server: ServerProfile): ServerPartition<MediaItem> =
        loadServerPartition(server) { continueWatchingOnServer(it) }

    private suspend fun searchOnServer(
        server: ServerProfile,
        keyword: String,
        mediaTypes: Set<MediaType>,
        includePeople: Boolean,
    ): DomainResult<List<SearchResult>> = mediaRepository.searchResults(
        SearchQuery(
            serverId = server.id,
            keyword = keyword,
            mediaTypes = mediaTypes,
            includePeople = includePeople,
        ),
    )

    private suspend fun favoritesOnServer(
        server: ServerProfile,
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
    ): DomainResult<List<SearchResult>> = mediaRepository.favorites(
        MediaQuery(
            serverId = server.id,
            mediaTypes = mediaTypes,
            favoritePeople = favoritePeople,
        ),
    )

    /**
     * 单服务器继续观看：取原始观看历史后，按该服务器「被屏蔽媒体库分类」偏好过滤（ADR-0034/0035）。
     * 观看历史读取失败直接透传失败（由分区降级承载，不吞错）；过滤只作用于成功结果。
     */
    private suspend fun continueWatchingOnServer(
        server: ServerProfile,
    ): DomainResult<List<MediaItem>> {
        val result = mediaRepository.watchHistory(
            MediaQuery(
                serverId = server.id,
                mediaTypes = setOf(MediaType.Movie, MediaType.Episode),
            ),
        )
        return when (result) {
            is DomainResult.Success -> DomainResult.Success(filterByVisibleCategories(server, result.value))
            is DomainResult.Failure -> result
        }
    }

    /**
     * 按本服务器「可见分类」偏好过滤继续观看条目（与 `SearchStateHolder.filterByVisibleCategories` 同一规则，
     * ADR-0034 + ADR-0035 顶层库归属）：
     * - 媒体按**顶层库**归属判定：自身 libraryId 命中已知顶层库集合则直接采信，否则走
     *   [MediaRepository.resolveItemLibraryId]（缓存 + 祖先链）；解析到已隐藏库则剔除。
     * - 仍无法解析归属者保留（不误伤）。
     * - 偏好读取失败、库列表失败、或无任何隐藏分类时，不做过滤（显式退回原始列表，不吞错、不伪造）。
     */
    private suspend fun filterByVisibleCategories(
        server: ServerProfile,
        items: List<MediaItem>,
    ): List<MediaItem> {
        val hiddenContext = loadHiddenLibraryContext(server) ?: return items
        if (hiddenContext.hiddenIds.isEmpty()) return items
        return items.filter { item ->
            val resolved = resolveTopLevelLibraryId(server, item, hiddenContext.knownLibraryIds)
            resolved == null || resolved !in hiddenContext.hiddenIds
        }
    }

    private data class HiddenLibraryContext(
        val hiddenIds: Set<LibraryId>,
        val knownLibraryIds: Set<LibraryId>,
    )

    private suspend fun loadHiddenLibraryContext(server: ServerProfile): HiddenLibraryContext? {
        val preference = when (val result = categoryPreferenceRepo.get(server.id)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return null
        }
        val libraries = when (val result = mediaRepository.libraries(LibraryQuery(server.id))) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return null
        }
        val reconciled = preference.reconcile(libraries)
        val hiddenIds = reconciled.preference.entries
            .filterNot { it.visible }
            .mapTo(mutableSetOf()) { it.libraryId }
        val knownLibraryIds = libraries.mapTo(mutableSetOf()) { it.id }
        return HiddenLibraryContext(hiddenIds = hiddenIds, knownLibraryIds = knownLibraryIds)
    }

    private suspend fun resolveTopLevelLibraryId(
        server: ServerProfile,
        item: MediaItem,
        knownLibraryIds: Set<LibraryId>,
    ): LibraryId? {
        val own = item.libraryId
        if (own != null && own in knownLibraryIds) return own
        val refToResolve = when (item.type) {
            MediaType.Episode -> item.seriesRef ?: return null
            else -> item.ref
        }
        return when (val result = mediaRepository.resolveItemLibraryId(refToResolve)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> null
        }
    }

    /**
     * 取参与聚合的服务器清单再执行 [block]。取不到服务器清单（连分区依据都没有）时整体失败，
     * 显式暴露 [ServerRepository.servers] 的错误，不伪造空结果（AGENTS.md 错误处理原则）。
     * 无参与服务器时 [block] 收到空列表，最终得到空分区结果，由上层呈现空态。
     */
    private fun <T> withParticipatingServers(
        block: (List<ServerProfile>) -> Flow<ServerPartitionUpdate<T>>,
    ): Flow<DomainResult<ServerPartitionUpdate<T>>> = flow {
        when (val servers = serverRepository.servers()) {
            is DomainResult.Success -> block(servers.value.filter { it.participatesInAggregation })
                .collect { update -> emit(DomainResult.Success(update)) }
            is DomainResult.Failure -> emit(DomainResult.Failure(servers.error))
        }
    }
}

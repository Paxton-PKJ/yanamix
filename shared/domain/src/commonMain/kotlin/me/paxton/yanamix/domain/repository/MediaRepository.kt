package me.paxton.yanamix.domain.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.Tag
import me.paxton.yanamix.domain.media.TagQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery

interface MediaRepository {
    suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>>

    fun observeLibraries(query: LibraryQuery): Flow<Resource<List<LibrarySummary>>> =
        unsupportedResourceFlow("Reactive libraries are not supported by this repository.")

    suspend fun collectionCounts(serverId: ServerId): DomainResult<MediaCollectionCounts> =
        DomainResult.Failure(DomainError.Unsupported("Media collection counts are not supported by this repository."))

    suspend fun lastPlayedDate(serverId: ServerId): DomainResult<kotlin.time.Instant?> =
        DomainResult.Failure(DomainError.Unsupported("Last played date is not supported by this repository."))

    fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
        unsupportedResourceFlow("Reactive media watch history is not supported by this repository.")

    fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
        unsupportedResourceFlow("Reactive media browsing is not supported by this repository.")

    suspend fun genres(query: GenreQuery): DomainResult<List<Genre>>

    fun observeGenres(query: GenreQuery): Flow<Resource<List<Genre>>> =
        unsupportedResourceFlow("Reactive genres are not supported by this repository.")

    /**
     * 列出某库内标签（Emby `/Tags`）。默认 Unsupported，便于测试桩沿用。
     */
    suspend fun tags(query: TagQuery): DomainResult<List<Tag>> =
        DomainResult.Failure(DomainError.Unsupported("Tags listing is not supported by this repository."))

    suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>>

    /**
     * 按外部 provider id（TMDB / TVDB / IMDb）在指定服务器上精确查找条目（ADR-0042 详情页判同强键路径）。
     * [externalIds] 为源条目携带的全部外部 id，命中其中任意一个即算「同一部」（OR 语义）；[mediaTypes]
     * 限定返回类型（判同粒度在剧/电影层）。数据源无该能力时返回 [DomainError.Unsupported]，由上层降级到
     * 弱键（标题 + 年份 + 类型）判同，不静默吞错。默认 Unsupported，便于不支持该能力的仓库与测试桩沿用。
     */
    suspend fun findByExternalIds(
        serverId: ServerId,
        externalIds: Map<ExternalIdSource, String>,
        mediaTypes: Set<MediaType>,
    ): DomainResult<List<MediaItem>> =
        DomainResult.Failure(DomainError.Unsupported("Find by external ids is not supported by this repository."))

    suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> =
        when (val result = search(query)) {
            is DomainResult.Success -> DomainResult.Success(result.value.map { SearchResult.Media(it) })
            is DomainResult.Failure -> result
        }

    /**
     * 当前激活服务器收藏列表的响应式读（原 ADR-0037 收藏页 / ADR-0054 缓存端点）。
     * 返回 [SearchResult] 以便演员标签携带 [SearchResult.Person]（与 [searchResults] 同构）。
     * 媒体标签用 [MediaQuery.mediaTypes] 指定条目类型；演员标签用 [MediaQuery.favoritePeople] = true 走 Person 路径。
     * 默认 Unsupported，便于不支持该能力的仓库沿用。
     */
    fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> =
        unsupportedResourceFlow("Reactive favorites are not supported by this repository.")

    suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
        DomainResult.Failure(DomainError.Unsupported("Search suggestions are not supported by this repository."))

    suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> =
        DomainResult.Failure(DomainError.Unsupported("Search filter options are not supported by this repository."))

    suspend fun details(ref: MediaRef): DomainResult<MediaDetail>

    fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> =
        unsupportedResourceFlow("Reactive details are not supported by this repository.")

    suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail>

    fun observePersonDetails(ref: PersonRef): Flow<Resource<PersonDetail>> =
        unsupportedResourceFlow("Reactive person details are not supported by this repository.")

    suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit>

    /**
     * 批量写入条目 itemId → 顶层库 libraryId 的归属缓存（ADR-0035）。
     * 由进库详情页 browse 整库 Series 的副产品调用（key 为 seriesId）：整库列表完整、不受「最新 15 条」限制，
     * 是归属缓存的主要来源。实现应做去重写入（内容未变则不重复落库）。
     * 默认空实现，便于不支持归属缓存的仓库沿用。
     */
    suspend fun cacheItemLibraryAttribution(
        serverId: ServerId,
        entries: Map<MediaId, LibraryId>,
    ) {
    }

    /**
     * 解析某个条目所属的顶层库 libraryId（ADR-0035）。
     * 适用于自身 parentId 不指向顶层库的条目：剧集（按 seriesId 解析）、parentId 缺失/指向子文件夹的电影（按自身 id 解析）。
     * 实现应「先查本地归属缓存，未命中再走数据源祖先链兜底」，并把兜底结果写回缓存。
     * 无法解析时返回 `Success(null)`，由上层保留该条目（不误伤）。
     * 默认实现返回 `Success(null)`，便于不支持该能力的仓库与测试桩沿用。
     */
    suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> =
        DomainResult.Success(null)

    /**
     * 批量解析同一服务器上多个条目所属的顶层库 libraryId（ADR-0035）。
     * 外层 [DomainResult] 承载会话缺失或本地存储故障；内层按 [MediaId] 保留逐条解析结果，
     * 使各调用方（搜索 / 收藏 / 首页 / 多服聚合）维持各自既有错误处理语义。
     * 默认实现逐条委托给 [resolveItemLibraryId]，便于测试桩沿用。
     */
    suspend fun resolveItemLibraryIds(
        serverId: ServerId,
        itemIds: Set<MediaId>,
    ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
        if (itemIds.isEmpty()) return DomainResult.Success(emptyMap())
        val results = LinkedHashMap<MediaId, DomainResult<LibraryId?>>(itemIds.size)
        for (itemId in itemIds) {
            results[itemId] = resolveItemLibraryId(MediaRef(serverId, itemId))
        }
        return DomainResult.Success(results)
    }

    /**
     * 返回指定服务器当前活跃会话的不透明身份（不含凭据/token），用于在跨多次仓储调用的
     * 复合批次（如搜索结果 → 归属解析 → 筛选项加载，或媒体库加载）中校验整批请求归属同一会话。
     *
     * 明确区分四种状态：
     * - `Success(SessionIdentity.Active(...))`：存在活跃会话；
     * - `Success(SessionIdentity.LoggedOut)`：已登出 / 无活跃会话；
     * - `Failure(DomainError.Unsupported)`：该仓储未提供会话身份校验（默认实现，便于测试桩沿用）；
     * - `Failure(DomainError.StorageFailure / 其它)`：本地会话存储读取失败，调用方必须显式结束当前请求并允许重试。
     */
    suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<SessionIdentity> =
        DomainResult.Failure(DomainError.Unsupported("Session identity is not supported by this repository."))

    /**
     * 观察指定服务器的真实会话变化信号（登录换号、登出、删除服务器等）。
     * 每次发射携带单调递增的会话代际号，不含凭据；默认返回 `emptyFlow()`（不触发壳层重建）。
     */
    fun observeSessionGeneration(serverId: ServerId): Flow<Long> = emptyFlow()
}

/**
 * 某台服务器当前会话的不透明身份（不含凭据/token/原始用户 ID）。
 */
sealed interface SessionIdentity {
    data class Active(val value: String) : SessionIdentity
    data object LoggedOut : SessionIdentity
}

private fun <T> unsupportedResourceFlow(message: String): Flow<Resource<T>> =
    flowOf(
        Resource(
            value = null,
            origin = Resource.Origin.None,
            lastLoadedAt = null,
            isRevalidating = false,
            lastFailure = DomainError.Unsupported(message),
        ),
    )

package me.paxton.yanamix.datasource.api

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.Tag
import me.paxton.yanamix.domain.media.TagQuery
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

interface MediaDatasource {
    val identity: DatasourceIdentity

    val capabilities: DatasourceCapabilities

    suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit>

    /**
     * 解析服务器自报名称。当用户未填写服务器名称时由 data 层调用：
     * 实现应先尝试无鉴权的公共系统信息端点，再在 [DatasourceServerNameRequest.accessToken] 存在时尝试鉴权端点。
     * 当数据源无法提供名称（字段缺失）时返回 `Success(null)`，由上层决定后备名称。
     * 默认实现返回 `Success(null)`，便于不支持该能力的数据源与测试桩沿用。
     */
    suspend fun resolveServerName(request: DatasourceServerNameRequest): DatasourceResult<String?> =
        DatasourceResult.Success(null)

    /**
     * 解析服务器自报名称与后台版本。默认复用 [resolveServerName] 以兼容现有数据源；支持版本的实现应覆盖本方法，
     * 并从同一次系统信息响应返回两个字段。
     */
    suspend fun resolveServerInfo(request: DatasourceServerNameRequest): DatasourceResult<DatasourceServerInfo?> =
        when (val result = resolveServerName(request)) {
            is DatasourceResult.Success -> DatasourceResult.Success(
                result.value?.let { name -> DatasourceServerInfo(serverName = name) },
            )
            is DatasourceResult.Failure -> result
        }

    suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession>

    suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession>

    suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit>

    suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>>

    suspend fun collectionCounts(session: DatasourceAuthSession): DatasourceResult<MediaCollectionCounts> =
        DatasourceResult.Failure(DatasourceError.Unsupported("Media collection counts are not supported by this datasource."))

    suspend fun lastPlayedDate(session: DatasourceAuthSession): DatasourceResult<kotlin.time.Instant?> =
        DatasourceResult.Failure(DatasourceError.Unsupported("Last played date is not supported by this datasource."))

    suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>>

    suspend fun watchHistory(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> =
        DatasourceResult.Failure(DatasourceError.Unsupported("Media watch history is not supported by this datasource."))

    suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>>

    suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>>

    suspend fun tags(session: DatasourceAuthSession, query: TagQuery): DatasourceResult<List<Tag>> =
        DatasourceResult.Failure(DatasourceError.Unsupported("Tags listing is not supported by this datasource."))

    suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>>

    /**
     * 按外部 provider id（TMDB / TVDB / IMDb 等）在该服务器上精确查找条目（ADR-0042 详情页判同强键路径）。
     * [externalIds] 为「同一部」在源服务器上携带的全部外部 id，语义为「命中其中任意一个即算同一部」（OR）。
     * [mediaTypes] 限定返回类型（详情页判同粒度在剧/电影层，故通常为 Series/Movie）。
     *
     * Emby 映射为 `GET /Users/{UserId}/Items?AnyProviderIdEquals=tmdb.123,imdb.tt456`（逗号分隔、OR 语义）。
     * 数据源无该能力时返回 Unsupported，由上层自动降级到弱键（标题 + 年份 + 类型）判同，
     * 不静默吞错、不伪造空结果（AGENTS.md 错误处理原则）。默认实现返回 Unsupported，便于测试桩沿用。
     */
    suspend fun findByExternalIds(
        session: DatasourceAuthSession,
        externalIds: Map<me.paxton.yanamix.domain.media.ExternalIdSource, String>,
        mediaTypes: Set<me.paxton.yanamix.domain.media.MediaType>,
    ): DatasourceResult<PagedResult<MediaItem>> =
        DatasourceResult.Failure(DatasourceError.Unsupported("Find by external ids is not supported by this datasource."))

    suspend fun searchResults(
        session: DatasourceAuthSession,
        query: SearchQuery,
    ): DatasourceResult<PagedResult<SearchResult>> =
        when (val result = search(session, query)) {
            is DatasourceResult.Success -> DatasourceResult.Success(
                PagedResult(result.value.items.map { SearchResult.Media(it) }, result.value.nextPage),
            )
            is DatasourceResult.Failure -> result
        }

    /**
     * 列出当前用户在该服务器上标记为收藏的条目（ADR-0037）。
     * 返回 [SearchResult] 以统一媒体与人物：`query.favoritePeople == true` 时走人物收藏路径
     * （Emby `IncludeItemTypes=Person`，映射为 [SearchResult.Person]），否则按 `query.mediaTypes`
     * 过滤媒体收藏（映射为 [SearchResult.Media]）。
     * 默认实现返回 Unsupported，便于不支持该能力的数据源与测试桩沿用。
     */
    suspend fun favorites(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<SearchResult>> =
        DatasourceResult.Failure(DatasourceError.Unsupported("Favorites listing is not supported by this datasource."))

    suspend fun searchSuggestions(
        session: DatasourceAuthSession,
        query: SearchSuggestionQuery,
    ): DatasourceResult<List<SearchSuggestion>> =
        DatasourceResult.Failure(DatasourceError.Unsupported("Search suggestions are not supported by this datasource."))

    suspend fun searchFilterOptions(
        session: DatasourceAuthSession,
        query: SearchFilterOptionsQuery,
    ): DatasourceResult<SearchFilterOptions> =
        DatasourceResult.Failure(DatasourceError.Unsupported("Search filter options are not supported by this datasource."))

    /**
     * 解析某个条目的顶层媒体库 id（ADR-0035）。
     * 用途：剧集（Episode）自身的 parentId 是「季」而非顶层库，「继续观看」按可见性过滤时需借助祖先链
     * 找到其所属顶层库。实现应查询数据源的祖先链端点（Emby 为 `/Items/{Id}/Ancestors`），
     * 返回其中带库标识的祖先节点 id；无法解析时返回 `Success(null)`，由上层保留该条目（不误伤）。
     * 默认实现返回 `Success(null)`，便于不支持该能力的数据源与测试桩沿用。
     */
    suspend fun resolveLibraryId(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<LibraryId?> =
        DatasourceResult.Success(null)

    suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail>

    /**
     * 剧集播放启动用的轻量剧集上下文（仅包含剧名、年份、季号/季名以及集的基础信息、Primary 缩略图与观看进度），
     * 跳过章节、简介、演职员、外部链接与评分等详情页专用字段。
     * 默认实现委托给 [details] 以保持既有数据源与测试桩的源码兼容。
     */
    suspend fun playbackSeriesContext(
        session: DatasourceAuthSession,
        seriesRef: MediaRef,
    ): DatasourceResult<MediaDetail> = details(session, seriesRef)

    /**
     * 按多个媒体 id 批量读取详情。默认实现保留既有数据源兼容性；支持批量端点的数据源应覆盖它，
     * 以便本地成员关系在集级按需补取时只发一个请求。
     */
    suspend fun details(
        session: DatasourceAuthSession,
        refs: List<MediaRef>,
    ): DatasourceResult<List<MediaDetail>> {
        val details = buildList {
            refs.forEach { ref ->
                when (val result = details(session, ref)) {
                    is DatasourceResult.Success -> add(result.value)
                    is DatasourceResult.Failure -> return result
                }
            }
        }
        return DatasourceResult.Success(details)
    }

    suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail>

    suspend fun setFavorite(
        session: DatasourceAuthSession,
        ref: MediaRef,
        favorite: Boolean,
    ): DatasourceResult<Unit>

    suspend fun playback(
        session: DatasourceAuthSession,
        request: DatasourcePlaybackRequest,
    ): DatasourceResult<DatasourcePlayback>

    /**
     * 读取某条媒体的进度条悬停预览帧索引（服务端离线生成的等距采样帧）。
     *
     * 这是**只读元数据**查询：不建立播放会话、不产生 PlaySessionId、不影响同播计数。
     *
     * 返回 `Success` 且 `frames` 为空表示「该媒体没有生成预览帧」；数据源整体无此能力时返回
     * `Unsupported`。两者语义不同：上层据此区分「这条片子没有」与「这个服务器不支持」，
     * 二者最终都只表现为「不显示缩略图」，但不得互相冒充（AGENTS.md 错误处理原则）。
     * 默认实现返回 Unsupported，便于其它数据源与测试桩沿用。
     */
    suspend fun seekPreviewIndex(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<DatasourceSeekPreviewIndex> =
        DatasourceResult.Failure(
            DatasourceError.Unsupported("Seek preview thumbnails are not supported by this datasource."),
        )

    /**
     * 构造某一预览帧的图片 URL，供图片加载层按既有鉴权方式（header 携带 token）请求。
     *
     * 只做 URL 拼装、不发请求——与既有媒体图片 URL 同一口径：token 不进 URL，
     * 以免污染图片缓存 key（ADR-0030）。不支持该能力时返回 null。
     */
    fun seekPreviewImageUrl(
        session: DatasourceAuthSession,
        ref: MediaRef,
        request: DatasourceSeekPreviewImageRequest,
    ): String? = null

    fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter?
}

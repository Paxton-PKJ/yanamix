package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.emby.dto.EmbyBaseItemDto
import me.paxton.yanamix.datasource.emby.dto.EmbyItemCountsDto
import me.paxton.yanamix.datasource.emby.dto.EmbyQueryResultDto
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.datasource.emby.mapper.imageUrl
import me.paxton.yanamix.datasource.emby.mapper.toLibrarySummary
import me.paxton.yanamix.datasource.emby.mapper.toGenre
import me.paxton.yanamix.datasource.emby.mapper.toTag
import me.paxton.yanamix.datasource.emby.mapper.toMediaItem
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

internal class EmbyLibraryResource(private val runtime: EmbyDatasourceRuntime) {
    suspend fun libraries(
        session: DatasourceAuthSession,
        query: LibraryQuery,
    ): DatasourceResult<List<LibrarySummary>> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "获取媒体库列表: mediaTypes=${query.mediaTypes}",
                context = embyLogContext(LogDomain.Library, "获取媒体库列表", session),
            )
            val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.userViews(session.user.id.value),
                    queryParameters = listOf(
                        EmbyQueryParameter("IncludeExternalContent", "false"),
                        EmbyQueryParameter("EnableImages", "true"),
                        EmbyQueryParameter("EnableImageTypes", embyImageTypes),
                        EmbyQueryParameter("Fields", EmbyFields.libraryImages),
                    ),
                ),
                authContext = context,
            )
            return when (result) {
                is DatasourceResult.Success -> DatasourceResult.Success(
                    result.value.items.mapNotNull { it.toLibrarySummary(query.serverId, client::imageUrl) }.filter { library ->
                        query.mediaTypes.isEmpty() || library.supportedTypes.isEmpty() || library.supportedTypes.any { it in query.mediaTypes }
                    },
                )
                is DatasourceResult.Failure -> result
            }
        }
    }

    suspend fun collectionCounts(session: DatasourceAuthSession): DatasourceResult<MediaCollectionCounts> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "获取媒体库计数: userId=${session.user.id.value}",
                context = embyLogContext(LogDomain.Server, "获取媒体库计数", session),
            )
            return when (
                val result = client.send<EmbyItemCountsDto>(
                    request = EmbyRequest.get(
                        endpoint = EmbyEndpoint.itemCounts,
                        queryParameters = listOf(EmbyQueryParameter("UserId", session.user.id.value)),
                    ),
                    authContext = context,
                )
            ) {
                is DatasourceResult.Success -> DatasourceResult.Success(result.value.toDomain())
                is DatasourceResult.Failure -> result
            }
        }
    }

    suspend fun browse(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "浏览媒体内容: libraryId=${query.libraryId}, mediaTypes=${query.mediaTypes}",
                context = embyLogContext(LogDomain.Library, "浏览媒体内容", session),
            )
            val result = client.sendWithServerDate<EmbyQueryResultDto<EmbyBaseItemDto>>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.userItems(session.user.id.value),
                    queryParameters = query.toEmbyItemQueryParameters(),
                ),
                authContext = context,
            )
            return when (result) {
                is DatasourceResult.Success -> DatasourceResult.Success(
                    PagedResult(
                        items = result.value.value.items.mapNotNull { item ->
                            item.toMediaItem(
                                serverId = query.serverId,
                                userId = session.user.id,
                                imageUrlFactory = client::imageUrl,
                            )
                        },
                        totalRecordCount = result.value.value.totalRecordCount,
                    ),
                    serverDate = result.value.serverDate,
                )
                is DatasourceResult.Failure -> result
            }
        }
    }

    suspend fun genres(
        session: DatasourceAuthSession,
        query: GenreQuery,
    ): DatasourceResult<List<Genre>> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "获取题材列表: libraryId=${query.libraryId.value}",
                context = embyLogContext(LogDomain.Library, "获取题材列表", session),
            )
            val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.genres(),
                    queryParameters = genreQueryParameters(
                        userId = session.user.id.value,
                        libraryId = query.libraryId.value,
                    ),
                ),
                authContext = context,
            )
            return when (result) {
                is DatasourceResult.Success -> DatasourceResult.Success(
                    result.value.items.mapNotNull { item ->
                        item.toGenre(
                            serverId = query.serverId,
                            libraryId = query.libraryId,
                            imageUrlFactory = client::imageUrl,
                        )
                    },
                )
                is DatasourceResult.Failure -> result
            }
        }
    }

    suspend fun tags(
        session: DatasourceAuthSession,
        query: me.paxton.yanamix.domain.media.TagQuery,
    ): DatasourceResult<List<me.paxton.yanamix.domain.media.Tag>> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "获取标签列表: libraryId=${query.libraryId.value}",
                context = embyLogContext(LogDomain.Library, "获取标签列表", session),
            )
            val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.tags(),
                    queryParameters = genreQueryParameters(
                        userId = session.user.id.value,
                        libraryId = query.libraryId.value,
                    ),
                ),
                authContext = context,
            )
            return when (result) {
                is DatasourceResult.Success -> DatasourceResult.Success(
                    result.value.items.mapNotNull { item ->
                        item.toTag(
                            serverId = query.serverId,
                            libraryId = query.libraryId,
                            imageUrlFactory = client::imageUrl,
                        )
                    },
                )
                is DatasourceResult.Failure -> result
            }
        }
    }

    suspend fun resolveLibraryId(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<me.paxton.yanamix.domain.id.LibraryId?> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "解析媒体库ID: mediaId=${ref.mediaId.value}",
                context = embyLogContext(LogDomain.Library, "解析媒体库ID", session),
            )
            // GET /Items/{Id}/Ancestors 返回从直接父级到根的完整祖先链（BaseItemDto[]）。
            // 顶层库节点带非空 CollectionType（movies/tvshows/...），据此选出其 id 作为剧集所属顶层库。
            // 必须带 UserId：与本数据源其余所有取数调用（/Views、/Resume、/Items 等）一致按用户上下文解析。
            // 无 UserId 时 Emby 不在用户视图上下文中解析祖先链，顶层库节点的 CollectionType 不会被序列化，
            // 导致下方 firstOrNull { collectionType 非空 } 命中不到而返回 null，进而继续观看的剧集归属解析失败、
            // 隐藏媒体库后相关剧集无法被过滤（本次修复的根因）。
            val result = client.send<List<EmbyBaseItemDto>>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.itemAncestors(ref.mediaId.value),
                    queryParameters = listOf(
                        EmbyQueryParameter("UserId", session.user.id.value),
                    ),
                ),
                authContext = context,
            )
            return when (result) {
                is DatasourceResult.Success -> {
                    val libraryId = result.value
                        .firstOrNull { !it.collectionType.isNullOrBlank() && !it.id.isNullOrBlank() }
                        ?.id
                        ?.let { me.paxton.yanamix.domain.id.LibraryId(it) }
                    DatasourceResult.Success(libraryId)
                }
                is DatasourceResult.Failure -> result
            }
        }
    }

    private fun genreQueryParameters(userId: String, libraryId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("ParentId", libraryId),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("Fields", EmbyFields.libraryImages),
    )

    private fun MediaQuery.toEmbyItemQueryParameters(): List<EmbyQueryParameter> = buildList {
        libraryId?.let { add(EmbyQueryParameter("ParentId", it.value)) }
        genreId?.let { add(EmbyQueryParameter("GenreIds", it.value)) }
        // 流派显示名过滤（详情页芯片仅有名称时用）；与 GenreIds 可并存。
        genreName?.takeIf { it.isNotBlank() }?.let { add(EmbyQueryParameter("Genres", it)) }
        tagId?.let { add(EmbyQueryParameter("TagIds", it.value)) }
        val includeItemTypes = mediaTypes.toIncludeItemTypes()
        includeItemTypes?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        // recursive == null preserves the existing Emby browse behavior: derive Recursive=true from ParentId.
        recursive?.let { add(EmbyQueryParameter("Recursive", it.toString())) }
            ?: libraryId?.let { add(EmbyQueryParameter("Recursive", "true")) }
        add(EmbyQueryParameter("EnableUserData", "true"))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
        // ChildCount/RecursiveItemCount 为 Emby Fields 门控字段（不请求即返回 null）：媒体卡集数角标依赖它们。
        // Series 用 RecursiveItemCount（全季总集数），Season 用 ChildCount（该季集数）——见 EmbyMediaMapper.toMediaItem。
        // OfficialRating 门控：推荐信息行「分级」依赖 contentRating；此前 browse 未请求则恒空。
        add(EmbyQueryParameter("Fields", EmbyFields.browseAndFavorites))
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
        sort?.let { mediaSort ->
            add(EmbyQueryParameter("SortBy", mediaSort.field.toEmbySortField()))
            add(EmbyQueryParameter("SortOrder", mediaSort.direction.toEmbySortOrder()))
        }
        addTotalRecordCountParameter(this@toEmbyItemQueryParameters)
    }

    private fun me.paxton.yanamix.domain.media.MediaSortField.toEmbySortField(): String = when (this) {
        me.paxton.yanamix.domain.media.MediaSortField.Title -> "SortName"
        me.paxton.yanamix.domain.media.MediaSortField.CreatedAt -> "DateCreated"
        me.paxton.yanamix.domain.media.MediaSortField.UpdatedAt -> "DateLastContentAdded"
        me.paxton.yanamix.domain.media.MediaSortField.ReleaseDate -> "PremiereDate"
        me.paxton.yanamix.domain.media.MediaSortField.Runtime -> "Runtime"
    }

    private fun me.paxton.yanamix.domain.media.SortDirection.toEmbySortOrder(): String = when (this) {
        me.paxton.yanamix.domain.media.SortDirection.Ascending -> "Ascending"
        me.paxton.yanamix.domain.media.SortDirection.Descending -> "Descending"
    }
}

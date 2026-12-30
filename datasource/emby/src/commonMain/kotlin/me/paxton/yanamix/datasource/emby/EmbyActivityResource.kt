package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.emby.dto.EmbyBaseItemDto
import me.paxton.yanamix.datasource.emby.dto.EmbyQueryResultDto
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.EmbyUnauthorizedStrategy
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.datasource.emby.http.delete
import me.paxton.yanamix.datasource.emby.http.post
import me.paxton.yanamix.datasource.emby.mapper.imageUrl
import me.paxton.yanamix.datasource.emby.mapper.toMediaItem
import me.paxton.yanamix.datasource.emby.mapper.toInstantOrNull
import me.paxton.yanamix.datasource.emby.mapper.toPersonSearchItem
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

internal class EmbyActivityResource(private val runtime: EmbyDatasourceRuntime) {
    suspend fun lastPlayedDate(session: DatasourceAuthSession): DatasourceResult<kotlin.time.Instant?> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "获取最近播放时间: userId=${session.user.id.value}",
                context = embyLogContext(LogDomain.Server, "获取最近播放时间", session),
            )
            return when (val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.userItems(session.user.id.value),
                    queryParameters = listOf(
                        EmbyQueryParameter("Recursive", "true"),
                        // DatePlayed descending covers both completed and resumable playback. IsPlayed would
                        // exclude the latter even when it is the user's actual most recent watch activity.
                        EmbyQueryParameter("SortBy", "DatePlayed"),
                        EmbyQueryParameter("SortOrder", "Descending"),
                        EmbyQueryParameter("Limit", "1"),
                        // Emby ItemFields uses this exact enum value; "UserData" is not the field that requests
                        // UserData.LastPlayedDate in list responses.
                        EmbyQueryParameter("Fields", EmbyFields.lastPlayedDate),
                    ),
                ),
                authContext = context,
            )) {
                is DatasourceResult.Success -> DatasourceResult.Success(
                    result.value.items.firstOrNull()?.userData?.lastPlayedDate.toInstantOrNull(),
                )
                is DatasourceResult.Failure -> result
            }
        }
    }

    suspend fun watchHistory(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "获取继续观看: libraryId=${query.libraryId}, mediaTypes=${query.mediaTypes}",
                context = embyLogContext(LogDomain.Library, "获取继续观看", session),
            )
            // Membership bootstrap consumes this activity batch's Date; it must not borrow metadata's
            // clock or issue a separate probe. Ordinary callers may ignore this response metadata.
            val result = client.sendWithServerDate<EmbyQueryResultDto<EmbyBaseItemDto>>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.userResumeItems(session.user.id.value),
                    queryParameters = query.toEmbyResumeQueryParameters(),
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

    suspend fun favorites(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<SearchResult>> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "获取收藏列表: favoritePeople=${query.favoritePeople}",
                context = embyLogContext(LogDomain.Favorites, "获取收藏列表", session),
            )
            // As with resume, expose only the Date carried by this successful user-activity response.
            val result = client.sendWithServerDate<EmbyQueryResultDto<EmbyBaseItemDto>>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.userItems(session.user.id.value),
                    queryParameters = query.toEmbyFavoritesQueryParameters(),
                ),
                authContext = context,
            )
            return when (result) {
                is DatasourceResult.Success -> {
                    // 演员 tab（favoritePeople=true）返回 Type=Person 的条目，映射为 SearchResult.Person；
                    // 其余 tab 为媒体条目，映射为 SearchResult.Media。
                    val items = if (query.favoritePeople) {
                        result.value.value.items.mapNotNull { item ->
                            item.toPersonSearchItem(
                                serverId = query.serverId,
                                imageUrlFactory = client::imageUrl,
                            )
                        }.map { SearchResult.Person(it) }
                    } else {
                        result.value.value.items.mapNotNull { item ->
                            item.toMediaItem(
                                serverId = query.serverId,
                                userId = session.user.id,
                                imageUrlFactory = client::imageUrl,
                            )
                        }.map { SearchResult.Media(it) }
                    }
                    DatasourceResult.Success(
                        PagedResult(items, totalRecordCount = result.value.value.totalRecordCount),
                        serverDate = result.value.serverDate,
                    )
                }
                is DatasourceResult.Failure -> result
            }
        }
    }

    suspend fun setFavorite(
        session: DatasourceAuthSession,
        ref: MediaRef,
        favorite: Boolean,
    ): DatasourceResult<Unit> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Info,
                tag = embyLogTag,
                message = "设置收藏状态: mediaId=${ref.mediaId.value}, favorite=$favorite",
                context = embyLogContext(LogDomain.Favorites, "设置收藏状态", session),
            )
            return if (favorite) {
                client.sendUnit(
                    request = EmbyRequest.post(
                        endpoint = EmbyEndpoint.userFavoriteItem(session.user.id.value, ref.mediaId.value),
                        unauthorizedStrategy = EmbyUnauthorizedStrategy.InvalidSession,
                    ),
                    authContext = context,
                )
            } else {
                client.sendUnit(
                    request = EmbyRequest.delete(
                        endpoint = EmbyEndpoint.userFavoriteItem(session.user.id.value, ref.mediaId.value),
                        unauthorizedStrategy = EmbyUnauthorizedStrategy.InvalidSession,
                    ),
                    authContext = context,
                )
            }
        }
    }

    // /Users/{UserId}/Items?Filters=IsFavorite 收藏列表查询参数（ADR-0037）：
    // - Filters=IsFavorite 让服务端只返回当前用户收藏的条目；Recursive=true 递归全部媒体库。
    // - 演员 tab（favoritePeople=true）用 IncludeItemTypes=Person 取收藏的人物；其余 tab 用 mediaTypes 映射。
    // 字段集对齐 toEmbyItemQueryParameters，保证卡片副标题（年份/类型/剧名/季集号）与媒体库一致。
    private fun MediaQuery.toEmbyFavoritesQueryParameters(): List<EmbyQueryParameter> = buildList {
        add(EmbyQueryParameter("Filters", "IsFavorite"))
        add(EmbyQueryParameter("Recursive", "true"))
        // 库内收藏：ParentId 限定在当前媒体库（库浏览「收藏」页签）。
        libraryId?.let { add(EmbyQueryParameter("ParentId", it.value)) }
        if (favoritePeople) {
            add(EmbyQueryParameter("IncludeItemTypes", "Person"))
        } else {
            val includeItemTypes = mediaTypes.toIncludeItemTypes()
            includeItemTypes?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        }
        add(EmbyQueryParameter("EnableUserData", "true"))
        add(EmbyQueryParameter("EnableImages", "true"))
        if (favoritePeople) {
            add(EmbyQueryParameter("EnableImageTypes", embyPrimaryImageType))
            add(EmbyQueryParameter("Fields", EmbyFields.personSearch))
        } else {
            add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
            // ChildCount/RecursiveItemCount 为 Emby Fields 门控字段（不请求即不返回）：卡片集数角标依赖它们。
            // Series 用 RecursiveItemCount（全季总集数），Season 用 ChildCount（该季集数）——见 EmbyMediaMapper.toMediaItem。
            // OfficialRating 与 browse 字段集对齐，保证收藏卡片/元信息行可显示分级。
            add(EmbyQueryParameter("Fields", EmbyFields.browseAndFavorites))
        }
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
        addTotalRecordCountParameter(this@toEmbyFavoritesQueryParameters)
    }

    private fun MediaQuery.toEmbyResumeQueryParameters(): List<EmbyQueryParameter> = buildList {
        libraryId?.let { add(EmbyQueryParameter("ParentId", it.value)) }
        val includeItemTypes = mediaTypes.toIncludeItemTypes()
        includeItemTypes?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        recursive?.let { add(EmbyQueryParameter("Recursive", it.toString())) }
            ?: add(EmbyQueryParameter("Recursive", "true"))
        add(EmbyQueryParameter("EnableUserData", "true"))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
        add(EmbyQueryParameter("Fields", EmbyFields.resume))
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
        addTotalRecordCountParameter(this@toEmbyResumeQueryParameters)
    }
}

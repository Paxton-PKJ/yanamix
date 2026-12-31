package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.emby.dto.EmbyBaseItemDto
import me.paxton.yanamix.datasource.emby.dto.EmbyFilterOptionDto
import me.paxton.yanamix.datasource.emby.dto.EmbyQueryResultDto
import me.paxton.yanamix.datasource.emby.dto.EmbySearchHintDto
import me.paxton.yanamix.datasource.emby.dto.EmbySearchHintResultDto
import me.paxton.yanamix.datasource.emby.http.EmbyAuthContext
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.datasource.emby.mapper.imageUrl
import me.paxton.yanamix.datasource.emby.mapper.toMediaItem
import me.paxton.yanamix.datasource.emby.mapper.toPersonSearchItem
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

internal class EmbySearchResource(private val runtime: EmbyDatasourceRuntime) {
    suspend fun search(
        session: DatasourceAuthSession,
        query: SearchQuery,
    ): DatasourceResult<PagedResult<MediaItem>> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "搜索媒体: keyword=${query.keyword}, mediaTypes=${query.mediaTypes}",
                context = embyLogContext(LogDomain.Search, "搜索媒体", session),
            )
            val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.userItems(session.user.id.value),
                    queryParameters = query.toEmbySearchQueryParameters(),
                ),
                authContext = context,
            )
            return when (result) {
                is DatasourceResult.Success -> DatasourceResult.Success(
                    PagedResult(
                        items = result.value.items.mapNotNull { item ->
                            item.toMediaItem(
                                serverId = query.serverId,
                                userId = session.user.id,
                                imageUrlFactory = client::imageUrl,
                            )
                        },
                        totalRecordCount = result.value.totalRecordCount,
                    ),
                    serverDate = result.serverDate,
                )
                is DatasourceResult.Failure -> result
            }
        }
    }

    // 详情页判同强键路径（ADR-0042）：用源条目携带的外部 provider id 在本服务器精确查找「同一部」。
    // Emby 支持 AnyProviderIdEquals=prov.id[,prov.id...]，逗号分隔多个即 OR（命中任意一个即返回）。
    // externalIds 为空时无强键可查，返回空结果（由上层降级到弱键），不发无意义请求。
    suspend fun findByExternalIds(
        session: DatasourceAuthSession,
        externalIds: Map<me.paxton.yanamix.domain.media.ExternalIdSource, String>,
        mediaTypes: Set<MediaType>,
    ): DatasourceResult<PagedResult<MediaItem>> {
        return withEmbyAuth(session) { context ->
            val providerPairs = externalIds.toEmbyAnyProviderIdEquals()
            if (providerPairs.isEmpty()) return DatasourceResult.Success(PagedResult(emptyList()))
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "按外部ID查找媒体: externalIds=${externalIds.keys}, mediaTypes=$mediaTypes",
                context = embyLogContext(LogDomain.Search, "按外部ID查找", session),
            )
            val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.userItems(session.user.id.value),
                    queryParameters = findByExternalIdsQueryParameters(providerPairs, mediaTypes),
                ),
                authContext = context,
            )
            return when (result) {
                is DatasourceResult.Success -> DatasourceResult.Success(
                    PagedResult(
                        items = result.value.items.mapNotNull { item ->
                            item.toMediaItem(
                                serverId = session.serverId,
                                userId = session.user.id,
                                imageUrlFactory = client::imageUrl,
                            )
                        },
                    ),
                )
                is DatasourceResult.Failure -> result
            }
        }
    }

    suspend fun searchResults(
        session: DatasourceAuthSession,
        query: SearchQuery,
    ): DatasourceResult<PagedResult<SearchResult>> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "搜索内容(含人物): keyword=${query.keyword}, includePeople=${query.includePeople}",
                context = embyLogContext(LogDomain.Search, "搜索内容", session),
            )
            val hasMedia = query.mediaTypes.isNotEmpty()
            val hasPeople = query.includePeople
            return when {
                hasMedia && hasPeople -> coroutineScope {
                    val mediaDeferred = async { search(session, query.copy(includePeople = false)) }
                    val peopleDeferred = async {
                        client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                            request = EmbyRequest.get(
                                endpoint = EmbyEndpoint.persons(),
                                queryParameters = query.toEmbyPersonSearchQueryParameters(session.user.id.value),
                            ),
                            authContext = context,
                        )
                    }
                    val mediaResult = mediaDeferred.await()
                    if (mediaResult is DatasourceResult.Failure) {
                        peopleDeferred.cancel()
                        return@coroutineScope mediaResult
                    }
                    val peopleResult = peopleDeferred.await()
                    if (peopleResult is DatasourceResult.Failure) {
                        return@coroutineScope peopleResult
                    }
                    val mediaItems = (mediaResult as DatasourceResult.Success).value.items.map { SearchResult.Media(it) }
                    val personItems = (peopleResult as DatasourceResult.Success).value.items.mapNotNull { item ->
                        item.toPersonSearchItem(
                            serverId = query.serverId,
                            imageUrlFactory = client::imageUrl,
                        )
                    }.map { SearchResult.Person(it) }
                    DatasourceResult.Success(PagedResult(mediaItems + personItems))
                }
                hasMedia -> when (val mediaResult = search(session, query.copy(includePeople = false))) {
                    is DatasourceResult.Success -> DatasourceResult.Success(
                        PagedResult(mediaResult.value.items.map { SearchResult.Media(it) }),
                    )
                    is DatasourceResult.Failure -> mediaResult
                }
                hasPeople -> when (
                    val peopleResult = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                        request = EmbyRequest.get(
                            endpoint = EmbyEndpoint.persons(),
                            queryParameters = query.toEmbyPersonSearchQueryParameters(session.user.id.value),
                        ),
                        authContext = context,
                    )
                ) {
                    is DatasourceResult.Success -> DatasourceResult.Success(
                        PagedResult(
                            peopleResult.value.items.mapNotNull { item ->
                                item.toPersonSearchItem(
                                    serverId = query.serverId,
                                    imageUrlFactory = client::imageUrl,
                                )
                            }.map { SearchResult.Person(it) },
                        ),
                    )
                    is DatasourceResult.Failure -> peopleResult
                }
                else -> DatasourceResult.Success(PagedResult(emptyList()))
            }
        }
    }

    suspend fun searchSuggestions(
        session: DatasourceAuthSession,
        query: SearchSuggestionQuery,
    ): DatasourceResult<List<SearchSuggestion>> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "获取搜索建议",
                context = embyLogContext(LogDomain.Search, "获取搜索建议", session),
            )
            val result = client.send<JsonElement>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.searchHints(),
                    queryParameters = searchSuggestionQueryParameters(session.user.id.value),
                ),
                authContext = context,
            )
            return when (result) {
                is DatasourceResult.Success -> {
                    val searchHints = when (val value = result.value) {
                        is JsonArray -> decodeSearchHints {
                            embyJson.decodeFromJsonElement<List<EmbySearchHintDto>>(value)
                        }
                        is JsonObject -> decodeSearchHints {
                            embyJson.decodeFromJsonElement<EmbySearchHintResultDto>(value).searchHints
                        }
                        else -> return DatasourceResult.Failure(
                            DatasourceError.ResponseFailure("Unexpected Emby search hints response shape."),
                        )
                    }
                    when (searchHints) {
                        is DatasourceResult.Success -> {
                            val suggestions = searchHints.value
                                .mapNotNull { hint -> hint.toSearchSuggestion() }
                                .distinctBy { it.text }
                            if (suggestions.isNotEmpty()) {
                                DatasourceResult.Success(suggestions)
                            } else {
                                loadLatestSuggestionTexts(
                                    session = session,
                                    serverId = query.serverId,
                                    client = client,
                                    authContext = context,
                                )
                            }
                        }
                        is DatasourceResult.Failure -> searchHints
                    }
                }
                is DatasourceResult.Failure -> result
            }
        }
    }

    private fun decodeSearchHints(
        decode: () -> List<EmbySearchHintDto>,
    ): DatasourceResult<List<EmbySearchHintDto>> = try {
        DatasourceResult.Success(decode())
    } catch (error: SerializationException) {
        DatasourceResult.Failure(
            DatasourceError.ResponseFailure("Failed to decode Emby search hints response: ${error.message.orEmpty()}"),
        )
    }

    private suspend fun loadLatestSuggestionTexts(
        session: DatasourceAuthSession,
        serverId: ServerId,
        client: EmbyHttpClient,
        authContext: EmbyAuthContext,
    ): DatasourceResult<List<SearchSuggestion>> {
        // /Search/Hints can return [] for an empty SearchTerm. The empty search page still needs
        // server-provided text suggestions, so use the existing latest-media endpoint as the second source.
        // Emby applies its own small default when Latest omits Limit; request a documented prefetch batch
        // so the UI can lazily compose enough suggestions for larger windows without re-querying on resize.
        val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.userItems(session.user.id.value),
                queryParameters = buildList {
                    add(EmbyQueryParameter("IncludeItemTypes", "Movie,Series"))
                    add(EmbyQueryParameter("Recursive", "true"))
                    add(EmbyQueryParameter("SortBy", "DateCreated"))
                    add(EmbyQueryParameter("SortOrder", "Descending"))
                    add(EmbyQueryParameter("EnableImages", "false"))
                    add(EmbyQueryParameter("Limit", searchSuggestionLatestPrefetchLimit.toString()))
                },
            ),
            authContext = authContext,
        )
        return when (result) {
            is DatasourceResult.Success -> DatasourceResult.Success(
                result.value.items
                    .mapNotNull { item ->
                        val text = item.name?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        SearchSuggestion(
                            text = text,
                            mediaId = item.id?.takeIf { it.isNotBlank() }?.let(::MediaId),
                            libraryId = item.parentId?.takeIf { it.isNotBlank() }?.let(::LibraryId),
                        )
                    }
                    .distinctBy { it.text },
            )
            is DatasourceResult.Failure -> result
        }
    }

    private fun EmbySearchHintDto.toSearchSuggestion(): SearchSuggestion? {
        val text = matchedTerm?.trim()?.takeIf { it.isNotBlank() }
            ?: name?.trim()?.takeIf { it.isNotBlank() }
            ?: return null
        val mediaIdValue = itemId?.takeIf { it.isNotBlank() } ?: id?.takeIf { it.isNotBlank() }
        return SearchSuggestion(
            text = text,
            mediaId = mediaIdValue?.let(::MediaId),
            libraryId = parentId?.takeIf { it.isNotBlank() }?.let(::LibraryId),
        )
    }

    suspend fun searchFilterOptions(
        session: DatasourceAuthSession,
        query: SearchFilterOptionsQuery,
    ): DatasourceResult<SearchFilterOptions> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            runtime.logger?.log(
                LogLevel.Debug,
                tag = embyLogTag,
                message = "获取搜索筛选选项",
                context = embyLogContext(LogDomain.Search, "获取搜索筛选选项", session),
            )
            val mediaParameters = searchFilterOptionsMediaQueryParameters(session.user.id.value)

            return coroutineScope {
                val genresDeferred = async { client.loadFilterOptions(EmbyEndpoint.genres(), mediaParameters, context) }
                val tagsDeferred = async { client.loadFilterOptions(EmbyEndpoint.tags(), mediaParameters, context) }
                val yearsDeferred = async { client.loadFilterOptions(EmbyEndpoint.years(), mediaParameters, context) }
                val officialRatingsDeferred = async {
                    client.loadFilterOptions(EmbyEndpoint.officialRatings(), mediaParameters, context)
                }

                val genresResult = genresDeferred.await()
                if (genresResult is DatasourceResult.Failure) {
                    tagsDeferred.cancel()
                    yearsDeferred.cancel()
                    officialRatingsDeferred.cancel()
                    return@coroutineScope genresResult
                }
                val tagsResult = tagsDeferred.await()
                if (tagsResult is DatasourceResult.Failure) {
                    yearsDeferred.cancel()
                    officialRatingsDeferred.cancel()
                    return@coroutineScope tagsResult
                }
                val yearsResult = yearsDeferred.await()
                if (yearsResult is DatasourceResult.Failure) {
                    officialRatingsDeferred.cancel()
                    return@coroutineScope yearsResult
                }
                val officialRatingsResult = officialRatingsDeferred.await()
                if (officialRatingsResult is DatasourceResult.Failure) {
                    return@coroutineScope officialRatingsResult
                }

                val genres = (genresResult as DatasourceResult.Success).value
                    .mapNotNull { it.name?.trim()?.takeIf { name -> name.isNotBlank() } }
                    .distinct()
                    .sorted()
                val tags = (tagsResult as DatasourceResult.Success).value
                    .mapNotNull { it.name?.trim()?.takeIf { name -> name.isNotBlank() } }
                    .distinct()
                    .sorted()
                val years = (yearsResult as DatasourceResult.Success).value
                    .mapNotNull { it.toProductionYearOrNull() }
                    .distinct()
                    .sortedDescending()
                val officialRatings = (officialRatingsResult as DatasourceResult.Success).value
                    .mapNotNull { it.name?.trim()?.takeIf { rating -> rating.isNotBlank() } }
                    .distinct()
                    .sorted()

                DatasourceResult.Success(
                    SearchFilterOptions(
                        genres = genres,
                        tags = tags,
                        years = years,
                        officialRatings = officialRatings,
                    ),
                )
            }
        }
    }

    private fun SearchQuery.toEmbyPersonSearchQueryParameters(userId: String): List<EmbyQueryParameter> = buildList {
        add(EmbyQueryParameter("SearchTerm", keyword))
        add(EmbyQueryParameter("UserId", userId))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", embyPrimaryImageType))
        add(EmbyQueryParameter("Fields", EmbyFields.personSearch))
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
    }

    private fun searchSuggestionQueryParameters(userId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("SearchTerm", ""),
        EmbyQueryParameter("UserId", userId),
    )

    private fun searchFilterOptionsMediaQueryParameters(userId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("Recursive", "true"),
        EmbyQueryParameter("IncludeItemTypes", "Movie,Series"),
    )

    private suspend fun EmbyHttpClient.loadFilterOptions(
        endpoint: EmbyEndpoint,
        queryParameters: List<EmbyQueryParameter>,
        authContext: EmbyAuthContext,
    ): DatasourceResult<List<EmbyFilterOptionDto>> {
        val loaded = mutableListOf<EmbyFilterOptionDto>()
        var totalRecordCount: Int? = null
        while (totalRecordCount == null || loaded.size < totalRecordCount) {
            val pageParameters = if (loaded.isEmpty()) {
                queryParameters
            } else {
                queryParameters + EmbyQueryParameter("StartIndex", loaded.size.toString())
            }
            val result = loadFilterOptionPage(endpoint, pageParameters, authContext)
            when (result) {
                is DatasourceResult.Success -> {
                    if (totalRecordCount == null) {
                        totalRecordCount = result.value.totalRecordCount
                    }
                    if (result.value.items.isEmpty()) {
                        val expectedTotal = totalRecordCount
                        if (expectedTotal != null && loaded.size < expectedTotal) {
                            return DatasourceResult.Failure(
                                DatasourceError.ResponseFailure(
                                    "Emby filter option pagination stopped before TotalRecordCount was reached.",
                                ),
                            )
                        }
                        break
                    }
                    loaded += result.value.items
                }
                is DatasourceResult.Failure -> return result
            }
        }
        return DatasourceResult.Success(loaded)
    }

    private suspend fun EmbyHttpClient.loadFilterOptionPage(
        endpoint: EmbyEndpoint,
        queryParameters: List<EmbyQueryParameter>,
        authContext: EmbyAuthContext,
    ): DatasourceResult<EmbyQueryResultDto<EmbyFilterOptionDto>> {
        val result = send<EmbyQueryResultDto<EmbyFilterOptionDto>>(
            request = EmbyRequest.get(
                endpoint = endpoint,
                queryParameters = queryParameters,
            ),
            authContext = authContext,
        )
        return when (result) {
            is DatasourceResult.Success -> result
            is DatasourceResult.Failure -> result
        }
    }

    private fun EmbyFilterOptionDto.toProductionYearOrNull(): Int? {
        // Emby /Years is a production-year option endpoint. Values such as "1" have been observed
        // in compatible responses but cannot represent a real production year in the UI filter.
        val value = name?.trim()?.takeIf { it.matches(productionYearOptionRegex) } ?: return null
        return value.toIntOrNull()
    }

    private fun SearchQuery.toEmbySearchQueryParameters(): List<EmbyQueryParameter> = buildList {
        add(EmbyQueryParameter("SearchTerm", keyword))
        add(EmbyQueryParameter("Recursive", "true"))
        libraryId?.let { add(EmbyQueryParameter("ParentId", it.value)) }
        mediaTypes.toIncludeItemTypes()?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        add(EmbyQueryParameter("EnableUserData", "true"))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
        // ChildCount/RecursiveItemCount 为 Emby Fields 门控字段（不请求即返回 null）：卡片集数角标依赖它们。
        // Series 取 RecursiveItemCount（全季总集数），Season 取 ChildCount（本季集数），见 EmbyMediaMapper.toMediaItem。
        add(EmbyQueryParameter("Fields", EmbyFields.searchAndExternalIds))
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
    }

    // 把 domain 外部 id（TMDB/TVDB/IMDb）转成 Emby AnyProviderIdEquals 的 "provider.id" 片段（ADR-0042）。
    // Emby provider 键名大小写不敏感，此处用小写与 EmbyMediaMapper.toExternalIds 的解析方向对称。
    // OTHER 无法映射到具体 Emby provider 名，跳过（该来源走弱键判同）。
    private fun Map<me.paxton.yanamix.domain.media.ExternalIdSource, String>.toEmbyAnyProviderIdEquals(): List<String> =
        mapNotNull { (source, value) ->
            val cleanValue = value.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val providerKey = when (source) {
                me.paxton.yanamix.domain.media.ExternalIdSource.TMDB -> "tmdb"
                me.paxton.yanamix.domain.media.ExternalIdSource.TVDB -> "tvdb"
                me.paxton.yanamix.domain.media.ExternalIdSource.IMDB -> "imdb"
                me.paxton.yanamix.domain.media.ExternalIdSource.OTHER -> return@mapNotNull null
            }
            "$providerKey.$cleanValue"
        }

    // 强键判同查询参数（ADR-0042）：AnyProviderIdEquals 逗号分隔多个即 OR。Recursive=true 跨库查找。
    // 字段集对齐搜索/浏览，保证判同卡片副标题（年份/类型/剧名/集数角标）与其他页一致。
    private fun findByExternalIdsQueryParameters(
        providerPairs: List<String>,
        mediaTypes: Set<MediaType>,
    ): List<EmbyQueryParameter> = buildList {
        add(EmbyQueryParameter("AnyProviderIdEquals", providerPairs.joinToString(",")))
        add(EmbyQueryParameter("Recursive", "true"))
        mediaTypes.toIncludeItemTypes()?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        add(EmbyQueryParameter("EnableUserData", "true"))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
        add(EmbyQueryParameter("Fields", EmbyFields.searchAndExternalIds))
    }
}

private val productionYearOptionRegex = Regex("\\d{4}")

// The empty search page needs more than Emby's omitted-Limit Latest default to fill desktop grids.
// This is a request prefetch size, not a result truncation after the server responds.
private const val searchSuggestionLatestPrefetchLimit = 100

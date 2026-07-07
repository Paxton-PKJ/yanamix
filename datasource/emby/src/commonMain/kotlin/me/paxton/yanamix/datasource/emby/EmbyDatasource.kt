package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.dto.EmbyAuthenticateByNameRequestDto
import me.paxton.yanamix.datasource.emby.dto.EmbyAuthenticationResultDto
import me.paxton.yanamix.datasource.emby.dto.EmbyBaseItemDto
import me.paxton.yanamix.datasource.emby.dto.EmbyFilterOptionDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackInfoRequestDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackInfoResponseDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPublicSystemInfoDto
import me.paxton.yanamix.datasource.emby.dto.EmbyQueryResultDto
import me.paxton.yanamix.datasource.emby.dto.EmbySearchHintDto
import me.paxton.yanamix.datasource.emby.dto.EmbySearchHintResultDto
import me.paxton.yanamix.datasource.emby.dto.EmbySystemInfoDto
import me.paxton.yanamix.datasource.emby.http.EmbyAuthContext
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.EmbyUnauthorizedStrategy
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.datasource.emby.http.delete
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.datasource.emby.http.post
import me.paxton.yanamix.datasource.emby.mapper.chapterImageUrl
import me.paxton.yanamix.datasource.emby.mapper.imageUrl
import me.paxton.yanamix.datasource.emby.mapper.toLibrarySummary
import me.paxton.yanamix.datasource.emby.mapper.toEpisodeSummary
import me.paxton.yanamix.datasource.emby.mapper.toDatasourcePlayback
import me.paxton.yanamix.datasource.emby.mapper.toEmbyDeviceProfile
import me.paxton.yanamix.datasource.emby.mapper.toGenre
import me.paxton.yanamix.datasource.emby.mapper.toMediaDetail
import me.paxton.yanamix.datasource.emby.mapper.toMediaItem
import me.paxton.yanamix.datasource.emby.mapper.toPersonDetail
import me.paxton.yanamix.datasource.emby.mapper.toPersonSearchItem
import me.paxton.yanamix.datasource.emby.mapper.toSeasonSummary
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.datasource.api.PlaybackCapability
import me.paxton.yanamix.datasource.api.DatasourcePlaybackProfile
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PageRequest
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

internal class EmbyDatasource(
    private val clientProfile: EmbyClientProfile = EmbyClientProfile(
        deviceId = "yanamix-device",
        version = "0.1.0",
    ),
    private val logger: AppLogger? = null,
    private val clientFactory: (String, EmbyClientProfile, AppLogger?) -> EmbyHttpClient = { baseUrl, profile, appLogger ->
        EmbyHttpClient(
            rawBaseUrl = baseUrl,
            clientProfile = profile,
            ktorClient = EmbyHttpClient.createDefaultKtorClient(appLogger),
        )
    },
) : MediaDatasource {
    override val identity: DatasourceIdentity = DatasourceIdentity(
        id = DatasourceId("emby"),
        kind = DatasourceKind.MediaServer,
        displayName = "Emby",
    )

    override val capabilities: DatasourceCapabilities = DatasourceCapabilities(
        supportsConnectionTest = true,
        supportsSessionRestore = true,
        supportsSearch = true,
        supportsPlayback = PlaybackCapability.DirectStreamAndTranscoding,
        supportsPlaybackReporting = true,
    )

    override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> {
        val client = clientFactory(request.serverUrl, clientProfile, logger)
        return when (val result = client.send<EmbyPublicSystemInfoDto>(EmbyRequest.get(EmbyEndpoint.publicSystemInfo))) {
            is DatasourceResult.Success -> DatasourceResult.Success(Unit)
            is DatasourceResult.Failure -> when (result.error) {
                is DatasourceError.InvalidSession,
                is DatasourceError.AuthenticationFailed -> DatasourceResult.Failure(
                    DatasourceError.AuthenticationFailed(
                        "Emby server responded but requires authentication for public system info.",
                    ),
                )
                else -> result
            }
        }
    }

    override suspend fun resolveServerName(
        request: me.paxton.yanamix.datasource.api.DatasourceServerNameRequest,
    ): DatasourceResult<String?> {
        val client = clientFactory(request.serverUrl, clientProfile, logger)
        // 先尝试无鉴权的公共系统信息端点。部分 Emby 部署对 /System/Info/Public 仍要求鉴权，
        // 因此这里只把它当作“可能可用”的来源，失败或缺名都继续走鉴权端点。
        val publicName = when (
            val publicResult = client.send<EmbyPublicSystemInfoDto>(EmbyRequest.get(EmbyEndpoint.publicSystemInfo))
        ) {
            is DatasourceResult.Success -> publicResult.value.serverName?.trim()?.takeIf { it.isNotBlank() }
            is DatasourceResult.Failure -> null
        }
        if (publicName != null) {
            return DatasourceResult.Success(publicName)
        }

        val token = request.accessToken?.takeIf { it.isNotBlank() }
            ?: return DatasourceResult.Success(null)
        val userId = request.userId
            ?: return DatasourceResult.Success(null)
        // 带鉴权访问 /System/Info 获取 ServerName。
        val authedName = when (
            val systemResult = client.send<EmbySystemInfoDto>(
                request = EmbyRequest.get(EmbyEndpoint.systemInfo),
                authContext = EmbyAuthContext(userId = userId, accessToken = token),
            )
        ) {
            is DatasourceResult.Success -> systemResult.value.serverName?.trim()?.takeIf { it.isNotBlank() }
            is DatasourceResult.Failure -> null
        }
        return DatasourceResult.Success(authedName)
    }

    override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
        val client = clientFactory(request.serverUrl, clientProfile, logger)
        val result = client.send<EmbyAuthenticateByNameRequestDto, EmbyAuthenticationResultDto>(
            request = EmbyRequest.post(
                endpoint = EmbyEndpoint.authenticateByName,
                unauthorizedStrategy = EmbyUnauthorizedStrategy.AuthenticationFailed,
            ),
            body = EmbyAuthenticateByNameRequestDto(
                username = request.username,
                password = request.password,
            ),
        )
        return when (result) {
            is DatasourceResult.Success -> result.value.toSession(request.serverId, request.serverUrl)
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> {
        val token = session.accessToken
            ?: return DatasourceResult.Failure(DatasourceError.InvalidSession("Missing Emby access token."))
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        val result = client.send<EmbySystemInfoDto>(
            request = EmbyRequest.get(EmbyEndpoint.systemInfo),
            authContext = EmbyAuthContext(
                userId = session.user.id,
                accessToken = token,
            ),
        )
        return when (result) {
            is DatasourceResult.Success -> DatasourceResult.Success(session.copy(authState = DatasourceAuthState.Authenticated))
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> {
        val token = session.accessToken
            ?: return DatasourceResult.Success(Unit)
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        return client.sendUnit(
            request = EmbyRequest.post(EmbyEndpoint.sessionsLogout),
            authContext = EmbyAuthContext(
                userId = session.user.id,
                accessToken = token,
            ),
        )
    }

    override suspend fun libraries(
        session: DatasourceAuthSession,
        query: LibraryQuery,
    ): DatasourceResult<List<LibrarySummary>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.userViews(session.user.id.value),
                queryParameters = listOf(
                    EmbyQueryParameter("IncludeExternalContent", "false"),
                    EmbyQueryParameter("EnableImages", "true"),
                    EmbyQueryParameter("EnableImageTypes", embyImageTypes),
                    EmbyQueryParameter("Fields", "PrimaryImageAspectRatio,ImageTags"),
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

    // 推荐页数据源（ADR-0036）：主路径走 Emby 个性化推荐端点 /Users/{UserId}/Suggestions，
    // 该端点依据用户观看历史返回「因为你看了…/相似/最新」等个性化条目，且一步即返回完整字段。
    // 仅当 Suggestions「成功但为空」（典型：新用户、无观看历史）时，回退到旧的 /Items/Latest
    // 两步流程（最新入库）。回退触发条件严格限定为「成功且空」——依据用户明确需求：个性化推荐
    // 为空时以最新入库兜底，保证首页推荐区不空白。Suggestions 请求失败（网络/鉴权/状态码异常）
    // 直接返回失败，不吞异常、不静默降级，以显式暴露问题（AGENTS.md 错误处理原则）。
    override suspend fun latest(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        // 主路径：/Users/{UserId}/Suggestions 一步返回完整元数据（该端点支持 Fields，
        // 不同于只返回裸 ID 数组的 /Items/Latest）。
        val suggestionsResult = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.userSuggestions(session.user.id.value),
                queryParameters = query.toEmbySuggestionsQueryParameters(),
            ),
            authContext = context,
        )
        val rawSuggestions = when (suggestionsResult) {
            is DatasourceResult.Success -> suggestionsResult.value.items
            is DatasourceResult.Failure -> {
                // 诊断：Suggestions 请求失败时记录错误，便于在真实服务器上区分「失败」与「成功但空」。
                logger?.log(
                    LogLevel.Warning,
                    tag = embyLogTag,
                    message = "latest(): Suggestions 请求失败，直接返回失败，不回退。error=${suggestionsResult.error}",
                )
                return suggestionsResult
            }
        }
        val rawSuggestionCount = rawSuggestions.size
        val mappedSuggestions = rawSuggestions.mapNotNull { dto ->
            dto.toMediaItem(
                serverId = query.serverId,
                userId = session.user.id,
                imageUrlFactory = client::imageUrl,
            )
        }
        // 客户端按调用方请求的 mediaTypes 收敛推荐结果。
        // 依据（AGENTS.md 允许新增限制的第 2、3 条）：
        //   1) 调用方（推荐页 LibraryStateHolder）已在 query.mediaTypes 明确要求 Movie/Series，
        //      Suggestions 请求也带了 IncludeItemTypes=Movie,Series&Recursive=true。此过滤只是兑现
        //      调用方早已传入的类型契约，不是无依据的新限制。
        //   2) ADR-0025 实跑结论：Emby 条目端点的 IncludeItemTypes 运行时不可靠——部分服务器
        //      （实测 emby.bangumi.ca）即便带 IncludeItemTypes&Recursive=true，Suggestions 仍返回
        //      库视图文件夹/合集等非请求类型，经 toMediaItem 映射为 Folder/Collection/Unknown 后
        //      成为推荐轮播里「打不开详情页」的奇怪条目。团队对该平台限制的既定处理方式就是客户端处理。
        //   3) 与 browse 查询构造器（本文件 latest 上方 library 分支）已有的
        //      `query.mediaTypes.isEmpty() || ...` 客户端过滤约定一致，是沿用现有约定。
        // 该过滤不截断合法内容：剔除的恰是 Movie/Series 之外、本就不该出现在推荐区的条目；
        // mediaTypes 为空时不过滤，保持原有成功路径不变。
        val suggestions = mappedSuggestions.filter {
            query.mediaTypes.isEmpty() || it.type in query.mediaTypes
        }
        if (suggestions.isNotEmpty()) {
            // 可观测：raw=端点原始条数，mapped=映射成功条数，kept=类型收敛后保留条数。
            // 当 kept<mapped 时即说明端点返回了非请求类型（印证 ADR-0025），便于在真实服务器上排查。
            logger?.log(
                LogLevel.Info,
                tag = embyLogTag,
                message = "latest(): 命中个性化推荐 Suggestions。raw=$rawSuggestionCount mapped=${mappedSuggestions.size} kept=${suggestions.size}",
            )
            return DatasourceResult.Success(PagedResult(items = suggestions))
        }
        // 回退：个性化推荐为空（新用户/无观看历史）时，用最新入库兜底。
        logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "latest(): Suggestions 成功但可用条目为空（raw=$rawSuggestionCount），回退到 /Items/Latest 最新入库。",
        )
        return latestByRecentlyAdded(session = session, query = query, client = client, context = context)
    }

    // 最新入库两步流程（推荐端点为空时的回退路径，ADR-0036）：
    //   Step 1: /Items/Latest 快速拿 ID 列表（字段不全）；
    //   Step 2: /Items?Ids=... 按 ID 拉完整元数据。
    private suspend fun latestByRecentlyAdded(
        session: DatasourceAuthSession,
        query: MediaQuery,
        client: EmbyHttpClient,
        context: EmbyAuthContext,
    ): DatasourceResult<PagedResult<MediaItem>> {
        val idsResult = client.send<List<EmbyBaseItemDto>>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.userLatestItems(session.user.id.value),
                queryParameters = query.toEmbyLatestIdsQueryParameters(),
            ),
            authContext = context,
        )
        val ids = when (idsResult) {
            is DatasourceResult.Success -> idsResult.value.mapNotNull { it.id?.takeIf(String::isNotBlank) }
            is DatasourceResult.Failure -> return idsResult
        }
        if (ids.isEmpty()) return DatasourceResult.Success(PagedResult(items = emptyList()))
        val detailResult = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.userItems(session.user.id.value),
                queryParameters = latestDetailQueryParameters(ids),
            ),
            authContext = context,
        )
        return when (detailResult) {
            is DatasourceResult.Success -> {
                val itemsById = detailResult.value.items.associateBy { it.id }
                DatasourceResult.Success(
                    PagedResult(
                        // 与主路径 Suggestions 一致，按 query.mediaTypes 客户端收敛（依据同上：ADR-0025
                        // Emby IncludeItemTypes 运行时不可靠）。mediaTypes 为空时不过滤。
                        items = ids.mapNotNull { id ->
                            itemsById[id]?.toMediaItem(
                                serverId = query.serverId,
                                userId = session.user.id,
                                imageUrlFactory = client::imageUrl,
                            )
                        }.filter { query.mediaTypes.isEmpty() || it.type in query.mediaTypes },
                    ),
                )
            }
            is DatasourceResult.Failure -> detailResult
        }
    }

    override suspend fun watchHistory(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.userResumeItems(session.user.id.value),
                queryParameters = query.toEmbyResumeQueryParameters(),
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
                ),
            )
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun browse(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.userItems(session.user.id.value),
                queryParameters = query.toEmbyItemQueryParameters(),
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
                ),
            )
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun genres(
        session: DatasourceAuthSession,
        query: GenreQuery,
    ): DatasourceResult<List<Genre>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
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

    override suspend fun search(
        session: DatasourceAuthSession,
        query: SearchQuery,
    ): DatasourceResult<PagedResult<MediaItem>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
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
                ),
            )
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun searchResults(
        session: DatasourceAuthSession,
        query: SearchQuery,
    ): DatasourceResult<PagedResult<SearchResult>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        val results = mutableListOf<SearchResult>()
        if (query.mediaTypes.isNotEmpty()) {
            when (val mediaResult = search(session, query.copy(includePeople = false))) {
                is DatasourceResult.Success -> results += mediaResult.value.items.map { SearchResult.Media(it) }
                is DatasourceResult.Failure -> return mediaResult
            }
        }
        if (query.includePeople) {
            val peopleResult = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.persons(),
                    queryParameters = query.toEmbyPersonSearchQueryParameters(session.user.id.value),
                ),
                authContext = context,
            )
            when (peopleResult) {
                is DatasourceResult.Success -> {
                    results += peopleResult.value.items.mapNotNull { item ->
                        item.toPersonSearchItem(
                            serverId = query.serverId,
                            imageUrlFactory = client::imageUrl,
                        )
                    }.map { SearchResult.Person(it) }
                }
                is DatasourceResult.Failure -> return peopleResult
            }
        }
        return DatasourceResult.Success(PagedResult(results))
    }

    override suspend fun favorites(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<SearchResult>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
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
                    result.value.items.mapNotNull { item ->
                        item.toPersonSearchItem(
                            serverId = query.serverId,
                            imageUrlFactory = client::imageUrl,
                        )
                    }.map { SearchResult.Person(it) }
                } else {
                    result.value.items.mapNotNull { item ->
                        item.toMediaItem(
                            serverId = query.serverId,
                            userId = session.user.id,
                            imageUrlFactory = client::imageUrl,
                        )
                    }.map { SearchResult.Media(it) }
                }
                DatasourceResult.Success(PagedResult(items))
            }
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun searchSuggestions(
        session: DatasourceAuthSession,
        query: SearchSuggestionQuery,
    ): DatasourceResult<List<String>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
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
                            .mapNotNull { hint ->
                                hint.matchedTerm?.trim()?.takeIf { it.isNotBlank() }
                                    ?: hint.name?.trim()?.takeIf { it.isNotBlank() }
                            }
                            .distinct()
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
    ): DatasourceResult<List<String>> {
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
                    .mapNotNull { item -> item.name?.trim()?.takeIf { it.isNotBlank() } }
                    .distinct(),
            )
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun searchFilterOptions(
        session: DatasourceAuthSession,
        query: SearchFilterOptionsQuery,
    ): DatasourceResult<SearchFilterOptions> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        val mediaParameters = searchFilterOptionsMediaQueryParameters(session.user.id.value)

        val genres = when (val result = client.loadFilterOptions(EmbyEndpoint.genres(), mediaParameters, context)) {
            is DatasourceResult.Success -> result.value.mapNotNull { it.name?.trim()?.takeIf { name -> name.isNotBlank() } }.distinct().sorted()
            is DatasourceResult.Failure -> return result
        }
        val tags = when (val result = client.loadFilterOptions(EmbyEndpoint.tags(), mediaParameters, context)) {
            is DatasourceResult.Success -> result.value.mapNotNull { it.name?.trim()?.takeIf { name -> name.isNotBlank() } }.distinct().sorted()
            is DatasourceResult.Failure -> return result
        }
        val years = when (val result = client.loadFilterOptions(EmbyEndpoint.years(), mediaParameters, context)) {
            is DatasourceResult.Success -> result.value.mapNotNull { it.toProductionYearOrNull() }.distinct().sortedDescending()
            is DatasourceResult.Failure -> return result
        }
        val officialRatings = when (val result = client.loadFilterOptions(EmbyEndpoint.officialRatings(), mediaParameters, context)) {
            is DatasourceResult.Success -> result.value.mapNotNull { it.name?.trim()?.takeIf { rating -> rating.isNotBlank() } }.distinct().sorted()
            is DatasourceResult.Failure -> return result
        }
        return DatasourceResult.Success(
            SearchFilterOptions(
                genres = genres,
                tags = tags,
                years = years,
                officialRatings = officialRatings,
            ),
        )
    }

    override suspend fun resolveLibraryId(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<me.paxton.yanamix.domain.id.LibraryId?> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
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

    override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> =
        loadDetails(session, ref)

    override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> =
        loadPersonDetails(session, ref)

    override suspend fun setFavorite(
        session: DatasourceAuthSession,
        ref: MediaRef,
        favorite: Boolean,
    ): DatasourceResult<Unit> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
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

    override suspend fun playback(
        session: DatasourceAuthSession,
        request: DatasourcePlaybackRequest,
    ): DatasourceResult<DatasourcePlayback> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        val ref = request.ref
        val playbackInfoQueryParameters = playbackInfoQueryParameters(session.user.id.value)
        logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = request.profile.playbackInfoRequestSummary(ref.mediaId.value),
        )
        val result = client.send<EmbyPlaybackInfoRequestDto, EmbyPlaybackInfoResponseDto>(
            request = EmbyRequest.post(
                endpoint = EmbyEndpoint.itemPlaybackInfo(ref.mediaId.value),
                queryParameters = playbackInfoQueryParameters,
            ),
            body = EmbyPlaybackInfoRequestDto(
                id = ref.mediaId.value,
                userId = session.user.id.value,
                maxStreamingBitrate = playbackInfoMaxStreamingBitrate,
                deviceProfile = request.profile.toEmbyDeviceProfile(),
                subtitleStreamIndex = disableServerSideSubtitleSelection,
                enableDirectPlay = true,
                enableDirectStream = true,
                enableTranscoding = true,
                // Emby/Jellyfin expose this PlaybackInfo switch for transcode negotiation.
                // Yanamix keeps server transcoding available for video/audio, but subtitles must stay outside burn-in.
                alwaysBurnInSubtitleWhenTranscoding = false,
            ),
            authContext = context,
        )
        return when (result) {
            is DatasourceResult.Success -> {
                logger?.log(
                    LogLevel.Info,
                    tag = embyLogTag,
                    message = result.value.playbackInfoResponseSummary(),
                )
                result.value.toDatasourcePlayback(
                    ref = ref,
                    resolveUrl = client::resolveUrl,
                )
            }
            is DatasourceResult.Failure -> result
        }
    }

    override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter = EmbyPlaybackReporter(
        session = session,
        client = clientFactory(session.serverUrl, clientProfile, logger),
    )

    private suspend fun loadDetails(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<MediaDetail> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        val detailResult = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.userItems(session.user.id.value),
                queryParameters = detailQueryParameters(ref.mediaId.value),
            ),
            authContext = context,
        )
        return when (detailResult) {
            is DatasourceResult.Failure -> detailResult
            is DatasourceResult.Success -> {
                val detailItem = detailResult.value.items.firstOrNull()
                    ?: return DatasourceResult.Failure(
                        DatasourceError.ResponseFailure("Emby detail response is missing item id."),
                    )
                val isSeries = detailItem.type == "Series"
                val seasons = if (isSeries) {
                    when (val seasonsResult = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                        request = EmbyRequest.get(
                            endpoint = EmbyEndpoint.seasons(ref.mediaId.value),
                            queryParameters = seriesChildQueryParameters(session.user.id.value, "Season"),
                        ),
                        authContext = context,
                    )) {
                        is DatasourceResult.Success -> seasonsResult.value.items.mapNotNull {
                            it.toSeasonSummary(client::imageUrl)
                        }
                        is DatasourceResult.Failure -> return seasonsResult
                    }
                } else {
                    emptyList()
                }
                val episodes = if (isSeries) {
                    when (val episodesResult = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                        request = EmbyRequest.get(
                            endpoint = EmbyEndpoint.episodes(ref.mediaId.value),
                            queryParameters = seriesChildQueryParameters(session.user.id.value, "Episode"),
                        ),
                        authContext = context,
                    )) {
                        is DatasourceResult.Success -> episodesResult.value.items.mapNotNull {
                            it.toEpisodeSummary(ref.serverId, session.user.id, client::imageUrl, client::chapterImageUrl)
                        }
                        is DatasourceResult.Failure -> return episodesResult
                    }
                } else {
                    emptyList()
                }
                detailItem.toMediaDetail(
                    serverId = ref.serverId,
                    userId = session.user.id,
                    imageUrlFactory = client::imageUrl,
                    chapterImageUrlFactory = client::chapterImageUrl,
                    seasons = seasons.withEpisodeCounts(episodes),
                    episodes = episodes,
                )?.let { DatasourceResult.Success(it) }
                    ?: DatasourceResult.Failure(DatasourceError.ResponseFailure("Emby detail response is missing item id."))
            }
        }
    }

    private suspend fun loadPersonDetails(
        session: DatasourceAuthSession,
        ref: PersonRef,
    ): DatasourceResult<PersonDetail> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        // 人物详情：GET /Persons/{Name}?UserId=...，按返回的 BaseItemDto 映射 Overview / ProviderIds / ImageTags。
        val personResult = client.send<EmbyBaseItemDto>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.person(ref.name),
                queryParameters = personQueryParameters(session.user.id.value),
            ),
            authContext = context,
        )
        val personItem = when (personResult) {
            is DatasourceResult.Success -> personResult.value
            is DatasourceResult.Failure -> return personResult
        }
        // 参演作品：GET /Users/{UserId}/Items?Recursive=true&PersonIds={personId}&IncludeItemTypes=Movie,Series。
        val worksResult = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.userItems(session.user.id.value),
                queryParameters = personWorksQueryParameters(ref.personId.value),
            ),
            authContext = context,
        )
        val works = when (worksResult) {
            is DatasourceResult.Success -> worksResult.value.items.mapNotNull { item ->
                item.toMediaItem(
                    serverId = ref.serverId,
                    userId = session.user.id,
                    imageUrlFactory = client::imageUrl,
                )
            }
            is DatasourceResult.Failure -> return worksResult
        }
        // 按 Emby 返回顺序拆分电影 / 剧集，不在客户端重排，不设上限或静默截断。
        return DatasourceResult.Success(
            personItem.toPersonDetail(
                ref = ref,
                imageUrlFactory = client::imageUrl,
                movies = works.filter { it.type == me.paxton.yanamix.domain.media.MediaType.Movie },
                series = works.filter { it.type == me.paxton.yanamix.domain.media.MediaType.Series },
            ),
        )
    }

    private fun List<SeasonSummary>.withEpisodeCounts(episodes: List<EpisodeSummary>): List<SeasonSummary> = map { season ->
        if (season.episodeCount != null) return@map season
        val seasonNumber = season.seasonNumber ?: return@map season
        season.copy(episodeCount = episodes.count { episode -> episode.seasonNumber == seasonNumber })
    }

    private fun authContext(session: DatasourceAuthSession): EmbyAuthContext? {
        val token = session.accessToken ?: return null
        return EmbyAuthContext(
            userId = session.user.id,
            accessToken = token,
        )
    }

    private fun <T> missingTokenFailure(): DatasourceResult<T> =
        DatasourceResult.Failure(DatasourceError.InvalidSession("Missing Emby access token."))

    private fun playbackInfoQueryParameters(userId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("MaxStreamingBitrate", playbackInfoMaxStreamingBitrate.toString()),
        EmbyQueryParameter("SubtitleStreamIndex", disableServerSideSubtitleSelection.toString()),
        EmbyQueryParameter("EnableDirectPlay", "true"),
        EmbyQueryParameter("EnableDirectStream", "true"),
        EmbyQueryParameter("EnableTranscoding", "true"),
        EmbyQueryParameter("AlwaysBurnInSubtitleWhenTranscoding", "false"),
    )

    private fun detailQueryParameters(mediaId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("Ids", mediaId),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyImageTypes),
        // ParentLogoImageTag pulls the series logo onto episode details so the player overlay can show
        // the series logo during episode playback (episodes have no own Logo).
        EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,People,DateCreated,ExternalUrls,Chapters,ParentLogoImageTag"),
    )

    private fun personQueryParameters(userId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("Fields", "Overview,ProviderIds,ImageTags"),
    )

    // 参演作品：递归查询该人物参与的 Movie / Series，携带卡片所需 UserData / 图片 / 字段。
    private fun personWorksQueryParameters(personId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("Recursive", "true"),
        EmbyQueryParameter("PersonIds", personId),
        EmbyQueryParameter("IncludeItemTypes", "Movie,Series"),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyImageTypes),
        EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags"),
    )

    private fun genreQueryParameters(userId: String, libraryId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("ParentId", libraryId),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("Fields", "PrimaryImageAspectRatio,ImageTags"),
    )

    private fun DatasourcePlaybackProfile.playbackInfoRequestSummary(mediaId: String): String = buildString {
        append("playback_info_request mediaId=").append(mediaId)
        append(" maxStreamingBitrate=").append(playbackInfoMaxStreamingBitrate)
        append(" subtitleStreamIndex=").append(disableServerSideSubtitleSelection)
        append(" enableDirectPlay=true enableDirectStream=true enableTranscoding=true")
        append(" alwaysBurnInSubtitleWhenTranscoding=false")
        append(" containers=").append(containers.joinToString("|") { it.name })
        append(" videoDecoders=").append(video.decoders.joinToString("|") { it.name })
        append(" audioDecoders=").append(audio.decoders.joinToString("|") { it.name })
        append(" subtitleProfiles=").append(
            subtitles.profiles.joinToString("|") { profile ->
                "${profile.format.name}:${profile.deliveries.joinToString("+") { it.name }}"
            },
        )
    }

    private fun EmbyPlaybackInfoResponseDto.playbackInfoResponseSummary(): String = buildString {
        append("playback_info_response playSessionIdPresent=").append(!playSessionId.isNullOrBlank())
        append(" errorCode=").append(errorCode ?: "none")
        append(" mediaSources=").append(mediaSources.joinToString(";") { it.playbackInfoMediaSourceSummary() })
    }

    private fun me.paxton.yanamix.datasource.emby.dto.EmbyMediaSourceInfoDto.playbackInfoMediaSourceSummary(): String {
        val videoCount = mediaStreams.count { it.type == "Video" }
        val audioCount = mediaStreams.count { it.type == "Audio" }
        val subtitleStreams = mediaStreams.filter { it.type == "Subtitle" }
        val subtitleSummary = subtitleStreams.joinToString("|") { stream ->
            "#${stream.index}:${stream.codec}:${stream.deliveryMethod}:external=${stream.isExternal}"
        }.ifBlank { "none" }
        val headerNames = requiredHttpHeaders.keys.sorted().joinToString("|").ifBlank { "none" }
        return buildString {
            append("id=").append(id ?: "<null>")
            append(",container=").append(container ?: "<null>")
            append(",directPlay=").append(supportsDirectPlay)
            append(",directStream=").append(supportsDirectStream)
            append(",transcoding=").append(supportsTranscoding)
            append(",hasDirectStreamUrl=").append(!directStreamUrl.isNullOrBlank())
            append(",hasTranscodingUrl=").append(!transcodingUrl.isNullOrBlank())
            append(",directPlayError=").append(directPlayErrorCode ?: "none")
            append(",transcodeContainer=").append(transcodingContainer ?: "none")
            append(",transcodeSubProtocol=").append(transcodingSubProtocol ?: "none")
            append(",transcodingReasons=").append(transcodingReasons.joinToString("|").ifBlank { "none" })
            append(",streams=video:").append(videoCount)
            append("/audio:").append(audioCount)
            append("/subtitle:").append(subtitleStreams.size)
            append("[").append(subtitleSummary).append("]")
            append(",requiredHeaderNames=").append(headerNames)
        }
    }

    private fun MediaQuery.toEmbyItemQueryParameters(): List<EmbyQueryParameter> = buildList {
        libraryId?.let { add(EmbyQueryParameter("ParentId", it.value)) }
        genreId?.let { add(EmbyQueryParameter("GenreIds", it.value)) }
        mediaTypes.toIncludeItemTypes()?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        // recursive == null preserves the existing Emby browse behavior: derive Recursive=true from ParentId.
        recursive?.let { add(EmbyQueryParameter("Recursive", it.toString())) }
            ?: libraryId?.let { add(EmbyQueryParameter("Recursive", "true")) }
        add(EmbyQueryParameter("EnableUserData", "true"))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
        add(EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate"))
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
        sort?.let { mediaSort ->
            add(EmbyQueryParameter("SortBy", mediaSort.field.toEmbySortField()))
            add(EmbyQueryParameter("SortOrder", mediaSort.direction.toEmbySortOrder()))
        }
    }

    // /Users/{UserId}/Items?Filters=IsFavorite 收藏列表查询参数（ADR-0037）：
    // - Filters=IsFavorite 让服务端只返回当前用户收藏的条目；Recursive=true 递归全部媒体库。
    // - 演员 tab（favoritePeople=true）用 IncludeItemTypes=Person 取收藏的人物；其余 tab 用 mediaTypes 映射。
    // 字段集对齐 toEmbyItemQueryParameters，保证卡片副标题（年份/类型/剧名/季集号）与媒体库一致。
    private fun MediaQuery.toEmbyFavoritesQueryParameters(): List<EmbyQueryParameter> = buildList {
        add(EmbyQueryParameter("Filters", "IsFavorite"))
        add(EmbyQueryParameter("Recursive", "true"))
        if (favoritePeople) {
            add(EmbyQueryParameter("IncludeItemTypes", "Person"))
        } else {
            mediaTypes.toIncludeItemTypes()?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        }
        add(EmbyQueryParameter("EnableUserData", "true"))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
        add(EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate"))
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
    }

    // /Users/{UserId}/Suggestions 查询参数（ADR-0036）：该端点一步返回完整条目，
    // 因此字段集对齐 latestDetailQueryParameters（完整元数据），并额外携带 IncludeItemTypes/Limit
    // 以复用推荐页的媒体类型与分页约束。EnableUserData/EnableImages 打开以驱动首页 Hero 展示。
    private fun MediaQuery.toEmbySuggestionsQueryParameters(): List<EmbyQueryParameter> = buildList {
        mediaTypes.toIncludeItemTypes()?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        // Recursive=true：与 browse/resume 查询构造器保持一致，使该条目端点跨库层级按 IncludeItemTypes 过滤。
        // ADR-0025 实跑结论：Emby 条目端点从根节点非递归查询时会返回库视图文件夹（CollectionFolder/UserView）
        // 等非媒体节点；递归查询则按 IncludeItemTypes 收敛为 Movie/Series。实机验证（od.emby.fan）带 Recursive=true
        // 时 Suggestions 返回 15 条全为 Series，无文件夹/未知类型。显式 recursive 优先，缺省默认 true。
        recursive?.let { add(EmbyQueryParameter("Recursive", it.toString())) }
            ?: add(EmbyQueryParameter("Recursive", "true"))
        add(EmbyQueryParameter("EnableUserData", "true"))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
        add(EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,PremiereDate,EndDate,CommunityRating,OfficialRating,Genres"))
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
    }

    private fun MediaQuery.toEmbyLatestIdsQueryParameters(): List<EmbyQueryParameter> = buildList {
        libraryId?.let { add(EmbyQueryParameter("ParentId", it.value)) }
        mediaTypes.toIncludeItemTypes()?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        add(EmbyQueryParameter("EnableImages", "false"))
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
    }

    private fun latestDetailQueryParameters(ids: List<String>): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("Ids", ids.joinToString(",")),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyImageTypes),
        EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,PremiereDate,EndDate,CommunityRating,OfficialRating,Genres"),
    )

    private fun MediaQuery.toEmbyResumeQueryParameters(): List<EmbyQueryParameter> = buildList {
        libraryId?.let { add(EmbyQueryParameter("ParentId", it.value)) }
        mediaTypes.toIncludeItemTypes()?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        recursive?.let { add(EmbyQueryParameter("Recursive", it.toString())) }
            ?: add(EmbyQueryParameter("Recursive", "true"))
        add(EmbyQueryParameter("EnableUserData", "true"))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
        add(EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags"))
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
    }

    private fun SearchQuery.toEmbyPersonSearchQueryParameters(userId: String): List<EmbyQueryParameter> = buildList {
        add(EmbyQueryParameter("SearchTerm", keyword))
        add(EmbyQueryParameter("UserId", userId))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", "Primary"))
        add(EmbyQueryParameter("Fields", "Overview,ProviderIds,ImageTags"))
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
                    if (result.value.items.isEmpty() && loaded.size < result.value.totalRecordCount) {
                        return DatasourceResult.Failure(
                            DatasourceError.ResponseFailure(
                                "Emby filter option pagination stopped before TotalRecordCount was reached.",
                            ),
                        )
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
        add(EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate"))
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
    }

    private fun seriesChildQueryParameters(userId: String, includeItemTypes: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("IncludeItemTypes", includeItemTypes),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyImageTypes),
        EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,DateCreated,ExternalUrls,Chapters"),
    )

    private fun Set<me.paxton.yanamix.domain.media.MediaType>.toIncludeItemTypes(): String? =
        mapNotNull { type ->
            when (type) {
                me.paxton.yanamix.domain.media.MediaType.Movie -> "Movie"
                me.paxton.yanamix.domain.media.MediaType.Series -> "Series"
                me.paxton.yanamix.domain.media.MediaType.Season -> "Season"
                me.paxton.yanamix.domain.media.MediaType.Episode -> "Episode"
                me.paxton.yanamix.domain.media.MediaType.Collection -> "BoxSet"
                me.paxton.yanamix.domain.media.MediaType.Folder,
                me.paxton.yanamix.domain.media.MediaType.Unknown -> null
            }
        }.takeIf { it.isNotEmpty() }?.joinToString(",")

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

    private fun EmbyAuthenticationResultDto.toSession(
        serverId: ServerId,
        serverUrl: String,
    ): DatasourceResult<DatasourceAuthSession> {
        val token = accessToken
            ?: return DatasourceResult.Failure(DatasourceError.ResponseFailure("Emby authentication response is missing AccessToken."))
        val userId = user?.id
            ?: sessionInfo?.userId
            ?: return DatasourceResult.Failure(DatasourceError.ResponseFailure("Emby authentication response is missing user id."))
        val sessionId = sessionInfo?.id ?: token
        val displayName = user?.name ?: userId
        return DatasourceResult.Success(
            DatasourceAuthSession(
                sessionId = sessionId,
                serverId = serverId,
                serverUrl = serverUrl,
                user = DatasourceUser(
                    id = UserId(userId),
                    displayName = displayName,
                ),
                authState = DatasourceAuthState.Authenticated,
                accessToken = token,
            ),
        )
    }
}

// Emby/Jellyfin use -1 to mean "no server-side subtitle stream selected".
// Yanamix lets mpv render subtitles natively; selecting a subtitle in PlaybackInfo can make the server burn PGS into video.
private const val disableServerSideSubtitleSelection = -1

// Emby PlaybackInfo documents MaxStreamingBitrate as int64. When this field is absent, the server can apply
// its own streaming bitrate default; the current regression evidence is a forced 9.6 Mbps H.264/AAC transcode
// with no subtitle track. Long.MAX_VALUE tells Emby that Yanamix/mpv is not imposing a client bitrate ceiling,
// so direct/direct-stream sources are not rejected by an omitted client capability.
private const val playbackInfoMaxStreamingBitrate = Long.MAX_VALUE
private const val embyLogTag = "EmbyDatasource"
private const val embyImageTypes = "Primary,Backdrop,Logo,Thumb,Banner"
private val productionYearOptionRegex = Regex("\\d{4}")

// The empty search page needs more than Emby's omitted-Limit Latest default to fill desktop grids.
// This is a request prefetch size, not a result truncation after the server responds.
private const val searchSuggestionLatestPrefetchLimit = 100

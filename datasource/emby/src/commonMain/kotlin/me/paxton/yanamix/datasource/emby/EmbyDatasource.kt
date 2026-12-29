package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewImageRequest
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewIndex
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.dto.EmbyAuthenticateByNameRequestDto
import me.paxton.yanamix.datasource.emby.dto.EmbyAuthenticationResultDto
import me.paxton.yanamix.datasource.emby.dto.EmbyBaseItemDto
import me.paxton.yanamix.datasource.emby.dto.EmbyItemCountsDto
import me.paxton.yanamix.datasource.emby.dto.EmbyFilterOptionDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackInfoRequestDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackInfoResponseDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPublicSystemInfoDto
import me.paxton.yanamix.datasource.emby.dto.EmbyQueryResultDto
import me.paxton.yanamix.datasource.emby.dto.EmbySearchHintDto
import me.paxton.yanamix.datasource.emby.dto.EmbyThumbnailSetDto
import me.paxton.yanamix.datasource.emby.dto.EmbySearchHintResultDto
import me.paxton.yanamix.datasource.emby.dto.EmbySystemInfoDto
import me.paxton.yanamix.datasource.emby.http.EmbyAuthContext
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.OwnedEmbyTransport
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.EmbyUnauthorizedStrategy
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.datasource.emby.http.delete
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.datasource.emby.http.post
import me.paxton.yanamix.datasource.emby.mapper.chapterImageUrl
import me.paxton.yanamix.datasource.emby.mapper.imageUrl
import me.paxton.yanamix.datasource.emby.mapper.seekPreviewImageUrl
import me.paxton.yanamix.datasource.emby.mapper.toDatasourceSeekPreviewIndex
import me.paxton.yanamix.datasource.emby.mapper.toLibrarySummary
import me.paxton.yanamix.datasource.emby.mapper.toEpisodeSummary
import me.paxton.yanamix.datasource.emby.mapper.toDatasourcePlayback
import me.paxton.yanamix.datasource.emby.mapper.toEmbyDeviceProfile
import me.paxton.yanamix.datasource.emby.mapper.toGenre
import me.paxton.yanamix.datasource.emby.mapper.toTag
import me.paxton.yanamix.datasource.emby.mapper.toMediaDetail
import me.paxton.yanamix.datasource.emby.mapper.toMediaItem
import me.paxton.yanamix.datasource.emby.mapper.toInstantOrNull
import me.paxton.yanamix.datasource.emby.mapper.toPersonDetail
import me.paxton.yanamix.datasource.emby.mapper.toPersonSearchItem
import me.paxton.yanamix.datasource.emby.mapper.toSeasonSummary
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.datasource.api.PlaybackCapability
import me.paxton.yanamix.datasource.api.DatasourcePlaybackProfile
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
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
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.domain.settings.ImageSizeTierProvider
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

internal class EmbyDatasource(
    // 无默认值：DeviceId 与版本由装配层给出（embyDatasourceModule），不在此保留一份固定值。
    private val clientProfile: EmbyClientProfile,
    private val logger: AppLogger? = null,
    // 媒体图片质量档位提供者：透传给 EmbyHttpClient，供 imageUrl 按档位派生服务端缩略图尺寸。
    // 默认档位，供未注入的测试/preview 使用。
    private val sizeTierProvider: ImageSizeTierProvider = ImageSizeTierProvider.Default,
    // 默认 clientFactory 共用的 Ktor 客户端如何创建；只有第一次真正发请求时才调用一次。
    createTransport: () -> HttpClient = { EmbyHttpClient.createDefaultKtorClient(logger) },
    clientFactory: ((String, EmbyClientProfile, AppLogger?) -> EmbyHttpClient)? = null,
) : MediaDatasource {
    // 所有 EmbyHttpClient 共用一个 Ktor 客户端：鉴权与请求头按请求传入，客户端本身不带 baseUrl 或会话状态。
    // 跨 wrapper 的并发首次发送只创建一次；初始化仍在 EmbyHttpClient 的 initializationDispatcher 上进行，
    // 关闭与首次创建共用同一门控，容器退出后不会留下迟到创建的客户端。
    // 28 个调用点都传 this.logger，所以共用客户端直接取该 logger，不再使用 factory 的第三个参数。
    private val sharedTransport = OwnedEmbyTransport(createTransport)

    fun close() = sharedTransport.close()

    private val clientFactory: (String, EmbyClientProfile, AppLogger?) -> EmbyHttpClient =
        clientFactory ?: { baseUrl, profile, _ ->
            EmbyHttpClient(
                rawBaseUrl = baseUrl,
                clientProfile = profile,
                defaultKtorClient = sharedTransport::get,
                sizeTierProvider = sizeTierProvider,
            )
        }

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
        logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "测试连接: serverUrl=${request.serverUrl}",
            context = embyLogContext(LogDomain.Server, "测试连接", null),
        )
        return when (val result = client.send<EmbyPublicSystemInfoDto>(EmbyRequest.get(EmbyEndpoint.publicSystemInfo))) {
            is DatasourceResult.Success -> {
                logger?.log(
                    LogLevel.Info,
                    tag = embyLogTag,
                    message = "连接成功: serverName=${result.value.serverName}",
                    context = embyLogContext(LogDomain.Server, "测试连接", null),
                )
                DatasourceResult.Success(Unit)
            }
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
    ): DatasourceResult<String?> = when (val result = resolveServerInfo(request)) {
        is DatasourceResult.Success -> DatasourceResult.Success(result.value?.serverName)
        is DatasourceResult.Failure -> result
    }

    override suspend fun resolveServerInfo(
        request: me.paxton.yanamix.datasource.api.DatasourceServerNameRequest,
    ): DatasourceResult<me.paxton.yanamix.datasource.api.DatasourceServerInfo?> {
        val client = clientFactory(request.serverUrl, clientProfile, logger)
        logger?.log(
            LogLevel.Debug,
            tag = embyLogTag,
            message = "解析服务器信息: serverUrl=${request.serverUrl}",
            context = embyLogContext(LogDomain.Server, "解析服务器信息", null),
        )
        val publicInfo = when (
            val publicResult = client.send<EmbyPublicSystemInfoDto>(EmbyRequest.get(EmbyEndpoint.publicSystemInfo))
        ) {
            is DatasourceResult.Success -> publicResult.value.toDatasourceServerInfo()
            is DatasourceResult.Failure -> null
        }
        if (publicInfo?.serverName != null && publicInfo.version != null) {
            return DatasourceResult.Success(publicInfo)
        }

        val token = request.accessToken?.takeIf { it.isNotBlank() }
            ?: return DatasourceResult.Success(publicInfo)
        val userId = request.userId
            ?: return DatasourceResult.Success(publicInfo)
        val authenticatedInfo = when (
            val systemResult = client.send<EmbySystemInfoDto>(
                request = EmbyRequest.get(EmbyEndpoint.systemInfo),
                authContext = EmbyAuthContext(userId = userId, accessToken = token),
            )
        ) {
            is DatasourceResult.Success -> systemResult.value.toDatasourceServerInfo()
            is DatasourceResult.Failure -> null
        }
        val merged = me.paxton.yanamix.datasource.api.DatasourceServerInfo(
            serverName = publicInfo?.serverName ?: authenticatedInfo?.serverName,
            version = publicInfo?.version ?: authenticatedInfo?.version,
        )
        return DatasourceResult.Success(
            merged.takeIf { it.serverName != null || it.version != null },
        )
    }

    private fun EmbyPublicSystemInfoDto.toDatasourceServerInfo() =
        me.paxton.yanamix.datasource.api.DatasourceServerInfo(
            serverName = serverName?.trim()?.takeIf { it.isNotBlank() },
            version = version?.trim()?.takeIf { it.isNotBlank() },
        )

    private fun EmbySystemInfoDto.toDatasourceServerInfo() =
        me.paxton.yanamix.datasource.api.DatasourceServerInfo(
            serverName = serverName?.trim()?.takeIf { it.isNotBlank() },
            version = version?.trim()?.takeIf { it.isNotBlank() },
        )

    override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
        val client = clientFactory(request.serverUrl, clientProfile, logger)
        val maskedUsername = request.username.take(3) + "***"
        logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "用户认证请求: username=${maskedUsername}, serverUrl=${request.serverUrl}",
            context = embyLogContext(LogDomain.Server, "用户认证", null),
        )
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
            is DatasourceResult.Success -> {
                logger?.log(
                    LogLevel.Info,
                    tag = embyLogTag,
                    message = "认证成功: username=${maskedUsername}, userId=${result.value.user?.id}",
                    context = embyLogContext(LogDomain.Server, "用户认证", null),
                )
                result.value.toSession(request.serverId, request.serverUrl)
            }
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> {
        val token = session.accessToken
            ?: return DatasourceResult.Failure(DatasourceError.InvalidSession("Missing Emby access token."))
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "恢复会话: userId=${session.user.id.value}, serverUrl=${session.serverUrl}",
            context = embyLogContext(LogDomain.Server, "恢复会话", session),
        )
        val result = client.send<EmbySystemInfoDto>(
            request = EmbyRequest.get(EmbyEndpoint.systemInfo),
            authContext = EmbyAuthContext(
                userId = session.user.id,
                accessToken = token,
            ),
        )
        return when (result) {
            is DatasourceResult.Success -> {
                logger?.log(
                    LogLevel.Info,
                    tag = embyLogTag,
                    message = "会话恢复成功: serverName=${result.value.serverName}",
                    context = embyLogContext(LogDomain.Server, "恢复会话", session),
                )
                DatasourceResult.Success(
                    session.copy(
                        authState = DatasourceAuthState.Authenticated,
                        serverInfo = result.value.toDatasourceServerInfo(),
                    ),
                )
            }
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> {
        val token = session.accessToken
            ?: return DatasourceResult.Success(Unit)
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "用户登出: userId=${session.user.id.value}",
            context = embyLogContext(LogDomain.Server, "用户登出", session),
        )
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
        logger?.log(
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

    override suspend fun collectionCounts(session: DatasourceAuthSession): DatasourceResult<MediaCollectionCounts> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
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

    override suspend fun lastPlayedDate(session: DatasourceAuthSession): DatasourceResult<kotlin.time.Instant?> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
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
                    EmbyQueryParameter("Fields", "UserDataLastPlayedDate"),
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

    // 推荐页数据源（ADR-0036 v1.5）：主路径走 Emby 个性化推荐端点 /Users/{UserId}/Suggestions，
    // 该端点依据用户观看历史返回「因为你看了…/相似/最新」等个性化条目。以下任一情况回退到旧的
    // /Items/Latest 最新入库两步流程（用户需求 §一.2）：
    //   (a) Suggestions 请求失败（网络/鉴权/状态码异常）；
    //   (b) Suggestions 成功但为空（新用户/无观看历史）；
    //   (c) 补全并按类型收敛后为空（Suggestions 全为非请求类型，ADR-0025）。
    // 关于「失败也回退」与 AGENTS.md「不静默回退」的调和（见 ADR-0036 v1.5）：回退全程保留 Warning
    // 日志（非静默降级）；若回退的 /Items/Latest 亦失败，latestByRecentlyAdded 会返回其真实错误
    // （不伪造成功、不吞异常），故真正的整体故障仍会显式暴露、便于排查。
    override suspend fun latest(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        // 主路径 Step 1：/Users/{UserId}/Suggestions 拿个性化推荐条目。
        // 实测（多台服务器，见 ADR-0036 v1.4）该端点忽略请求里的 Fields，只回「裸条目」——
        // 仅含 Id/Name/Type/ProductionYear/RunTimeTicks 等基础字段，CommunityRating/OfficialRating/
        // Genres 等门控字段一律缺失，导致轮播只显示年份+类型、缺评分/分级/题材。故不直接用
        // Suggestions 结果喂轮播，只取其 Id 列表，再走 Step 2 补全完整元数据。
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
                // 回退（用户需求 §一.2 / ADR-0036 v1.5）：Suggestions 请求失败时记录 Warning 后回退
                // /Items/Latest 最新入库；保留日志以非静默方式暴露降级。若 /Items/Latest 亦失败，
                // latestByRecentlyAdded 返回其真实错误，整体故障仍显式暴露（不吞异常、不伪造成功）。
                logger?.log(
                    LogLevel.Warning,
                    tag = embyLogTag,
                    message = "latest(): Suggestions 请求失败，回退到 /Items/Latest 最新入库。error=${suggestionsResult.error}",
                    context = embyLogContext(LogDomain.Library, "获取推荐内容", session),
                )
                return latestByRecentlyAdded(session = session, query = query, client = client, context = context)
            }
        }
        val suggestionIds = rawSuggestions.mapNotNull { it.id?.takeIf(String::isNotBlank) }
        if (suggestionIds.isEmpty()) {
            // 回退：个性化推荐为空（新用户/无观看历史）时，用最新入库兜底。
            logger?.log(
                LogLevel.Info,
                tag = embyLogTag,
                message = "latest(): Suggestions 成功但为空（raw=${rawSuggestions.size}），回退到 /Items/Latest 最新入库。",
                context = embyLogContext(LogDomain.Library, "获取推荐内容", session),
            )
            return latestByRecentlyAdded(session = session, query = query, client = client, context = context)
        }
        // 主路径 Step 2：用 Suggestions 的 Id 列表走 /Items?Ids= 补全完整元数据（该端点认 Fields，
        // latestDetailQueryParameters 已带 CommunityRating/OfficialRating/Genres），映射后按
        // query.mediaTypes 客户端收敛（依据同 hydrateLatestDetails 内注释：ADR-0025 类型契约兑现）。
        val hydrated = hydrateLatestDetails(session, query, client, context, suggestionIds)
        val hydratedItems = when (hydrated) {
            is DatasourceResult.Success -> hydrated.value.items
            is DatasourceResult.Failure -> return hydrated
        }
        if (hydratedItems.isNotEmpty()) {
            // 可观测：raw=Suggestions 原始条数，ids=取到的 Id 数，kept=补全并按类型收敛后保留条数。
            // kept<ids 即说明 Suggestions 返回了非请求类型（印证 ADR-0025），便于真实服务器排查。
            logger?.log(
                LogLevel.Info,
                tag = embyLogTag,
                message = "latest(): 命中个性化推荐 Suggestions（两步补全）。raw=${rawSuggestions.size} ids=${suggestionIds.size} kept=${hydratedItems.size}",
                context = embyLogContext(LogDomain.Library, "获取推荐内容", session),
            )
            return DatasourceResult.Success(PagedResult(items = hydratedItems))
        }
        // 回退：补全后按类型收敛为空（Suggestions 全为非请求类型，ADR-0025）时，用最新入库兜底。
        logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "latest(): Suggestions 补全后可用条目为空（raw=${rawSuggestions.size}），回退到 /Items/Latest 最新入库。",
            context = embyLogContext(LogDomain.Library, "获取推荐内容", session),
        )
        return latestByRecentlyAdded(session = session, query = query, client = client, context = context)
    }

    // 最新入库两步流程（推荐端点为空时的回退路径，ADR-0036）：
    //   Step 1: /Items/Latest 快速拿 ID 列表（字段不全）；
    //   Step 2: /Items?Ids=... 按 ID 拉完整元数据（复用 hydrateLatestDetails）。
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
        return hydrateLatestDetails(session, query, client, context, ids)
    }

    // 按 Id 列表补全完整元数据（ADR-0036 v1.4）：走 /Items?Ids=（该端点认 Fields，
    // latestDetailQueryParameters 已带 CommunityRating/OfficialRating/Genres），映射后按
    // query.mediaTypes 客户端收敛。供主路径（Suggestions 只回裸条目，须二次补全）与回退路径
    // （/Items/Latest 只回 Id）共用。返回顺序与传入 ids 一致。
    // 客户端类型收敛依据（AGENTS.md 允许新增限制第 2、3 条）：调用方 query.mediaTypes 已明确要求
    // Movie/Series；ADR-0025 实跑结论 Emby IncludeItemTypes 运行时不可靠，部分服务器仍回文件夹/合集，
    // 经 toMediaItem 映射后成为「打不开详情页」的奇怪条目，故按已传入的类型契约收敛（mediaTypes 为空不过滤）。
    private suspend fun hydrateLatestDetails(
        session: DatasourceAuthSession,
        query: MediaQuery,
        client: EmbyHttpClient,
        context: EmbyAuthContext,
        ids: List<String>,
    ): DatasourceResult<PagedResult<MediaItem>> {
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
        logger?.log(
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

    override suspend fun browse(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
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

    override suspend fun genres(
        session: DatasourceAuthSession,
        query: GenreQuery,
    ): DatasourceResult<List<Genre>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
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

    override suspend fun tags(
        session: DatasourceAuthSession,
        query: me.paxton.yanamix.domain.media.TagQuery,
    ): DatasourceResult<List<me.paxton.yanamix.domain.media.Tag>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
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

    override suspend fun search(
        session: DatasourceAuthSession,
        query: SearchQuery,
    ): DatasourceResult<PagedResult<MediaItem>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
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

    // 详情页判同强键路径（ADR-0042）：用源条目携带的外部 provider id 在本服务器精确查找「同一部」。
    // Emby 支持 AnyProviderIdEquals=prov.id[,prov.id...]，逗号分隔多个即 OR（命中任意一个即返回）。
    // externalIds 为空时无强键可查，返回空结果（由上层降级到弱键），不发无意义请求。
    override suspend fun findByExternalIds(
        session: DatasourceAuthSession,
        externalIds: Map<me.paxton.yanamix.domain.media.ExternalIdSource, String>,
        mediaTypes: Set<MediaType>,
    ): DatasourceResult<PagedResult<MediaItem>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val providerPairs = externalIds.toEmbyAnyProviderIdEquals()
        if (providerPairs.isEmpty()) return DatasourceResult.Success(PagedResult(emptyList()))
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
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

    override suspend fun searchResults(
        session: DatasourceAuthSession,
        query: SearchQuery,
    ): DatasourceResult<PagedResult<SearchResult>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
            LogLevel.Debug,
            tag = embyLogTag,
            message = "搜索内容(含人物): keyword=${query.keyword}, includePeople=${query.includePeople}",
            context = embyLogContext(LogDomain.Search, "搜索内容", session),
        )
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
        logger?.log(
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

    override suspend fun searchSuggestions(
        session: DatasourceAuthSession,
        query: SearchSuggestionQuery,
    ): DatasourceResult<List<SearchSuggestion>> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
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

    override suspend fun searchFilterOptions(
        session: DatasourceAuthSession,
        query: SearchFilterOptionsQuery,
    ): DatasourceResult<SearchFilterOptions> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
            LogLevel.Debug,
            tag = embyLogTag,
            message = "获取搜索筛选选项",
            context = embyLogContext(LogDomain.Search, "获取搜索筛选选项", session),
        )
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
        logger?.log(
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

    override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
        logger?.log(
            LogLevel.Debug,
            tag = embyLogTag,
            message = "获取媒体详情: mediaId=${ref.mediaId.value}",
            context = embyLogContext(LogDomain.Library, "获取媒体详情", session),
        )
        return loadDetails(session, ref)
    }

    override suspend fun details(
        session: DatasourceAuthSession,
        refs: List<MediaRef>,
    ): DatasourceResult<List<MediaDetail>> {
        if (refs.isEmpty()) return DatasourceResult.Success(emptyList())
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        val requestedIds = refs.map { it.mediaId.value }
        val result = client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.userItems(session.user.id.value),
                queryParameters = batchDetailQueryParameters(requestedIds),
            ),
            authContext = context,
        )
        return when (result) {
            is DatasourceResult.Failure -> result
            is DatasourceResult.Success -> {
                val itemsById = result.value.items.associateBy { it.id }
                val details = refs.mapNotNull { ref ->
                    itemsById[ref.mediaId.value]?.toMediaDetail(
                        serverId = ref.serverId,
                        userId = session.user.id,
                        imageUrlFactory = client::imageUrl,
                        chapterImageUrlFactory = client::chapterImageUrl,
                    )
                }
                DatasourceResult.Success(details, serverDate = result.serverDate)
            }
        }
    }

    override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> {
        logger?.log(
            LogLevel.Debug,
            tag = embyLogTag,
            message = "获取人物详情: personId=${ref.personId.value}",
            context = embyLogContext(LogDomain.Library, "获取人物详情", session),
        )
        return loadPersonDetails(session, ref)
    }

    override suspend fun setFavorite(
        session: DatasourceAuthSession,
        ref: MediaRef,
        favorite: Boolean,
    ): DatasourceResult<Unit> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        logger?.log(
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
            context = embyLogContext(LogDomain.Playback, "请求播放信息", session),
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
                    context = embyLogContext(LogDomain.Playback, "请求播放信息", session),
                )
                result.value.toDatasourcePlayback(
                    ref = ref,
                    resolveUrl = client::resolveUrl,
                )
            }
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun seekPreviewIndex(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<DatasourceSeekPreviewIndex> {
        val context = authContext(session) ?: return missingTokenFailure()
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        // Width 是该端点的必填 query，语义为「挑选服务端已生成的哪个宽度档」而非请求缩放：
        // 服务端按库设置在扫描期离线生成固定宽度的帧集，非严格匹配时回落到已有档位。
        val result = client.send<EmbyThumbnailSetDto>(
            request = EmbyRequest.get(
                endpoint = EmbyEndpoint.itemThumbnailSet(ref.mediaId.value),
                queryParameters = listOf(EmbyQueryParameter("Width", seekPreviewRequestWidth.toString())),
            ),
            authContext = context,
        )
        return when (result) {
            is DatasourceResult.Success -> {
                val index = result.value.toDatasourceSeekPreviewIndex()
                logger?.log(
                    LogLevel.Info,
                    tag = embyLogTag,
                    message = "预览帧索引 item=${ref.mediaId.value} 帧数=${index.frames.size}",
                    context = embyLogContext(LogDomain.Playback, "请求进度预览缩略图", session),
                )
                DatasourceResult.Success(index)
            }
            is DatasourceResult.Failure -> result
        }
    }

    override fun seekPreviewImageUrl(
        session: DatasourceAuthSession,
        ref: MediaRef,
        request: DatasourceSeekPreviewImageRequest,
    ): String = clientFactory(session.serverUrl, clientProfile, logger)
        .seekPreviewImageUrl(itemId = ref.mediaId.value, request = request)

    override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter = EmbyPlaybackReporter(
        session = session,
        client = clientFactory(session.serverUrl, clientProfile, logger),
        logger = logger,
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
                // 季与集**并发**取（ADR-0056）：两者只依赖 mediaId + userId，互不依赖，此前却是串行——
                // 剧集详情因此要等 3 个往返（本体 → 季 → 集），是详情页下半页迟到的直接原因。
                // 本体请求仍必须先返回：`isSeries` 只有它能回答，不知类型就发这两个请求会给电影白发两次。
                // 失败语义不变：任一失败即整份失败（缺季或缺集的详情页会把「还没到」显示成「没有」）。
                val children = if (isSeries) {
                    coroutineScope {
                        val seasonsDeferred = async {
                            client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                                request = EmbyRequest.get(
                                    endpoint = EmbyEndpoint.seasons(ref.mediaId.value),
                                    queryParameters = seriesChildQueryParameters(session.user.id.value, "Season"),
                                ),
                                authContext = context,
                            )
                        }
                        val episodesDeferred = async {
                            client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                                request = EmbyRequest.get(
                                    endpoint = EmbyEndpoint.episodes(ref.mediaId.value),
                                    queryParameters = seriesChildQueryParameters(session.user.id.value, "Episode"),
                                ),
                                authContext = context,
                            )
                        }
                        seasonsDeferred.await() to episodesDeferred.await()
                    }
                } else {
                    null
                }
                val seasons = when (val seasonsResult = children?.first) {
                    null -> emptyList()
                    is DatasourceResult.Success -> seasonsResult.value.items.mapNotNull {
                        it.toSeasonSummary(ref.serverId, session.user.id, client::imageUrl)
                    }
                    is DatasourceResult.Failure -> return seasonsResult
                }
                val episodes = when (val episodesResult = children?.second) {
                    null -> emptyList()
                    is DatasourceResult.Success -> episodesResult.value.items.mapNotNull {
                        it.toEpisodeSummary(ref.serverId, session.user.id, client::imageUrl, client::chapterImageUrl)
                    }
                    is DatasourceResult.Failure -> return episodesResult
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
        // 人物详情与参演作品**并发**取（ADR-0059 §8）。与 ADR-0056 对剧集季/集做的是同一件事，
        // 但这里更简单：参演作品的参数只用 ref.personId（入参），**完全不依赖**人物详情的响应，
        // 所以没有「本体必须先返回」那层约束，两个请求可以直接并发。冷路径由 2 个往返压到 1 个。
        // 失败语义不变：任一失败即整份失败（缺人物或缺作品都会把「还没到」显示成「没有」）。
        val (personResult, worksResult) = coroutineScope {
            // 人物详情：GET /Persons/{Name}?UserId=...，按返回的 BaseItemDto 映射 Overview / ProviderIds / ImageTags。
            val personDeferred = async {
                client.send<EmbyBaseItemDto>(
                    request = EmbyRequest.get(
                        endpoint = EmbyEndpoint.person(ref.name),
                        queryParameters = personQueryParameters(session.user.id.value),
                    ),
                    authContext = context,
                )
            }
            // 参演作品：GET /Users/{UserId}/Items?Recursive=true&PersonIds={personId}&IncludeItemTypes=Movie,Series。
            val worksDeferred = async {
                client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                    request = EmbyRequest.get(
                        endpoint = EmbyEndpoint.userItems(session.user.id.value),
                        queryParameters = personWorksQueryParameters(ref.personId.value),
                    ),
                    authContext = context,
                )
            }
            personDeferred.await() to worksDeferred.await()
        }
        val personItem = when (personResult) {
            is DatasourceResult.Success -> personResult.value
            is DatasourceResult.Failure -> return personResult
        }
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

    // 统一构造业务日志上下文：domain 由调用方按操作性质给出（服务器/媒体库/搜索/播放，见 ADR-0048），
    // 发出方类名不再进 context——它已在 LogEntry.tag（embyLogTag）里，日志查看器以弱化次位展示。
    // session 携带服务器名时写入 EXTRA_SERVER_NAME extras（日志查看器操作节点折叠态展示服务器名）。
    // 服务器名来自本地服务器记录（RealMediaRepository.readSession 填入 session.serverInfo），比服务器
    // 自报名更稳定、更早可得。连接/认证类操作发生在 session 建立之前，此时无服务器名可取，
    // 传 session=null → extras 省略，折叠态不显示服务器名（与「拿不到就不显示」一致，不引入占位兜底）。
    private fun embyLogContext(
        domain: LogDomain,
        operation: String,
        session: DatasourceAuthSession? = null,
    ): LogContext = LogContext(
        domain = domain,
        operation = operation,
        extras = session?.serverInfo?.serverName
            ?.takeIf { it.isNotBlank() }
            ?.let { mapOf(LogContext.EXTRA_SERVER_NAME to it) },
    )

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
        // CommunityRating/OfficialRating 为 Emby Fields 门控字段（不请求即不返回），详情页元信息行的评分/分级依赖它们。
        // PremiereDate/EndDate 同为 Fields 门控字段：PremiereDate 用于 ProductionYear 缺失时回退取年份，EndDate 用于剧集完结年份区间。
        // Genres 同为 Fields 门控：详情 hero 流派行依赖 detail.genres；此前未请求则恒空、UI 整行不出现。
        EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,People,DateCreated,ExternalUrls,Chapters,ParentLogoImageTag,CommunityRating,CriticRating,OfficialRating,PremiereDate,EndDate,Genres"),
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
        add(EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,ChildCount,RecursiveItemCount"))
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
        sort?.let { mediaSort ->
            add(EmbyQueryParameter("SortBy", mediaSort.field.toEmbySortField()))
            add(EmbyQueryParameter("SortOrder", mediaSort.direction.toEmbySortOrder()))
        }
        addTotalRecordCountParameter(this@toEmbyItemQueryParameters)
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
        add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
        // ChildCount/RecursiveItemCount 为 Emby Fields 门控字段（不请求即不返回）：卡片集数角标依赖它们。
        // Series 用 RecursiveItemCount（全季总集数），Season 用 ChildCount（该季集数）——见 EmbyMediaMapper.toMediaItem。
        // OfficialRating 与 browse 字段集对齐，保证收藏卡片/元信息行可显示分级。
        add(EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,ChildCount,RecursiveItemCount"))
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
        addTotalRecordCountParameter(this@toEmbyFavoritesQueryParameters)
    }

    // /Users/{UserId}/Suggestions 查询参数（ADR-0036）：该端点一步返回完整条目，
    // 因此字段集对齐 latestDetailQueryParameters（完整元数据），并额外携带 IncludeItemTypes/Limit
    // 以复用推荐页的媒体类型与分页约束。EnableUserData/EnableImages 打开以驱动首页 Hero 展示。
    private fun MediaQuery.toEmbySuggestionsQueryParameters(): List<EmbyQueryParameter> = buildList {
        val includeItemTypes = mediaTypes.toIncludeItemTypes()
        includeItemTypes?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        // Recursive=true：与 browse/resume 查询构造器保持一致，使该条目端点跨库层级按 IncludeItemTypes 过滤。
        // ADR-0025 实跑结论：Emby 条目端点从根节点非递归查询时会返回库视图文件夹（CollectionFolder/UserView）
        // 等非媒体节点；递归查询则按 IncludeItemTypes 收敛为 Movie/Series。实机验证（od.emby.fan）带 Recursive=true
        // 时 Suggestions 返回 15 条全为 Series，无文件夹/未知类型。显式 recursive 优先，缺省默认 true。
        recursive?.let { add(EmbyQueryParameter("Recursive", it.toString())) }
            ?: add(EmbyQueryParameter("Recursive", "true"))
        add(EmbyQueryParameter("EnableUserData", "true"))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
        add(EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,Genres"))
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
        addTotalRecordCountParameter(this@toEmbySuggestionsQueryParameters)
    }

    private fun MediaQuery.toEmbyLatestIdsQueryParameters(): List<EmbyQueryParameter> = buildList {
        libraryId?.let { add(EmbyQueryParameter("ParentId", it.value)) }
        val includeItemTypes = mediaTypes.toIncludeItemTypes()
        includeItemTypes?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        add(EmbyQueryParameter("EnableImages", "false"))
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
        addTotalRecordCountParameter(this@toEmbyLatestIdsQueryParameters)
    }

    private fun latestDetailQueryParameters(ids: List<String>): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("Ids", ids.joinToString(",")),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyImageTypes),
        EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,Genres"),
    )

    private fun batchDetailQueryParameters(ids: List<String>): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("Ids", ids.joinToString(",")),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyImageTypes),
        EmbyQueryParameter(
            "Fields",
            "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,DateCreated,ExternalUrls,Chapters,CommunityRating,CriticRating,OfficialRating,Genres,Tags,PremiereDate,EndDate,ChildCount,RecursiveItemCount",
        ),
    )

    private fun MediaQuery.toEmbyResumeQueryParameters(): List<EmbyQueryParameter> = buildList {
        libraryId?.let { add(EmbyQueryParameter("ParentId", it.value)) }
        val includeItemTypes = mediaTypes.toIncludeItemTypes()
        includeItemTypes?.let { add(EmbyQueryParameter("IncludeItemTypes", it)) }
        recursive?.let { add(EmbyQueryParameter("Recursive", it.toString())) }
            ?: add(EmbyQueryParameter("Recursive", "true"))
        add(EmbyQueryParameter("EnableUserData", "true"))
        add(EmbyQueryParameter("EnableImages", "true"))
        add(EmbyQueryParameter("EnableImageTypes", embyImageTypes))
        add(EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags"))
        page.offset.takeIf { it > 0 }?.let { add(EmbyQueryParameter("StartIndex", it.toString())) }
        page.limit?.let { add(EmbyQueryParameter("Limit", it.toString())) }
        addTotalRecordCountParameter(this@toEmbyResumeQueryParameters)
    }

    private fun MutableList<EmbyQueryParameter>.addTotalRecordCountParameter(query: MediaQuery) {
        // P7.5：minDateLastSaved* 增量参数与「增量必须带类型」守卫已随 P5p.2 清单化删除
        //（仓储零写入方）；此处只剩分页终止依赖的 EnableTotalRecordCount（fetchMembershipItems）。
        if (query.enableTotalRecordCount) add(EmbyQueryParameter("EnableTotalRecordCount", "true"))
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
        add(EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,ChildCount,RecursiveItemCount"))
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
        add(EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,ChildCount,RecursiveItemCount"))
    }

    private fun seriesChildQueryParameters(userId: String, includeItemTypes: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("IncludeItemTypes", includeItemTypes),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyImageTypes),
        // CommunityRating/OfficialRating 为 Emby Fields 门控字段：季/集详情的评分、分级依赖它们才返回。
        // Genres 同为门控：详情 hero 流派行依赖。
        EmbyQueryParameter("Fields", "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,DateCreated,ExternalUrls,Chapters,CommunityRating,CriticRating,OfficialRating,Genres"),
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
        // 缺 SessionInfo.Id 时如实为缺失；不以 token 冒充（它会随服务器记录写进普通设置）。
        val sessionId = sessionInfo?.id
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

// `GET /Items/{Id}/ThumbnailSet` 的 Width 是**必填** query（SDK 4.9.5.0：required，无默认值），
// 语义是「挑选服务端已生成的哪个宽度档」，不是请求服务端缩放：帧集在扫描期按库设置离线生成，
// 非严格匹配时服务端回落到已有档位。这里取 320 —— 进度条悬停卡片的实际显示宽度量级，
// 既够清晰又不会拉取原图。该值只影响索引查询挑档，不限制取图时的 MaxWidth。
private const val seekPreviewRequestWidth = 320
private const val embyLogTag = "EmbyDatasource"
private const val embyImageTypes = "Primary,Backdrop,Logo,Thumb,Banner"
private val productionYearOptionRegex = Regex("\\d{4}")

// The empty search page needs more than Emby's omitted-Limit Latest default to fill desktop grids.
// This is a request prefetch size, not a result truncation after the server responds.
private const val searchSuggestionLatestPrefetchLimit = 100

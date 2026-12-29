package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.emby.dto.EmbyBaseItemDto
import me.paxton.yanamix.datasource.emby.dto.EmbyQueryResultDto
import me.paxton.yanamix.datasource.emby.http.EmbyAuthContext
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.datasource.emby.mapper.imageUrl
import me.paxton.yanamix.datasource.emby.mapper.toMediaItem
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

internal class EmbyRecommendationsResource(private val runtime: EmbyDatasourceRuntime) {
    // 推荐页数据源（ADR-0036 v1.5）：主路径走 Emby 个性化推荐端点 /Users/{UserId}/Suggestions，
    // 该端点依据用户观看历史返回「因为你看了…/相似/最新」等个性化条目。以下任一情况回退到旧的
    // /Items/Latest 最新入库两步流程（用户需求 §一.2）：
    //   (a) Suggestions 请求失败（网络/鉴权/状态码异常）；
    //   (b) Suggestions 成功但为空（新用户/无观看历史）；
    //   (c) 补全并按类型收敛后为空（Suggestions 全为非请求类型，ADR-0025）。
    // 关于「失败也回退」与 AGENTS.md「不静默回退」的调和（见 ADR-0036 v1.5）：回退全程保留 Warning
    // 日志（非静默降级）；若回退的 /Items/Latest 亦失败，latestByRecentlyAdded 会返回其真实错误
    // （不伪造成功、不吞异常），故真正的整体故障仍会显式暴露、便于排查。
    suspend fun latest(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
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
                    runtime.logger?.log(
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
                runtime.logger?.log(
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
                runtime.logger?.log(
                    LogLevel.Info,
                    tag = embyLogTag,
                    message = "latest(): 命中个性化推荐 Suggestions（两步补全）。raw=${rawSuggestions.size} ids=${suggestionIds.size} kept=${hydratedItems.size}",
                    context = embyLogContext(LogDomain.Library, "获取推荐内容", session),
                )
                return DatasourceResult.Success(PagedResult(items = hydratedItems))
            }
            // 回退：补全后按类型收敛为空（Suggestions 全为非请求类型，ADR-0025）时，用最新入库兜底。
            runtime.logger?.log(
                LogLevel.Info,
                tag = embyLogTag,
                message = "latest(): Suggestions 补全后可用条目为空（raw=${rawSuggestions.size}），回退到 /Items/Latest 最新入库。",
                context = embyLogContext(LogDomain.Library, "获取推荐内容", session),
            )
            return latestByRecentlyAdded(session = session, query = query, client = client, context = context)
        }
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
        add(EmbyQueryParameter("Fields", EmbyFields.recommendations))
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
        EmbyQueryParameter("Fields", EmbyFields.recommendations),
    )
}

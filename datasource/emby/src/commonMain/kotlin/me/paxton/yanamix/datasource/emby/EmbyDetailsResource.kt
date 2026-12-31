package me.paxton.yanamix.datasource.emby

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.emby.dto.EmbyBaseItemDto
import me.paxton.yanamix.datasource.emby.dto.EmbyQueryResultDto
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.datasource.emby.mapper.chapterImageUrl
import me.paxton.yanamix.datasource.emby.mapper.imageUrl
import me.paxton.yanamix.datasource.emby.mapper.toEpisodeSummary
import me.paxton.yanamix.datasource.emby.mapper.toMediaDetail
import me.paxton.yanamix.datasource.emby.mapper.toMediaItem
import me.paxton.yanamix.datasource.emby.mapper.toPersonDetail
import me.paxton.yanamix.datasource.emby.mapper.toSeasonSummary
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

internal class EmbyDetailsResource(private val runtime: EmbyDatasourceRuntime) {
    suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
        runtime.logger?.log(
            LogLevel.Debug,
            tag = embyLogTag,
            message = "获取媒体详情: mediaId=${ref.mediaId.value}",
            context = embyLogContext(LogDomain.Library, "获取媒体详情", session),
        )
        return loadDetails(session, ref)
    }

    suspend fun playbackSeriesContext(
        session: DatasourceAuthSession,
        seriesRef: MediaRef,
    ): DatasourceResult<MediaDetail> {
        runtime.logger?.log(
            LogLevel.Debug,
            tag = embyLogTag,
            message = "获取播放剧集上下文: seriesId=${seriesRef.mediaId.value}",
            context = embyLogContext(LogDomain.Playback, "获取播放剧集上下文", session),
        )
        return loadPlaybackSeriesContext(session, seriesRef)
    }

    suspend fun details(
        session: DatasourceAuthSession,
        refs: List<MediaRef>,
    ): DatasourceResult<List<MediaDetail>> {
        if (refs.isEmpty()) return DatasourceResult.Success(emptyList())
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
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
    }

    suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> {
        runtime.logger?.log(
            LogLevel.Debug,
            tag = embyLogTag,
            message = "获取人物详情: personId=${ref.personId.value}",
            context = embyLogContext(LogDomain.Library, "获取人物详情", session),
        )
        return loadPersonDetails(session, ref)
    }

    private suspend fun loadDetails(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<MediaDetail> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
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
                                        queryParameters = seriesSeasonsQueryParameters(session.user.id.value),
                                    ),
                                    authContext = context,
                                )
                            }
                            val episodesDeferred = async {
                                client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                                    request = EmbyRequest.get(
                                        endpoint = EmbyEndpoint.episodes(ref.mediaId.value),
                                        queryParameters = seriesEpisodesQueryParameters(session.user.id.value),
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
    }

    private suspend fun loadPlaybackSeriesContext(
        session: DatasourceAuthSession,
        seriesRef: MediaRef,
    ): DatasourceResult<MediaDetail> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            val (seriesResult, seasonsResult, episodesResult) = coroutineScope {
                val seriesDeferred = async {
                    client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                        request = EmbyRequest.get(
                            endpoint = EmbyEndpoint.userItems(session.user.id.value),
                            queryParameters = playbackSeriesQueryParameters(seriesRef.mediaId.value),
                        ),
                        authContext = context,
                    )
                }
                val seasonsDeferred = async {
                    client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                        request = EmbyRequest.get(
                            endpoint = EmbyEndpoint.seasons(seriesRef.mediaId.value),
                            queryParameters = playbackSeasonsQueryParameters(session.user.id.value),
                        ),
                        authContext = context,
                    )
                }
                val episodesDeferred = async {
                    client.send<EmbyQueryResultDto<EmbyBaseItemDto>>(
                        request = EmbyRequest.get(
                            endpoint = EmbyEndpoint.episodes(seriesRef.mediaId.value),
                            queryParameters = playbackEpisodesQueryParameters(session.user.id.value),
                        ),
                        authContext = context,
                    )
                }
                Triple(seriesDeferred.await(), seasonsDeferred.await(), episodesDeferred.await())
            }
            val seriesItem = when (seriesResult) {
                is DatasourceResult.Success -> seriesResult.value.items.firstOrNull()
                    ?: return DatasourceResult.Failure(
                        DatasourceError.ResponseFailure("Emby detail response is missing item id."),
                    )
                is DatasourceResult.Failure -> return seriesResult
            }
            val seasons = when (seasonsResult) {
                is DatasourceResult.Success -> seasonsResult.value.items.mapNotNull {
                    it.toSeasonSummary(seriesRef.serverId, session.user.id, client::imageUrl)
                }
                is DatasourceResult.Failure -> return seasonsResult
            }
            val episodes = when (episodesResult) {
                is DatasourceResult.Success -> episodesResult.value.items.mapNotNull {
                    it.toEpisodeSummary(seriesRef.serverId, session.user.id, client::imageUrl, client::chapterImageUrl)
                }
                is DatasourceResult.Failure -> return episodesResult
            }
            seriesItem.toMediaDetail(
                serverId = seriesRef.serverId,
                userId = session.user.id,
                imageUrlFactory = client::imageUrl,
                chapterImageUrlFactory = client::chapterImageUrl,
                seasons = seasons.withEpisodeCounts(episodes),
                episodes = episodes,
            )?.let { DatasourceResult.Success(it) }
                ?: DatasourceResult.Failure(DatasourceError.ResponseFailure("Emby detail response is missing item id."))
        }
    }

    private suspend fun loadPersonDetails(
        session: DatasourceAuthSession,
        ref: PersonRef,
    ): DatasourceResult<PersonDetail> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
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
    }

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
        EmbyQueryParameter("Fields", EmbyFields.detail),
    )

    private fun personQueryParameters(userId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("Fields", EmbyFields.person),
    )

    // 参演作品：递归查询该人物参与的 Movie / Series，携带卡片所需 UserData / 图片 / 字段。
    private fun personWorksQueryParameters(personId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("Recursive", "true"),
        EmbyQueryParameter("PersonIds", personId),
        EmbyQueryParameter("IncludeItemTypes", "Movie,Series"),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyImageTypes),
        EmbyQueryParameter("Fields", EmbyFields.personWorks),
    )

    private fun batchDetailQueryParameters(ids: List<String>): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("Ids", ids.joinToString(",")),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyImageTypes),
        EmbyQueryParameter(
            "Fields",
            EmbyFields.batchDetails,
        ),
    )

    private fun seriesSeasonsQueryParameters(userId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("IncludeItemTypes", "Season"),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyPrimaryImageType),
        EmbyQueryParameter("Fields", EmbyFields.seriesSeasons),
    )

    private fun seriesEpisodesQueryParameters(userId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("IncludeItemTypes", "Episode"),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyPrimaryImageType),
        EmbyQueryParameter("Fields", EmbyFields.seriesEpisodes),
    )

    private fun playbackSeriesQueryParameters(seriesId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("Ids", seriesId),
        EmbyQueryParameter("EnableImages", "false"),
        // PremiereDate 为 Emby Fields 门控字段：Series 缺失 ProductionYear 时，
        // EmbyMediaMapper.toMediaDetail 依赖 PremiereDate 回退提取首播年份，供弹幕匹配 seriesYear 使用。
        EmbyQueryParameter("Fields", EmbyFields.playbackSeriesHeader),
    )

    private fun playbackSeasonsQueryParameters(userId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("IncludeItemTypes", "Season"),
        EmbyQueryParameter("EnableImages", "false"),
    )

    private fun playbackEpisodesQueryParameters(userId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("IncludeItemTypes", "Episode"),
        EmbyQueryParameter("EnableUserData", "true"),
        EmbyQueryParameter("EnableImages", "true"),
        EmbyQueryParameter("EnableImageTypes", embyPrimaryImageType),
        EmbyQueryParameter("Fields", EmbyFields.playbackSeriesEpisodes),
    )
}

internal fun List<SeasonSummary>.withEpisodeCounts(episodes: List<EpisodeSummary>): List<SeasonSummary> {
    if (none { season -> season.episodeCount == null && season.seasonNumber != null }) {
        return this
    }
    val countsBySeasonNumber = HashMap<Int, Int>()
    for (episode in episodes) {
        val seasonNumber = episode.seasonNumber ?: continue
        countsBySeasonNumber[seasonNumber] = (countsBySeasonNumber[seasonNumber] ?: 0) + 1
    }
    return map { season ->
        if (season.episodeCount != null) return@map season
        val seasonNumber = season.seasonNumber ?: return@map season
        season.copy(episodeCount = countsBySeasonNumber[seasonNumber] ?: 0)
    }
}

package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewImageRequest
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewIndex
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.OwnedEmbyTransport
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.datasource.api.PlaybackCapability
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.domain.settings.ImageSizeTierProvider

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

    private val runtime = EmbyDatasourceRuntime(clientProfile, logger, this.clientFactory)
    private val server = EmbyServerResource(runtime)
    private val library = EmbyLibraryResource(runtime)
    private val recommendations = EmbyRecommendationsResource(runtime)
    private val activity = EmbyActivityResource(runtime)
    private val search = EmbySearchResource(runtime)
    private val details = EmbyDetailsResource(runtime)
    private val playback = EmbyPlaybackResource(runtime)

    override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> =
        server.testConnection(request)

    override suspend fun resolveServerName(
        request: me.paxton.yanamix.datasource.api.DatasourceServerNameRequest,
    ): DatasourceResult<String?> =
        server.resolveServerName(request)

    override suspend fun resolveServerInfo(
        request: me.paxton.yanamix.datasource.api.DatasourceServerNameRequest,
    ): DatasourceResult<me.paxton.yanamix.datasource.api.DatasourceServerInfo?> =
        server.resolveServerInfo(request)

    override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> =
        server.authenticate(request)

    override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> =
        server.restoreSession(session)

    override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> =
        server.logout(session)

    override suspend fun libraries(
        session: DatasourceAuthSession,
        query: LibraryQuery,
    ): DatasourceResult<List<LibrarySummary>> =
        library.libraries(session, query)

    override suspend fun collectionCounts(session: DatasourceAuthSession): DatasourceResult<MediaCollectionCounts> =
        library.collectionCounts(session)

    override suspend fun lastPlayedDate(session: DatasourceAuthSession): DatasourceResult<kotlin.time.Instant?> =
        activity.lastPlayedDate(session)

    override suspend fun latest(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> =
        recommendations.latest(session, query)

    override suspend fun watchHistory(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> =
        activity.watchHistory(session, query)

    override suspend fun browse(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> =
        library.browse(session, query)

    override suspend fun genres(
        session: DatasourceAuthSession,
        query: GenreQuery,
    ): DatasourceResult<List<Genre>> =
        library.genres(session, query)

    override suspend fun tags(
        session: DatasourceAuthSession,
        query: me.paxton.yanamix.domain.media.TagQuery,
    ): DatasourceResult<List<me.paxton.yanamix.domain.media.Tag>> =
        library.tags(session, query)

    override suspend fun search(
        session: DatasourceAuthSession,
        query: SearchQuery,
    ): DatasourceResult<PagedResult<MediaItem>> =
        search.search(session, query)

    override suspend fun findByExternalIds(
        session: DatasourceAuthSession,
        externalIds: Map<me.paxton.yanamix.domain.media.ExternalIdSource, String>,
        mediaTypes: Set<MediaType>,
    ): DatasourceResult<PagedResult<MediaItem>> =
        search.findByExternalIds(session, externalIds, mediaTypes)

    override suspend fun searchResults(
        session: DatasourceAuthSession,
        query: SearchQuery,
    ): DatasourceResult<PagedResult<SearchResult>> =
        search.searchResults(session, query)

    override suspend fun favorites(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<SearchResult>> =
        activity.favorites(session, query)

    override suspend fun searchSuggestions(
        session: DatasourceAuthSession,
        query: SearchSuggestionQuery,
    ): DatasourceResult<List<SearchSuggestion>> =
        search.searchSuggestions(session, query)

    override suspend fun searchFilterOptions(
        session: DatasourceAuthSession,
        query: SearchFilterOptionsQuery,
    ): DatasourceResult<SearchFilterOptions> =
        search.searchFilterOptions(session, query)

    override suspend fun resolveLibraryId(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<me.paxton.yanamix.domain.id.LibraryId?> =
        library.resolveLibraryId(session, ref)

    override suspend fun details(
        session: DatasourceAuthSession,
        refs: List<MediaRef>,
    ): DatasourceResult<List<MediaDetail>> =
        details.details(session, refs)

    override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> =
        details.details(session, ref)

    override suspend fun playbackSeriesContext(
        session: DatasourceAuthSession,
        seriesRef: MediaRef,
    ): DatasourceResult<MediaDetail> =
        details.playbackSeriesContext(session, seriesRef)

    override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> =
        details.personDetails(session, ref)

    override suspend fun setFavorite(
        session: DatasourceAuthSession,
        ref: MediaRef,
        favorite: Boolean,
    ): DatasourceResult<Unit> =
        activity.setFavorite(session, ref, favorite)

    override suspend fun playback(
        session: DatasourceAuthSession,
        request: DatasourcePlaybackRequest,
    ): DatasourceResult<DatasourcePlayback> =
        playback.playback(session, request)

    override suspend fun seekPreviewIndex(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<DatasourceSeekPreviewIndex> =
        playback.seekPreviewIndex(session, ref)

    override fun seekPreviewImageUrl(
        session: DatasourceAuthSession,
        ref: MediaRef,
        request: DatasourceSeekPreviewImageRequest,
    ): String =
        playback.seekPreviewImageUrl(session, ref, request)

    override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter =
        playback.playbackReporter(session)
}

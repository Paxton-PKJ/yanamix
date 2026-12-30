package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewImageRequest
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewIndex
import me.paxton.yanamix.datasource.api.DatasourceServerInfo
import me.paxton.yanamix.datasource.api.DatasourceServerNameRequest
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.ExternalIdSource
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
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.media.Tag
import me.paxton.yanamix.domain.media.TagQuery
import me.paxton.yanamix.platform.api.logging.withNewTrace

/**
 * 追踪装饰器：为每次数据源操作生成一个 traceId（[withNewTrace]），使该操作内触发的所有 HTTP 请求
 * 日志（经 EmbyHttpClient 的 requestId + Ktor 日志回调）能在日志查看器里聚到「同一个操作」下。
 *
 * 为何用装饰器而非在 [EmbyDatasource] 每个方法内包裹：EmbyDatasource 方法普遍有
 * `authContext(session) ?: return missingTokenFailure()` 这类提前 return，无法跨 withNewTrace 的
 * suspend lambda 边界做非局部返回。装饰器每个方法体只是 `withNewTrace { delegate.xxx(...) }` 单表达式，
 * lambda 内无提前 return，彻底规避该问题，且 EmbyDatasource 本体零改动。
 *
 * 说明：这是严格两级（操作 → 请求），不引入操作套操作的多级 span。装饰器只包裹 raw [EmbyDatasource]，
 * 其内部的「操作套操作」调用（如 searchResults 内部调 search）走的是 raw delegate 自身方法、不经本装饰器，
 * 故内层不会再开 traceId，整条链共享一个 traceId。此外 [withNewTrace] 语义为「有则复用、无则新建」：
 * 若上游（如 CachingMediaRepository）已开 trace，本装饰器复用该 traceId，使缓存日志与回源 HTTP 归到同一操作节点。
 *
 * 契约（P5o.5a，ADR-0069 §4.8.5a）：装饰器必须覆写接口**每一个**方法，含带默认实现的。接口默认
 * 实现可能把一次调用拆回单条方法（如 `details(refs)` 默认逐条循环 `details(ref)`），绕开被装饰者
 * 的批量/特化实现——曾缺 `details(refs)` 覆写，使 ADR-0069 §4.4 的「一次 `Ids=` 批量补齐」在生产
 * 从未生效（真机表现为几十条连续 `/Items/{id}` 单请求）。反射护栏
 * `everyMediaDatasourceMethodIsOverriddenByTracingDecorator` 把这条契约钉死，防接口日后新增默认方法时再犯。
 */
internal class TracingMediaDatasource(
    private val delegate: MediaDatasource,
) : MediaDatasource {
    override val identity: DatasourceIdentity get() = delegate.identity

    override val capabilities: DatasourceCapabilities get() = delegate.capabilities

    override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> =
        withNewTrace { delegate.testConnection(request) }

    override suspend fun resolveServerName(request: DatasourceServerNameRequest): DatasourceResult<String?> =
        withNewTrace { delegate.resolveServerName(request) }

    override suspend fun resolveServerInfo(request: DatasourceServerNameRequest): DatasourceResult<DatasourceServerInfo?> =
        withNewTrace { delegate.resolveServerInfo(request) }

    override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> =
        withNewTrace { delegate.authenticate(request) }

    override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> =
        withNewTrace { delegate.restoreSession(session) }

    override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> =
        withNewTrace { delegate.logout(session) }

    override suspend fun libraries(
        session: DatasourceAuthSession,
        query: LibraryQuery,
    ): DatasourceResult<List<LibrarySummary>> =
        withNewTrace { delegate.libraries(session, query) }

    override suspend fun collectionCounts(session: DatasourceAuthSession): DatasourceResult<MediaCollectionCounts> =
        withNewTrace { delegate.collectionCounts(session) }

    override suspend fun lastPlayedDate(session: DatasourceAuthSession): DatasourceResult<kotlin.time.Instant?> =
        withNewTrace { delegate.lastPlayedDate(session) }

    override suspend fun latest(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> =
        withNewTrace { delegate.latest(session, query) }

    override suspend fun watchHistory(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> =
        withNewTrace { delegate.watchHistory(session, query) }

    override suspend fun browse(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<MediaItem>> =
        withNewTrace { delegate.browse(session, query) }

    override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> =
        withNewTrace { delegate.genres(session, query) }

    override suspend fun tags(session: DatasourceAuthSession, query: TagQuery): DatasourceResult<List<Tag>> =
        withNewTrace { delegate.tags(session, query) }

    override suspend fun search(
        session: DatasourceAuthSession,
        query: SearchQuery,
    ): DatasourceResult<PagedResult<MediaItem>> =
        withNewTrace { delegate.search(session, query) }

    override suspend fun findByExternalIds(
        session: DatasourceAuthSession,
        externalIds: Map<ExternalIdSource, String>,
        mediaTypes: Set<MediaType>,
    ): DatasourceResult<PagedResult<MediaItem>> =
        withNewTrace { delegate.findByExternalIds(session, externalIds, mediaTypes) }

    override suspend fun searchResults(
        session: DatasourceAuthSession,
        query: SearchQuery,
    ): DatasourceResult<PagedResult<SearchResult>> =
        withNewTrace { delegate.searchResults(session, query) }

    override suspend fun favorites(
        session: DatasourceAuthSession,
        query: MediaQuery,
    ): DatasourceResult<PagedResult<SearchResult>> =
        withNewTrace { delegate.favorites(session, query) }

    override suspend fun searchSuggestions(
        session: DatasourceAuthSession,
        query: SearchSuggestionQuery,
    ): DatasourceResult<List<SearchSuggestion>> =
        withNewTrace { delegate.searchSuggestions(session, query) }

    override suspend fun searchFilterOptions(
        session: DatasourceAuthSession,
        query: SearchFilterOptionsQuery,
    ): DatasourceResult<SearchFilterOptions> =
        withNewTrace { delegate.searchFilterOptions(session, query) }

    override suspend fun resolveLibraryId(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<LibraryId?> =
        withNewTrace { delegate.resolveLibraryId(session, ref) }

    override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> =
        withNewTrace { delegate.details(session, ref) }

    override suspend fun playbackSeriesContext(
        session: DatasourceAuthSession,
        seriesRef: MediaRef,
    ): DatasourceResult<MediaDetail> =
        withNewTrace { delegate.playbackSeriesContext(session, seriesRef) }

    // P5o.5a：必须覆写批量形态——接口默认实现是逐条循环单条 details，会把一次 Ids= 批量补齐
    // 拆回 N 个单请求，绕开 EmbyDatasource 的批量端点（ADR-0069 §4.4 / §4.8.5a）。
    override suspend fun details(session: DatasourceAuthSession, refs: List<MediaRef>): DatasourceResult<List<MediaDetail>> =
        withNewTrace { delegate.details(session, refs) }

    override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> =
        withNewTrace { delegate.personDetails(session, ref) }

    override suspend fun setFavorite(
        session: DatasourceAuthSession,
        ref: MediaRef,
        favorite: Boolean,
    ): DatasourceResult<Unit> =
        withNewTrace { delegate.setFavorite(session, ref, favorite) }

    override suspend fun playback(
        session: DatasourceAuthSession,
        request: DatasourcePlaybackRequest,
    ): DatasourceResult<DatasourcePlayback> =
        withNewTrace { delegate.playback(session, request) }

    override suspend fun seekPreviewIndex(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<DatasourceSeekPreviewIndex> =
        withNewTrace { delegate.seekPreviewIndex(session, ref) }

    // 只拼 URL、不发请求，故无需 trace（与 playbackReporter 同理）。
    override fun seekPreviewImageUrl(
        session: DatasourceAuthSession,
        ref: MediaRef,
        request: DatasourceSeekPreviewImageRequest,
    ): String? = delegate.seekPreviewImageUrl(session, ref, request)

    // playbackReporter 非 suspend、只构造 reporter 不发请求；上报动作发生在 reporter 的 suspend 方法内，
    // 那里由 EmbyPlaybackReporter 自身包裹 withNewTrace（见该类）。此处仅透传。
    override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? =
        delegate.playbackReporter(session)
}

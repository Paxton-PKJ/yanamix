package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.datasource.api.PlaybackCapability
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchQuery

class EmbyDatasource : MediaDatasource {
    override val identity: DatasourceIdentity = DatasourceIdentity(
        id = DatasourceId("emby"),
        kind = DatasourceKind.MediaServer,
        displayName = "Emby",
    )

    override val capabilities: DatasourceCapabilities = DatasourceCapabilities(
        supportsConnectionTest = true,
        supportsSearch = true,
        supportsPlayback = PlaybackCapability.DirectStreamAndTranscoding,
        supportsPlaybackReporting = true,
    )

    override suspend fun testConnection(serverId: ServerId): DatasourceResult<Unit> =
        unsupported()

    override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> =
        unsupported()

    override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> =
        DatasourceResult.Failure(DatasourceError.InvalidSession("Emby session restore is not implemented yet."))

    override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> =
        unsupported()

    override suspend fun libraries(query: LibraryQuery): DatasourceResult<List<LibrarySummary>> =
        DatasourceResult.Success(emptyList())

    override suspend fun latest(query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
        DatasourceResult.Success(PagedResult(emptyList()))

    override suspend fun browse(query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
        DatasourceResult.Success(PagedResult(emptyList()))

    override suspend fun search(query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> =
        DatasourceResult.Success(PagedResult(emptyList()))

    override suspend fun details(serverId: ServerId, mediaId: MediaId): DatasourceResult<MediaDetail> =
        unsupported()

    override suspend fun playback(serverId: ServerId, mediaId: MediaId): DatasourceResult<DatasourcePlayback> =
        unsupported()

    override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

    private fun unsupported(): DatasourceResult.Failure =
        DatasourceResult.Failure(DatasourceError.Unsupported("Emby datasource is a placeholder and is not implemented yet."))
}

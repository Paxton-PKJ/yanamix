package me.paxton.yanamix.datasource.api

import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchQuery

interface MediaDatasource {
    val identity: DatasourceIdentity

    val capabilities: DatasourceCapabilities

    suspend fun testConnection(serverId: ServerId): DatasourceResult<Unit>

    suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession>

    suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession>

    suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit>

    suspend fun libraries(query: LibraryQuery): DatasourceResult<List<LibrarySummary>>

    suspend fun latest(query: MediaQuery): DatasourceResult<PagedResult<MediaItem>>

    suspend fun browse(query: MediaQuery): DatasourceResult<PagedResult<MediaItem>>

    suspend fun search(query: SearchQuery): DatasourceResult<PagedResult<MediaItem>>

    suspend fun details(serverId: ServerId, mediaId: MediaId): DatasourceResult<MediaDetail>

    suspend fun playback(serverId: ServerId, mediaId: MediaId): DatasourceResult<DatasourcePlayback>

    fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter?
}

package me.paxton.yanamix.datasource.api

import me.paxton.yanamix.domain.id.MediaRef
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

    suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit>

    suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession>

    suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession>

    suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit>

    suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>>

    suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>>

    suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>>

    suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>>

    suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail>

    suspend fun setFavorite(
        session: DatasourceAuthSession,
        ref: MediaRef,
        favorite: Boolean,
    ): DatasourceResult<Unit>

    suspend fun playback(
        session: DatasourceAuthSession,
        request: DatasourcePlaybackRequest,
    ): DatasourceResult<DatasourcePlayback>

    fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter?
}

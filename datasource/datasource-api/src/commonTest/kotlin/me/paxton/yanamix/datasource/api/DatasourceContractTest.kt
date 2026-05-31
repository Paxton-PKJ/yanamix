package me.paxton.yanamix.datasource.api

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery

class DatasourceContractTest {
    @Test
    fun fakeDatasourceCanReturnDomainModels() {
        val datasource = FakeDatasource()
        val serverId = ServerId("server-1")
        val ref = MediaRef(serverId = serverId, mediaId = MediaId("media-1"))

        val browse = runSuspend { datasource.browse(MediaQuery(serverId = serverId)) }
        val detail = runSuspend { datasource.details(ref) }
        val search = runSuspend {
            datasource.search(SearchQuery(serverId = serverId, keyword = "movie"))
        }

        assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(browse)
        assertIs<DatasourceResult.Success<MediaDetail>>(detail)
        assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(search)
        assertEquals("Fake Movie", detail.value.title)
        assertEquals(ref, detail.value.ref)
        assertEquals("12345", detail.value.externalIds[ExternalIdSource.TMDB])
    }

    @Test
    fun fakeDatasourceCanReturnPlaybackInfo() {
        val datasource = FakeDatasource()
        val ref = MediaRef(serverId = ServerId("server-1"), mediaId = MediaId("media-1"))
        val result = runSuspend {
            datasource.playback(ref)
        }

        assertIs<DatasourceResult.Success<DatasourcePlayback>>(result)
        assertEquals(1, result.value.sources.size)
    }

    @Test
    fun unsupportedCapabilityReturnsFailure() {
        val datasource = FakeDatasource()
        val result = runSuspend {
            datasource.authenticate(
                DatasourceAuthRequest(
                    serverId = ServerId("server-1"),
                    serverUrl = "https://example.invalid",
                    username = "user",
                    password = "password",
                ),
            )
        }

        assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(result.error)
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(
            object : Continuation<T> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(result: Result<T>) {
                    outcome = result
                }
            },
        )
        return outcome!!.getOrThrow()
    }

    private class FakeDatasource : MediaDatasource {
        override val identity: DatasourceIdentity = DatasourceIdentity(
            id = DatasourceId("fake"),
            kind = DatasourceKind.MediaServer,
            displayName = "Fake",
        )

        override val capabilities: DatasourceCapabilities = DatasourceCapabilities(
            supportsSearch = true,
            supportsPlayback = PlaybackCapability.DirectStream,
        )

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> =
            DatasourceResult.Success(Unit)

        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> =
            unsupported()

        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> =
            DatasourceResult.Success(session)

        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> =
            DatasourceResult.Success(Unit)

        override suspend fun libraries(query: LibraryQuery): DatasourceResult<List<LibrarySummary>> =
            DatasourceResult.Success(emptyList())

        override suspend fun latest(query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
            browse(query)

        override suspend fun browse(query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
            DatasourceResult.Success(PagedResult(listOf(fakeItem(query.serverId))))

        override suspend fun search(query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> =
            DatasourceResult.Success(PagedResult(listOf(fakeItem(query.serverId))))

        override suspend fun details(ref: MediaRef): DatasourceResult<MediaDetail> =
            DatasourceResult.Success(
                MediaDetail(
                    ref = ref,
                    title = "Fake Movie",
                    type = MediaType.Movie,
                    runtime = 90.minutes,
                    externalIds = mapOf(ExternalIdSource.TMDB to "12345"),
                ),
            )

        override suspend fun playback(ref: MediaRef): DatasourceResult<DatasourcePlayback> =
            DatasourceResult.Success(
                DatasourcePlayback(
                    serverId = ref.serverId,
                    mediaId = ref.mediaId,
                    duration = 90.minutes,
                    sources = listOf(
                        DatasourcePlaybackSource(
                            id = "source-1",
                            uri = "https://example.invalid/video.mp4",
                            delivery = PlaybackDelivery.Direct,
                            container = "mp4",
                        ),
                    ),
                ),
            )

        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun fakeItem(serverId: ServerId): MediaItem = MediaItem(
            ref = MediaRef(serverId = serverId, mediaId = MediaId("media-1")),
            title = "Fake Movie",
            type = MediaType.Movie,
        )

        private fun unsupported(): DatasourceResult.Failure =
            DatasourceResult.Failure(DatasourceError.Unsupported("Unsupported by fake datasource."))
    }
}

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
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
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

        val session = DatasourceAuthSession(
            sessionId = "session-1",
            serverId = serverId,
            user = DatasourceUser(me.paxton.yanamix.domain.id.UserId("user-1"), "Demo"),
            authState = DatasourceAuthState.Authenticated,
            accessToken = "token-1",
        )

        val browse = runSuspend { datasource.browse(session, MediaQuery(serverId = serverId)) }
        val watchHistory = runSuspend { datasource.watchHistory(session, MediaQuery(serverId = serverId)) }
        val detail = runSuspend { datasource.details(session, ref) }
        val search = runSuspend {
            datasource.search(session, SearchQuery(serverId = serverId, keyword = "movie"))
        }

        assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(browse)
        assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(watchHistory)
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
        val request = DatasourcePlaybackRequest(
            ref = ref,
            profile = DatasourcePlaybackProfile(
                containers = setOf(DatasourceMediaContainer.Mkv, DatasourceMediaContainer.Mp4),
                video = DatasourceVideoPlaybackCapabilities(
                    decoders = setOf(DatasourceVideoDecoder.H264, DatasourceVideoDecoder.Hevc10Bit),
                ),
                audio = DatasourceAudioPlaybackCapabilities(
                    decoders = setOf(DatasourceAudioCodec.Aac, DatasourceAudioCodec.Dts, DatasourceAudioCodec.Flac),
                ),
                subtitles = DatasourceSubtitlePlaybackCapabilities(
                    profiles = setOf(
                        DatasourceSubtitleProfile(
                            DatasourceSubtitleFormat.Pgs,
                            setOf(DatasourceSubtitleDelivery.Embedded),
                        ),
                    ),
                ),
                network = DatasourceNetworkPlaybackCapabilities(
                    protocols = setOf(DatasourceStreamingProtocol.Http, DatasourceStreamingProtocol.Hls),
                    supportsCustomHttpHeaders = true,
                    supportsRangeSeek = true,
                ),
            ),
        )
        val result = runSuspend {
            datasource.playback(
                DatasourceAuthSession(
                    sessionId = "session-1",
                    serverId = ref.serverId,
                    user = DatasourceUser(me.paxton.yanamix.domain.id.UserId("user-1"), "Demo"),
                    authState = DatasourceAuthState.Authenticated,
                    accessToken = "token-1",
                ),
                request,
            )
        }

        assertIs<DatasourceResult.Success<DatasourcePlayback>>(result)
        assertEquals(1, result.value.sources.size)
        assertEquals(request, datasource.playbackRequests.single())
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

    @Test
    fun collectionCountsDefaultsToUnsupported() {
        val result = runSuspend {
            FakeDatasource().collectionCounts(
                DatasourceAuthSession(
                    sessionId = "session-1",
                    serverId = ServerId("server-1"),
                    serverUrl = "https://example.test",
                    user = DatasourceUser(me.paxton.yanamix.domain.id.UserId("user-1"), "Demo"),
                    authState = DatasourceAuthState.Authenticated,
                    accessToken = "token-1",
                ),
            )
        }

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.Unsupported>(failure.error)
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

        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> =
            DatasourceResult.Success(emptyList())

        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
            browse(session, query)

        override suspend fun watchHistory(
            session: DatasourceAuthSession,
            query: MediaQuery,
        ): DatasourceResult<PagedResult<MediaItem>> =
            DatasourceResult.Success(PagedResult(listOf(fakeItem(query.serverId))))

        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
            DatasourceResult.Success(PagedResult(listOf(fakeItem(query.serverId))))

        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> =
            DatasourceResult.Success(emptyList())

        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> =
            DatasourceResult.Success(PagedResult(listOf(fakeItem(query.serverId))))

        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> =
            DatasourceResult.Success(
                MediaDetail(
                    ref = ref,
                    title = "Fake Movie",
                    type = MediaType.Movie,
                    runtime = 90.minutes,
                    externalIds = mapOf(ExternalIdSource.TMDB to "12345"),
                ),
            )

        override suspend fun personDetails(
            session: DatasourceAuthSession,
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DatasourceResult<me.paxton.yanamix.domain.media.PersonDetail> =
            DatasourceResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))

        val playbackRequests = mutableListOf<DatasourcePlaybackRequest>()

        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> {
            playbackRequests += request
            val ref = request.ref
            return DatasourceResult.Success(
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
        }

        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        override suspend fun setFavorite(
            session: DatasourceAuthSession,
            ref: MediaRef,
            favorite: Boolean,
        ): DatasourceResult<Unit> = DatasourceResult.Success(Unit)

        private fun fakeItem(serverId: ServerId): MediaItem = MediaItem(
            ref = MediaRef(serverId = serverId, mediaId = MediaId("media-1")),
            title = "Fake Movie",
            type = MediaType.Movie,
        )

        private fun unsupported(): DatasourceResult.Failure =
            DatasourceResult.Failure(DatasourceError.Unsupported("Unsupported by fake datasource."))
    }
}

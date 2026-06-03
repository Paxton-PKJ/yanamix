package me.paxton.yanamix.data.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourcePlaybackSource
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStartReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.playback.resolver.DefaultPlaybackResolver
import me.paxton.yanamix.playback.session.DefaultPlaybackSessionManager
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities

class RealPlaybackUseCaseTest {
    private val serverId = ServerId("server-1")
    private val mediaRef = MediaRef(serverId, MediaId("media-1"))

    @Test
    fun prepareRestoresSessionResolvesMediaAndCreatesPreparedSessionWithoutStartReport() = runTest {
        val reporter = RecordingReporter()
        val datasource = FakePlaybackDatasource(reporter = reporter)
        val useCase = useCase(datasource)

        val result = useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false))

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(result).value
        assertEquals("media-1", prepared.media.id)
        assertEquals("source-1", prepared.media.sources.single().id)
        assertEquals("Authorization", prepared.media.sources.single().requiredHttpHeaders.keys.single())
        assertEquals(null, prepared.resumePosition)
        assertEquals(1, datasource.playbackCalls)
        assertEquals("token-1", datasource.playbackSessions.single().accessToken)
        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.progresses.size)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun prepareWithResumeUsesWatchedStatePositionFromDetails() = runTest {
        val resumePosition = PlaybackPosition(position = 90.seconds, duration = 10.minutes)
        val datasource = FakePlaybackDatasource(
            detail = MediaDetail(
                ref = mediaRef,
                title = "Movie",
                type = MediaType.Movie,
                watchedState = WatchedState(serverId, UserId("user-1"), mediaRef.mediaId, WatchStatus.InProgress, resumePosition),
            ),
        )
        val useCase = useCase(datasource)

        val result = useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true))

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(result).value
        assertEquals(resumePosition, prepared.resumePosition)
        assertEquals(1, datasource.detailsCalls)
    }

    @Test
    fun prepareWithoutStoredSessionReturnsAuthenticationExpired() = runTest {
        val useCase = useCase(
            datasource = FakePlaybackDatasource(),
            writeSession = false,
        )

        val result = useCase.prepare(PlaybackPrepareRequest(mediaRef))

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.AuthenticationExpired>(failure.error)
    }

    @Test
    fun datasourcePlaybackFailureMapsToTypedPlaybackError() = runTest {
        val useCase = useCase(
            FakePlaybackDatasource(
                playbackResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("offline", cause = "network down")),
            ),
        )

        val result = useCase.prepare(PlaybackPrepareRequest(mediaRef))

        val failure = assertIs<DomainResult.Failure>(result)
        val error = assertIs<PlaybackError.NetworkFailure>(failure.error)
        assertEquals("network down", error.cause)
    }

    @Test
    fun resolverFailureIsReturnedAsTypedResolverFailure() = runTest {
        val useCase = useCase(FakePlaybackDatasource(playback = playback(sources = emptyList())))

        val result = useCase.prepare(PlaybackPrepareRequest(mediaRef))

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ResolverFailure>(failure.error)
    }

    @Test
    fun startedProgressAndCompletedForwardToSessionManagerReporter() = runTest {
        val reporter = RecordingReporter()
        val useCase = useCase(FakePlaybackDatasource(reporter = reporter))
        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(useCase.prepare(PlaybackPrepareRequest(mediaRef))).value

        assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(prepared.session, 5.seconds))
        assertIs<DomainResult.Success<Unit>>(useCase.reportProgress(prepared.session, 40.seconds))
        assertIs<DomainResult.Success<Unit>>(useCase.reportCompleted(prepared.session, 10.minutes))

        assertEquals(5.seconds, reporter.starts.single().position)
        assertEquals(40.seconds, reporter.progresses.single().position)
        assertEquals(10.minutes, reporter.stops.single().position)
        assertEquals("play-session-1", reporter.starts.single().playSessionId)
        assertEquals("media-source-1", reporter.progresses.single().mediaSourceId)
        assertEquals(0, reporter.watchStates.size)
    }

    @Test
    fun reporterFailureIsExposedThroughEventForwarding() = runTest {
        val reporter = RecordingReporter(
            progressResult = DatasourceResult.Failure(DatasourceError.ResponseFailure("server failed", statusCode = 500)),
        )
        val useCase = useCase(FakePlaybackDatasource(reporter = reporter))
        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(useCase.prepare(PlaybackPrepareRequest(mediaRef))).value
        assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(prepared.session, 1.seconds))

        val result = useCase.reportProgress(prepared.session, 2.seconds)

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ResponseFailure>(failure.error)
    }

    private suspend fun useCase(
        datasource: MediaDatasource,
        writeSession: Boolean = true,
    ): RealPlaybackUseCase {
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        if (writeSession) writeStoredSession(settingsStore, tokenStore)
        return RealPlaybackUseCase(
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            resolver = DefaultPlaybackResolver(),
            sessionManager = DefaultPlaybackSessionManager { me.paxton.yanamix.domain.id.PlaybackSessionId("session-1") },
            playerFactory = FakeMediaPlayerFactory(),
        )
    }

    private suspend fun writeStoredSession(
        settingsStore: SettingsStore,
        tokenStore: TokenStore,
    ) {
        settingsStore.writeString(
            "emby.servers",
            """
            {"servers":[{"id":"server-1","baseUrl":"https://example.test","session":{"sessionId":"session-1","userId":"user-1","userName":"Demo"}}]}
            """.trimIndent(),
        )
        tokenStore.write(RealServerRepository.tokenKey(serverId), "token-1")
    }

    private fun playback(
        sources: List<DatasourcePlaybackSource> = listOf(source()),
    ): DatasourcePlayback = DatasourcePlayback(
        serverId = serverId,
        mediaId = mediaRef.mediaId,
        duration = 10.minutes,
        playSessionId = "play-session-1",
        sources = sources,
    )

    private fun source(): DatasourcePlaybackSource = DatasourcePlaybackSource(
        id = "source-1",
        uri = "https://media.example.invalid/media-1.mp4",
        delivery = PlaybackDelivery.Direct,
        container = "mp4",
        mediaSourceId = "media-source-1",
        requiredHttpHeaders = mapOf("Authorization" to "MediaBrowser Token=placeholder"),
    )

    private inner class FakePlaybackDatasource(
        private val playback: DatasourcePlayback = playback(),
        private val playbackResult: DatasourceResult<DatasourcePlayback> = DatasourceResult.Success(playback),
        private val detail: MediaDetail = MediaDetail(ref = mediaRef, title = "Movie", type = MediaType.Movie),
        private val reporter: DatasourcePlaybackReporter? = RecordingReporter(),
    ) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()
        var playbackCalls = 0
        var detailsCalls = 0
        val playbackSessions = mutableListOf<DatasourceAuthSession>()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unsupported()
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unsupported()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
            detailsCalls += 1
            return DatasourceResult.Success(detail)
        }
        override suspend fun playback(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<DatasourcePlayback> {
            playbackCalls += 1
            playbackSessions += session
            return playbackResult
        }
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = reporter

        private fun <T> unsupported(): DatasourceResult<T> = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private class RecordingReporter(
        private val startResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
        private val progressResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
        private val stopResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
    ) : DatasourcePlaybackReporter {
        val starts = mutableListOf<PlaybackStartReport>()
        val progresses = mutableListOf<PlaybackProgressReport>()
        val stops = mutableListOf<PlaybackStopReport>()
        val watchStates = mutableListOf<WatchStateReport>()

        override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
            starts += report
            return startResult
        }

        override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> {
            progresses += report
            return progressResult
        }

        override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> {
            stops += report
            return stopResult
        }

        override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> {
            watchStates += report
            return DatasourceResult.Success(Unit)
        }
    }

    private class FakeMediaPlayerFactory : MediaPlayerFactory {
        override val capabilities: PlayerCapabilities = PlayerCapabilities(
            supportsMultipleAudioTracks = true,
            supportsMultipleSubtitleTracks = true,
            supportsExternalSubtitles = true,
            supportsSourceSelection = true,
        )
        override suspend fun createPlayer(): MediaPlayer = error("not needed")
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }
}
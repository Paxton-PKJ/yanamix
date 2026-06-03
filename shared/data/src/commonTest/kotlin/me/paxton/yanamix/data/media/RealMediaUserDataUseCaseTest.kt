package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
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
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStartReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class RealMediaUserDataUseCaseTest {
    private val serverId = ServerId("server-1")
    private val mediaRef = MediaRef(serverId, MediaId("media-1"))

    @Test
    fun markWatchedWritesPlayedItemWithoutPlaybackSession() = runTest {
        val reporter = RecordingReporter()
        val datasource = FakeDatasource(reporter = reporter)
        val useCase = useCase(datasource)

        val result = useCase.markWatched(mediaRef)

        assertIs<DomainResult.Success<Unit>>(result)
        val report = reporter.watchStates.single()
        assertEquals(serverId, report.serverId)
        assertEquals("user-1", report.userId.value)
        assertEquals(mediaRef.mediaId, report.mediaId)
        assertEquals(WatchStatus.Watched, report.status)
        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.progresses.size)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun markUnwatchedWritesUnplayedItemWithoutPlaybackSession() = runTest {
        val reporter = RecordingReporter()
        val useCase = useCase(FakeDatasource(reporter = reporter))

        val result = useCase.markUnwatched(mediaRef)

        assertIs<DomainResult.Success<Unit>>(result)
        assertEquals(WatchStatus.Unwatched, reporter.watchStates.single().status)
    }

    @Test
    fun missingStoredSessionReturnsUnauthorized() = runTest {
        val useCase = useCase(
            datasource = FakeDatasource(),
            writeSession = false,
        )

        val result = useCase.markWatched(mediaRef)

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<DomainError.Unauthorized>(failure.error)
    }

    @Test
    fun missingReporterReturnsUnsupported() = runTest {
        val useCase = useCase(FakeDatasource(reporter = null))

        val result = useCase.markWatched(mediaRef)

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<DomainError.Unsupported>(failure.error)
    }

    @Test
    fun reporterFailureIsExposed() = runTest {
        val reporter = RecordingReporter(
            watchStateResult = DatasourceResult.Failure(DatasourceError.ResponseFailure("server failed", statusCode = 500)),
        )
        val useCase = useCase(FakeDatasource(reporter = reporter))

        val result = useCase.markUnwatched(mediaRef)

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<DomainError.ExternalFailure>(failure.error)
        assertEquals(WatchStatus.Unwatched, reporter.watchStates.single().status)
    }

    private suspend fun useCase(
        datasource: MediaDatasource,
        writeSession: Boolean = true,
    ): RealMediaUserDataUseCase {
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        if (writeSession) writeStoredSession(settingsStore, tokenStore)
        return RealMediaUserDataUseCase(
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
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

    private class FakeDatasource(
        private val reporter: DatasourcePlaybackReporter? = RecordingReporter(),
    ) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unsupported()
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unsupported()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> = unsupported()
        override suspend fun playback(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<DatasourcePlayback> = unsupported()
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = reporter

        private fun <T> unsupported(): DatasourceResult<T> = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private class RecordingReporter(
        private val watchStateResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
    ) : DatasourcePlaybackReporter {
        val starts = mutableListOf<PlaybackStartReport>()
        val progresses = mutableListOf<PlaybackProgressReport>()
        val stops = mutableListOf<PlaybackStopReport>()
        val watchStates = mutableListOf<WatchStateReport>()

        override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
            starts += report
            return DatasourceResult.Success(Unit)
        }

        override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> {
            progresses += report
            return DatasourceResult.Success(Unit)
        }

        override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> {
            stops += report
            return DatasourceResult.Success(Unit)
        }

        override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> {
            watchStates += report
            return watchStateResult
        }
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
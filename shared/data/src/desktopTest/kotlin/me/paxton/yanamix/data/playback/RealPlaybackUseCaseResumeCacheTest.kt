package me.paxton.yanamix.data.playback

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.sync.PendingOperationInput
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.sync.PendingProgressPayload
import me.paxton.yanamix.data.sync.PendingStopPayload
import me.paxton.yanamix.data.sync.decodePendingProgressPayload
import me.paxton.yanamix.data.sync.decodePendingStopPayload
import me.paxton.yanamix.data.sync.enqueueProgress
import me.paxton.yanamix.data.sync.enqueueStop
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.playback.resolver.DefaultPlaybackResolver
import me.paxton.yanamix.playback.session.DefaultPlaybackSessionManager
import me.paxton.yanamix.playback.testing.FakePlaybackReporter
import me.paxton.yanamix.playback.testing.PlaybackTestMediaPlayerFactory
import me.paxton.yanamix.playback.testing.datasourcePlaybackFixture
import me.paxton.yanamix.playback.testing.directPlaybackSourceFixture
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider

class RealPlaybackUseCaseResumeCacheTest {
    private val serverId = ServerId("server-1")
    private val userId = UserId("user-1")
    private val mediaId = MediaId("media-1")
    private val mediaRef = MediaRef(serverId, mediaId)

    @Test
    fun prepareWithResumeUsesLocalEffectivePendingOrInFlightProgressOverOlderRemotePosition() = runTest {
        val (driver, cache) = inMemoryCache()
        try {
            val store = PendingOperationStore(cache)
            val useCase = createUseCase(
                cache = cache,
                remotePosition = PlaybackPosition(position = 2.minutes, duration = 30.minutes),
            )

            // 1. Pending SetProgress overrides older remote position.
            store.enqueueProgress(
                me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                    serverId = serverId,
                    userId = userId,
                    mediaId = mediaId,
                    position = 11.minutes,
                    duration = 30.minutes,
                    mediaSourceId = "source-1",
                ),
            )
            val fromPendingProgress = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
            ).value
            assertEquals(11.minutes, fromPendingProgress.resumePosition?.position)

            // 2. Pending / InFlight ReportStop overrides both remote position and earlier SetProgress.
            val stopRow = store.enqueueStop(
                report = me.paxton.yanamix.datasource.api.PlaybackStopReport(
                    serverId = serverId,
                    userId = userId,
                    mediaId = mediaId,
                    position = 19.minutes,
                    duration = 30.minutes,
                    playSessionId = "play-1",
                    mediaSourceId = "source-1",
                ),
                clientPlaybackSessionId = "client-session-1",
            )
            store.markInFlight(stopRow.id)
            val fromInFlightStop = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
            ).value
            assertEquals(19.minutes, fromInFlightStop.resumePosition?.position)
        } finally {
            driver.close()
        }
    }

    @Test
    fun prepareWithResumeReturnsNullWhenNewerPendingSetWatchedSupersedesLocalProgress() = runTest {
        val (driver, cache) = inMemoryCache()
        try {
            val store = PendingOperationStore(cache)
            val useCase = createUseCase(
                cache = cache,
                remotePosition = PlaybackPosition(position = 7.minutes, duration = 30.minutes),
            )

            store.enqueueStop(
                report = me.paxton.yanamix.datasource.api.PlaybackStopReport(
                    serverId = serverId,
                    userId = userId,
                    mediaId = mediaId,
                    position = 14.minutes,
                    duration = 30.minutes,
                    mediaSourceId = "source-1",
                ),
                clientPlaybackSessionId = "client-session-2",
            )
            store.enqueue(
                PendingOperationInput(
                    serverId = serverId.value,
                    userId = userId.value,
                    entityId = mediaId.value,
                    kind = PendingOperationKind.SetWatched,
                    payload = "true",
                ),
            )

            val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
            ).value
            assertNull(
                prepared.resumePosition,
                "A newer pending SetWatched supersedes earlier progress and must not resume from stale remote position",
            )
        } finally {
            driver.close()
        }
    }

    @Test
    fun prepareWithResumeFallsBackToRemotePositionWhenNoLocalPendingOverlayExists() = runTest {
        val (driver, cache) = inMemoryCache()
        try {
            val useCase = createUseCase(
                cache = cache,
                remotePosition = PlaybackPosition(position = 4.minutes + 30.seconds, duration = 30.minutes),
            )
            val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
            ).value
            assertEquals(4.minutes + 30.seconds, prepared.resumePosition?.position)
        } finally {
            driver.close()
        }
    }

    @Test
    fun prepareWithResumeFallsBackToRemotePositionWhenPendingPlaybackPayloadIsMalformed() = runTest {
        val remotePosition = PlaybackPosition(position = 6.minutes, duration = 30.minutes)
        val malformedCases = listOf(
            PendingOperationKind.SetProgress.name to """{"positionMs":120""",
            PendingOperationKind.SetProgress.name to "{}",
            PendingOperationKind.SetProgress.name to "",
            PendingOperationKind.ReportStop.name to """{"positionMs":120""",
            PendingOperationKind.ReportStop.name to "{}",
            PendingOperationKind.ReportStop.name to "",
        )
        for ((index, case) in malformedCases.withIndex()) {
            val (opKind, payload) = case
            val (driver, cache) = inMemoryCache()
            try {
                cache.pendingOperationQueries.insert(
                    server_id = serverId.value,
                    user_id = userId.value,
                    entity_id = mediaId.value,
                    op_kind = opKind,
                    payload = payload,
                    coalesce_key = "malformed-$index",
                    created_at_epoch_ms = 1_000L + index,
                    updated_at_epoch_ms = 1_000L + index,
                )
                val useCase = createUseCase(
                    cache = cache,
                    remotePosition = remotePosition,
                )
                val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
                    useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
                ).value
                assertEquals(
                    remotePosition,
                    prepared.resumePosition,
                    "Expected fallback to remotePosition for $opKind payload='$payload'",
                )

                // A subsequent healthy row still overrides the remote position normally.
                val store = PendingOperationStore(cache)
                store.enqueueProgress(
                    me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                        serverId = serverId,
                        userId = userId,
                        mediaId = mediaId,
                        position = 13.minutes,
                        duration = 30.minutes,
                        mediaSourceId = "source-1",
                    ),
                )
                val afterHealthy = assertIs<DomainResult.Success<PreparedPlayback>>(
                    useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
                ).value
                assertEquals(13.minutes, afterHealthy.resumePosition?.position)
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun prepareWithResumeFallsBackToRemotePositionWhenDecodablePendingPlaybackPayloadIsAllNull() = runTest {
        val remotePosition = PlaybackPosition(position = 6.minutes, duration = 30.minutes)
        val allNullProgressPayload = Json.encodeToString(
            PendingProgressPayload(
                positionMs = null,
                durationMs = null,
                lastPlayedEpochMs = null,
            ),
        )
        val allNullStopPayload = Json.encodeToString(
            PendingStopPayload(
                positionMs = null,
                durationMs = null,
                lastPlayedEpochMs = null,
            ),
        )
        // Confirm both payloads decode cleanly with all three playback values null (unlike missing-field "{}").
        val decodedProgress = decodePendingProgressPayload(allNullProgressPayload)
        assertNull(decodedProgress.positionMs)
        assertNull(decodedProgress.durationMs)
        assertNull(decodedProgress.lastPlayedEpochMs)
        val decodedStop = decodePendingStopPayload(allNullStopPayload)
        assertNull(decodedStop.positionMs)
        assertNull(decodedStop.durationMs)
        assertNull(decodedStop.lastPlayedEpochMs)

        val allNullCases = listOf(
            PendingOperationKind.SetProgress.name to allNullProgressPayload,
            PendingOperationKind.ReportStop.name to allNullStopPayload,
        )
        for ((index, case) in allNullCases.withIndex()) {
            val (opKind, payload) = case
            val (driver, cache) = inMemoryCache()
            try {
                cache.pendingOperationQueries.insert(
                    server_id = serverId.value,
                    user_id = userId.value,
                    entity_id = mediaId.value,
                    op_kind = opKind,
                    payload = payload,
                    coalesce_key = "all-null-$index",
                    created_at_epoch_ms = 1_000L + index,
                    updated_at_epoch_ms = 1_000L + index,
                )
                val useCase = createUseCase(
                    cache = cache,
                    remotePosition = remotePosition,
                )
                val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
                    useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
                ).value
                assertEquals(
                    remotePosition,
                    prepared.resumePosition,
                    "Expected fallback to remotePosition for decodable all-null $opKind payload",
                )

                // A newer SetWatched still supersedes the all-null progress/stop row.
                val store = PendingOperationStore(cache)
                store.enqueue(
                    PendingOperationInput(
                        serverId = serverId.value,
                        userId = userId.value,
                        entityId = mediaId.value,
                        kind = PendingOperationKind.SetWatched,
                        payload = "Watched",
                    ),
                )
                val afterWatched = assertIs<DomainResult.Success<PreparedPlayback>>(
                    useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
                ).value
                assertNull(
                    afterWatched.resumePosition,
                    "A newer pending SetWatched must supersede an all-null $opKind row",
                )
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun prepareWithResumeKeepsNewerSetWatchedPrecedenceOverMalformedPendingProgress() = runTest {
        val (driver, cache) = inMemoryCache()
        try {
            cache.pendingOperationQueries.insert(
                server_id = serverId.value,
                user_id = userId.value,
                entity_id = mediaId.value,
                op_kind = PendingOperationKind.SetProgress.name,
                payload = """{"positionMs":""",
                coalesce_key = "malformed-before-watched",
                created_at_epoch_ms = 1_000L,
                updated_at_epoch_ms = 1_000L,
            )
            val store = PendingOperationStore(cache)
            store.enqueue(
                PendingOperationInput(
                    serverId = serverId.value,
                    userId = userId.value,
                    entityId = mediaId.value,
                    kind = PendingOperationKind.SetWatched,
                    payload = "Watched",
                ),
            )
            val useCase = createUseCase(
                cache = cache,
                remotePosition = PlaybackPosition(position = 8.minutes, duration = 30.minutes),
            )
            val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
            ).value
            assertNull(prepared.resumePosition)
        } finally {
            driver.close()
        }
    }

    private suspend fun createUseCase(
        cache: YanamixCache,
        remotePosition: PlaybackPosition?,
    ): RealPlaybackUseCase {
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        settings.writeString(
            "emby.servers",
            """
            {"servers":[{"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"session-1","userId":"user-1","userName":"Demo"}}]}
            """.trimIndent(),
        )
        tokens.write(RealServerRepository.tokenKey(serverId), "token-1")
        return RealPlaybackUseCase(
            datasource = ResumeTestDatasource(
                mediaRef = mediaRef,
                remotePosition = remotePosition,
            ),
            settingsStore = settings,
            systemLanguageProvider = object : SystemLanguageProvider {
                override fun currentLanguageTag(): String = "en-US"
            },
            tokenStore = tokens,
            resolver = DefaultPlaybackResolver(),
            sessionManager = DefaultPlaybackSessionManager(),
            playerFactory = PlaybackTestMediaPlayerFactory(),
            trackSelectionRepository = RealTrackSelectionRepository(settings),
            cache = cache,
        )
    }

    private fun inMemoryCache(): Pair<JdbcSqliteDriver, YanamixCache> {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        return driver to YanamixCache(driver)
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

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class ResumeTestDatasource(
        private val mediaRef: MediaRef,
        private val remotePosition: PlaybackPosition?,
    ) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> =
            DatasourceResult.Success(Unit)

        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> =
            unsupported()

        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> =
            DatasourceResult.Success(session)

        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> =
            DatasourceResult.Success(Unit)

        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> =
            unsupported()

        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
            unsupported()

        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
            unsupported()

        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> =
            unsupported()

        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> =
            unsupported()

        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> =
            DatasourceResult.Success(
                MediaDetail(
                    ref = mediaRef,
                    title = "Sample",
                    type = MediaType.Movie,
                    watchedState = WatchedState(
                        serverId = mediaRef.serverId,
                        userId = UserId("user-1"),
                        mediaId = mediaRef.mediaId,
                        status = if (remotePosition != null) WatchStatus.InProgress else WatchStatus.Unwatched,
                        position = remotePosition,
                    ),
                ),
            )

        override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> =
            unsupported()

        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> =
            unsupported()

        override suspend fun playback(session: DatasourceAuthSession, request: DatasourcePlaybackRequest): DatasourceResult<DatasourcePlayback> =
            DatasourceResult.Success(
                datasourcePlaybackFixture(
                    sources = listOf(
                        directPlaybackSourceFixture(
                            id = "source-1",
                            uri = "https://media.example.invalid/media-1.mp4",
                            mediaSourceId = "source-1",
                        ),
                    ),
                    duration = 30.minutes,
                ),
            )

        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter =
            FakePlaybackReporter()

        private fun <T> unsupported(): DatasourceResult<T> =
            DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }
}

package me.paxton.yanamix.data.playback

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.media.CachingMediaRepository
import me.paxton.yanamix.data.media.RealDataChangeBus
import me.paxton.yanamix.data.media.SharedScopeMediaGc
import me.paxton.yanamix.data.server.AuthSessionLifecycle
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackSource
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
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
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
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
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.playback.resolver.DefaultPlaybackResolver
import me.paxton.yanamix.playback.session.DefaultPlaybackSessionManager
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
class RealPlaybackSeriesDetailCacheIntegrationTest {
    private val serverId = ServerId("server-1")
    private val seriesId = MediaId("series-1")
    private val seriesRef = MediaRef(serverId, seriesId)
    private val ep1Ref = MediaRef(serverId, MediaId("ep-1"))
    private val ep2Ref = MediaRef(serverId, MediaId("ep-2"))
    private val ep3Ref = MediaRef(serverId, MediaId("ep-3"))

    @Test
    fun realCachingMediaRepositoryRespectsTtlAndInvalidationDuringPlaybackPrepare() = runTest {
        val ttlMs = 12 * 60 * 60 * 1000L
        var nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            writeSession(settingsStore, tokenStore, sessionId = "session-1", userId = "user-1", token = "token-1")

            var currentSeries = MediaDetail(
                ref = seriesRef,
                title = "Series V1",
                type = MediaType.Series,
                episodes = listOf(
                    EpisodeSummary(id = ep1Ref.mediaId, title = "Episode 1", seasonNumber = 1, episodeNumber = 1),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(MediaDetail(ref = ep1Ref, title = "Episode 1", type = MediaType.Episode, seriesId = seriesId))
                        ep2Ref -> DatasourceResult.Success(MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId))
                        seriesRef -> DatasourceResult.Success(currentSeries)
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                cacheMaxAgeMs = ttlMs,
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            // Cold start populates SQLite CachedMediaDetail at t = 10_000.
            val first = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)),
            ).value
            assertEquals("Series V1", first.media.episodeContext?.seriesTitle)
            assertEquals(1, datasource.detailCallsFor(seriesRef))

            // Within TTL: warm switch reuses SQLite cache with zero extra series calls.
            nowMs += ttlMs - 1L
            val second = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
            ).value
            assertEquals("Series V1", second.media.episodeContext?.seriesTitle)
            assertEquals(1, datasource.detailCallsFor(seriesRef))

            // Past TTL: even though ep-2 is in cache, CachingMediaRepository.readFresh treats it as stale.
            currentSeries = currentSeries.copy(
                title = "Series V2",
                episodes = currentSeries.episodes + EpisodeSummary(
                    id = MediaId("ep-3"),
                    title = "Episode 3",
                    seasonNumber = 1,
                    episodeNumber = 3,
                ),
            )
            nowMs += 1L
            val third = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
            ).value
            assertEquals("Series V2", third.media.episodeContext?.seriesTitle)
            assertEquals(3, third.media.episodeContext?.episodes?.size)
            assertEquals(2, datasource.detailCallsFor(seriesRef))

            // Explicit cache invalidation clears SQLite CachedMediaDetail and forces refetch.
            lifecycle.invalidateUser(serverId, UserId("user-1"))
            currentSeries = currentSeries.copy(title = "Series V3")
            val fourth = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
            ).value
            assertEquals("Series V3", fourth.media.episodeContext?.seriesTitle)
            assertEquals(3, datasource.detailCallsFor(seriesRef))
        } finally {
            driver.close()
        }
    }

    @Test
    fun realCachingMediaRepositoryPreventsCrossAccountMixingWhenAccountSwitchesInFlight() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            val userA = UserId("user-a")
            val userB = UserId("user-b")

            val userASeries = MediaDetail(
                ref = seriesRef,
                title = "Series User A",
                type = MediaType.Series,
                episodes = listOf(
                    EpisodeSummary(id = ep1Ref.mediaId, title = "Episode 1", seasonNumber = 1, episodeNumber = 1),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )
            val userBSeries = MediaDetail(
                ref = seriesRef,
                title = "Series User B",
                type = MediaType.Series,
                episodes = listOf(
                    EpisodeSummary(
                        id = ep1Ref.mediaId,
                        title = "Episode 1",
                        seasonNumber = 1,
                        episodeNumber = 1,
                        watchedState = WatchedState(serverId, userB, ep1Ref.mediaId, WatchStatus.Watched),
                    ),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )

            val playbackGate = CompletableDeferred<Unit>()
            val episodeGate = CompletableDeferred<Unit>()
            var gateArmed = false
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { session, ref ->
                    if (gateArmed && ref == ep2Ref) episodeGate.await()
                    when (ref) {
                        ep2Ref -> DatasourceResult.Success(MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId))
                        seriesRef -> DatasourceResult.Success(if (session.user.id == userA) userASeries else userBSeries)
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
                onPlayback = {
                    if (gateArmed) playbackGate.await()
                },
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            // Seed SQLite CachedMediaDetail with a fresh row for User B.
            writeSession(settingsStore, tokenStore, sessionId = "session-b", userId = userB.value, token = "token-b")
            assertIs<DomainResult.Success<MediaDetail>>(repository.details(seriesRef))
            assertEquals("Series User B", repository.readFresh(seriesRef, userB)?.title)
            assertNull(repository.readFresh(seriesRef, userA))

            // Switch to User A and start prepare(ep-2) with playback + episode detail paused in flight.
            writeSession(settingsStore, tokenStore, sessionId = "session-a", userId = userA.value, token = "token-a")
            gateArmed = true
            val inFlight = async { useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)) }
            testScheduler.runCurrent()

            // Switch active account back to User B while User A's prepare is in flight!
            writeSession(settingsStore, tokenStore, sessionId = "session-b", userId = userB.value, token = "token-b")
            playbackGate.complete(Unit)
            episodeGate.complete(Unit)

            val failure = assertIs<DomainResult.Failure>(inFlight.await())
            assertIs<PlaybackError.AuthenticationExpired>(
                failure.error,
                "Stale User A prepare must fail instead of installing a session after switching to User B",
            )

            // During flight User A still fetched only with User A's originating session (never User B's).
            assertEquals(userA, datasource.detailSessionsFor(seriesRef).last().user.id)

            // Real MediaCacheWrites.writeCachedDetail must reject User A's post-switch write-back.
            assertNull(repository.readFresh(seriesRef, userA), "User A series must not be written after switching to User B")
            val userBCached = repository.readFresh(seriesRef, userB)
            assertEquals("Series User B", userBCached?.title, "User B cached series must remain intact")
            assertEquals(WatchStatus.Watched, userBCached?.episodes?.get(0)?.watchedState?.status)
        } finally {
            driver.close()
        }
    }

    @Test
    fun realCachingMediaRepositoryRejectsStaleSeriesWriteBackWhenCacheClearedInFlight() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            val user1 = UserId("user-1")
            writeSession(settingsStore, tokenStore, sessionId = "session-1", userId = user1.value, token = "token-1")

            var currentSeries = MediaDetail(
                ref = seriesRef,
                title = "Series Pre-Clear",
                type = MediaType.Series,
                episodes = listOf(
                    EpisodeSummary(id = ep1Ref.mediaId, title = "Episode 1", seasonNumber = 1, episodeNumber = 1),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )
            val seriesGate = CompletableDeferred<Unit>()
            var gateArmed = true
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    if (gateArmed && ref == seriesRef) seriesGate.await()
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(MediaDetail(ref = ep1Ref, title = "Episode 1", type = MediaType.Episode, seriesId = seriesId))
                        ep2Ref -> DatasourceResult.Success(MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId))
                        seriesRef -> DatasourceResult.Success(currentSeries)
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            val inFlight = async { useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)) }
            testScheduler.runCurrent()

            // Clear user cache while series fetch is in flight, then let the pre-clear response resolve.
            assertEquals(1, datasource.detailCallsFor(seriesRef))
            lifecycle.invalidateUser(serverId, user1)
            seriesGate.complete(Unit)

            val first = assertIs<DomainResult.Success<PreparedPlayback>>(inFlight.await()).value
            assertEquals("Series Pre-Clear", first.media.episodeContext?.seriesTitle)
            assertNull(
                repository.readFresh(seriesRef, user1),
                "Pre-clear series response must not repopulate CachedMediaDetail after invalidateUser",
            )

            // Switching episodes after cache clear must fetch the post-clear series and cache it.
            gateArmed = false
            currentSeries = currentSeries.copy(title = "Series Post-Clear")
            val second = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
            ).value
            assertEquals("Series Post-Clear", second.media.episodeContext?.seriesTitle)
            assertEquals(2, datasource.detailCallsFor(seriesRef))
            assertEquals("Series Post-Clear", repository.readFresh(seriesRef, user1)?.title)
        } finally {
            driver.close()
        }
    }

    @Test
    fun realCachingMediaRepositoryHandlesExpiredCacheEpisodeSwitchAccountSwitchAndCacheClearInterleaving() = runTest {
        val ttlMs = 12 * 60 * 60 * 1000L
        var nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            val userA = UserId("user-a")
            val userB = UserId("user-b")

            val userASeriesV1 = MediaDetail(
                ref = seriesRef,
                title = "Series User A V1",
                type = MediaType.Series,
                episodes = listOf(
                    EpisodeSummary(id = ep1Ref.mediaId, title = "Episode 1", seasonNumber = 1, episodeNumber = 1),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )
            val userASeriesV2 = userASeriesV1.copy(title = "Series User A V2")
            val userBSeries = MediaDetail(
                ref = seriesRef,
                title = "Series User B",
                type = MediaType.Series,
                episodes = listOf(
                    EpisodeSummary(
                        id = ep1Ref.mediaId,
                        title = "Episode 1",
                        seasonNumber = 1,
                        episodeNumber = 1,
                        watchedState = WatchedState(serverId, userB, ep1Ref.mediaId, WatchStatus.Watched),
                    ),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )

            var userASeries = userASeriesV1
            val userASeriesGate = CompletableDeferred<Unit>()
            var pauseUserASeries = false
            val reporter = RecordingPlaybackReporter()
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { session, ref ->
                    if (pauseUserASeries && session.user.id == userA && ref == seriesRef) {
                        userASeriesGate.await()
                    }
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(
                            MediaDetail(
                                ref = ep1Ref,
                                title = "Episode 1",
                                type = MediaType.Episode,
                                seriesId = seriesId,
                                watchedState = if (session.user.id == userB) {
                                    WatchedState(serverId, userB, ep1Ref.mediaId, WatchStatus.Watched)
                                } else {
                                    null
                                },
                            ),
                        )
                        ep2Ref -> DatasourceResult.Success(
                            MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId),
                        )
                        seriesRef -> DatasourceResult.Success(
                            if (session.user.id == userA) userASeries else userBSeries,
                        )
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
                reporter = reporter,
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                cacheMaxAgeMs = ttlMs,
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            // 1. User A cold-starts ep-1 and populates CachedMediaDetail at t = 10_000.
            writeSession(settingsStore, tokenStore, sessionId = "session-a", userId = userA.value, token = "token-a")
            val userAFirst = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)),
            ).value
            assertEquals("Series User A V1", userAFirst.media.episodeContext?.seriesTitle)
            assertEquals("Series User A V1", repository.readFresh(seriesRef, userA)?.title)

            // 2. Expire User A's cache, then switch to ep-2 so User A starts a fresh series fetch.
            nowMs += ttlMs
            userASeries = userASeriesV2
            pauseUserASeries = true
            val staleUserAPrepare = async { useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)) }
            testScheduler.runCurrent()
            assertEquals(listOf(userA, userA), datasource.detailSessionsFor(seriesRef).map { it.user.id })

            // 3. Interleave cache clear + account switch to User B + User B cold start and warm episode switch.
            lifecycle.invalidateUser(serverId, userA)
            writeSession(settingsStore, tokenStore, sessionId = "session-b", userId = userB.value, token = "token-b")
            val userBFirst = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)),
            ).value
            assertNotEquals(userAFirst.session, userBFirst.session, "Distinct sessions must have distinct IDs")
            assertEquals("Series User B", userBFirst.media.episodeContext?.seriesTitle)
            assertEquals(true, userBFirst.media.episodeContext?.episodes?.get(0)?.watched)

            val userBWarmSwitch = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
            ).value
            assertNotEquals(userBFirst.session, userBWarmSwitch.session, "Distinct prepares must produce distinct session IDs")
            assertEquals("Series User B", userBWarmSwitch.media.episodeContext?.seriesTitle)
            assertEquals(1, userBWarmSwitch.media.episodeContext?.currentIndex)
            assertEquals(listOf(userA, userA, userB), datasource.detailSessionsFor(seriesRef).map { it.user.id })

            // Start User B's active playback BEFORE releasing User A's stale in-flight request.
            assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(userBWarmSwitch.session, 5.seconds))
            val userBStartReport = reporter.starts.single()
            assertEquals(userB, userBStartReport.userId)
            assertEquals(ep2Ref.mediaId, userBStartReport.mediaId)

            // 4. Release User A's stale in-flight series fetch after User B is actively playing.
            userASeriesGate.complete(Unit)
            val staleUserAFailure = assertIs<DomainResult.Failure>(staleUserAPrepare.await())
            assertIs<PlaybackError.AuthenticationExpired>(
                staleUserAFailure.error,
                "Late User A prepare must fail and must not install or return a usable session",
            )

            // 5. BEFORE any next prepare: verify User B was NOT stopped and still owns progress/completion reporting.
            assertTrue(
                reporter.stops.isEmpty(),
                "Late User A prepare must NOT stop active User B session",
            )
            assertIs<DomainResult.Success<Unit>>(
                useCase.reportProgress(
                    session = userBWarmSwitch.session,
                    position = 30.seconds,
                    reason = PlaybackProgressReason.Checkpoint,
                    isPaused = false,
                ),
            )
            val progressReport = reporter.progresses.single()
            assertEquals(userB, progressReport.userId)
            assertEquals(ep2Ref.mediaId, progressReport.mediaId)
            assertEquals(userBStartReport.playSessionId, progressReport.playSessionId)

            assertIs<DomainResult.Success<Unit>>(
                useCase.reportCompleted(userBWarmSwitch.session, 24.minutes),
            )
            val completedStopReport = reporter.stops.single()
            assertEquals(userB, completedStopReport.userId)
            assertEquals(ep2Ref.mediaId, completedStopReport.mediaId)
            assertEquals(userBStartReport.playSessionId, completedStopReport.playSessionId)

            // 6. Verify User A's stale request neither wrote back to User A nor polluted User B.
            assertNull(repository.readFresh(seriesRef, userA), "Stale User A request must not write back after clear + switch")
            val userBCached = repository.readFresh(seriesRef, userB)
            assertEquals("Series User B", userBCached?.title)
            assertEquals(WatchStatus.Watched, userBCached?.episodes?.get(0)?.watchedState?.status)

            // User B switching back to ep-1 still reuses User B's intact cache with zero extra series fetches.
            val userBReturnSwitch = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)),
            ).value
            assertEquals("Series User B", userBReturnSwitch.media.episodeContext?.seriesTitle)
            assertEquals(true, userBReturnSwitch.media.episodeContext?.episodes?.get(0)?.watched)
            assertEquals(listOf(userA, userA, userB), datasource.detailSessionsFor(seriesRef).map { it.user.id })
        } finally {
            driver.close()
        }
    }

    @Test
    fun realCachingMediaRepositoryPreventsLateSameAccountEpisodeSwitchFromReplacingActiveSession() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            val userA = UserId("user-a")
            writeSession(settingsStore, tokenStore, sessionId = "session-a", userId = userA.value, token = "token-a")

            val series = MediaDetail(
                ref = seriesRef,
                title = "Series User A",
                type = MediaType.Series,
                episodes = listOf(
                    EpisodeSummary(id = ep1Ref.mediaId, title = "Episode 1", seasonNumber = 1, episodeNumber = 1),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )
            val ep1Gate = CompletableDeferred<Unit>()
            val reporter = RecordingPlaybackReporter()
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    if (ref == ep1Ref) ep1Gate.await()
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(MediaDetail(ref = ep1Ref, title = "Episode 1", type = MediaType.Episode, seriesId = seriesId))
                        ep2Ref -> DatasourceResult.Success(MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId))
                        seriesRef -> DatasourceResult.Success(series)
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
                reporter = reporter,
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            // Same account starts ep-1 (paused in flight), then rapidly switches to ep-2.
            val staleEp1Prepare = async { useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)) }
            testScheduler.runCurrent()

            val activeEp2 = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
            ).value
            assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(activeEp2.session, 10.seconds))
            val ep2StartReport = reporter.starts.single()
            assertEquals(ep2Ref.mediaId, ep2StartReport.mediaId)

            // Release late ep-1 prepare: it must NOT stop or replace active ep-2.
            ep1Gate.complete(Unit)
            val staleEp1Failure = assertIs<DomainResult.Failure>(staleEp1Prepare.await())
            assertIs<PlaybackError.MissingSession>(staleEp1Failure.error)

            assertTrue(reporter.stops.isEmpty(), "Late ep-1 prepare must not stop active ep-2 session")
            assertIs<DomainResult.Success<Unit>>(
                useCase.reportProgress(activeEp2.session, 45.seconds, PlaybackProgressReason.Checkpoint, isPaused = false),
            )
            assertEquals(ep2StartReport.playSessionId, reporter.progresses.single().playSessionId)
            assertIs<DomainResult.Success<Unit>>(useCase.reportCompleted(activeEp2.session, 24.minutes))
            assertEquals(ep2StartReport.playSessionId, reporter.stops.single().playSessionId)
        } finally {
            driver.close()
        }
    }

    @Test
    fun realCachingMediaRepositoryPreventsCacheClearWindowBetweenCanCommitAndTransaction() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            val user1 = UserId("user-1")
            writeSession(settingsStore, tokenStore, sessionId = "session-1", userId = user1.value, token = "token-1")

            var currentSeries = MediaDetail(
                ref = seriesRef,
                title = "Series Pre-Clear",
                type = MediaType.Series,
                watchedState = WatchedState(serverId, user1, seriesId, WatchStatus.InProgress),
                episodes = listOf(
                    EpisodeSummary(
                        id = ep1Ref.mediaId,
                        title = "Episode 1",
                        seasonNumber = 1,
                        episodeNumber = 1,
                        watchedState = WatchedState(serverId, user1, ep1Ref.mediaId, WatchStatus.Watched),
                    ),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(
                            MediaDetail(
                                ref = ep1Ref,
                                title = "Episode 1",
                                type = MediaType.Episode,
                                seriesId = seriesId,
                                watchedState = WatchedState(serverId, user1, ep1Ref.mediaId, WatchStatus.Watched),
                            ),
                        )
                        ep2Ref -> DatasourceResult.Success(
                            MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId),
                        )
                        seriesRef -> DatasourceResult.Success(currentSeries)
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            // Pause the writer AFTER it passed readSession + outer canCommit() inside cacheWriteMutex,
            // right before acquiring the shared SqlCacheLifecycle mutation lock / entering cache.transaction.
            val writerReachedTransactionBoundary = CompletableDeferred<Unit>()
            val allowWriterContinue = CompletableDeferred<Unit>()
            lifecycle.onBeforeWriterAcquireMutationLock = {
                writerReachedTransactionBoundary.complete(Unit)
                allowWriterContinue.await()
            }

            val prepareJob = async { useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)) }
            writerReachedTransactionBoundary.await()

            // Run cache clear to completion while the writer is paused right between outer canCommit() and transaction.
            lifecycle.invalidateUser(serverId, user1)
            allowWriterContinue.complete(Unit)

            // Same account, no newer playback request -> playback itself must still succeed even though cache write was rejected.
            val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(prepareJob.await()).value
            assertEquals("Series Pre-Clear", prepared.media.episodeContext?.seriesTitle)

            // Both CachedMediaDetail and CachedMediaUserState MUST have zero stale rows after clear.
            val remainingDetails = cache.cachedMediaDetailQueries
                .selectByScope(serverId.value, user1.value)
                .executeAsList()
            val remainingUserStates = cache.cachedMediaUserStateQueries
                .selectByMediaIds(
                    serverId.value,
                    user1.value,
                    listOf(seriesId.value, ep1Ref.mediaId.value, ep2Ref.mediaId.value),
                )
                .executeAsList()
            assertEquals(0, remainingDetails.size, "CachedMediaDetail must remain empty after clear")
            assertEquals(0, remainingUserStates.size, "CachedMediaUserState must remain empty after clear")
            assertNull(repository.readFresh(seriesRef, user1))

            // A subsequent request must be able to backfill both tables cleanly.
            lifecycle.onBeforeWriterAcquireMutationLock = null
            currentSeries = currentSeries.copy(title = "Series Post-Clear")
            val postClear = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
            ).value
            assertEquals("Series Post-Clear", postClear.media.episodeContext?.seriesTitle)
            assertEquals("Series Post-Clear", repository.readFresh(seriesRef, user1)?.title)
            val backfilledDetails = cache.cachedMediaDetailQueries
                .selectByScope(serverId.value, user1.value)
                .executeAsList()
            val backfilledUserStates = cache.cachedMediaUserStateQueries
                .selectByMediaIds(
                    serverId.value,
                    user1.value,
                    listOf(seriesId.value, ep1Ref.mediaId.value, ep2Ref.mediaId.value),
                )
                .executeAsList()
            assertEquals(1, backfilledDetails.size, "New request must backfill CachedMediaDetail")
            assertEquals(3, backfilledUserStates.size, "New request must backfill CachedMediaUserState")
        } finally {
            driver.close()
        }
    }

    @Test
    fun sameAccountPreparePausedInInitialSessionReadDoesNotReplaceNewerActiveSession() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val firstReadStarted = CompletableDeferred<Unit>()
            val releaseFirstRead = CompletableDeferred<Unit>()
            var pausedFirstRead = false
            val settingsStore = MemorySettingsStore(
                onReadString = { key ->
                    if (!pausedFirstRead && key == "emby.servers") {
                        pausedFirstRead = true
                        firstReadStarted.complete(Unit)
                        releaseFirstRead.await()
                    }
                },
            )
            val tokenStore = MemoryTokenStore()
            val userA = UserId("user-a")
            writeSession(settingsStore, tokenStore, sessionId = "session-a", userId = userA.value, token = "token-a")

            val series = MediaDetail(
                ref = seriesRef,
                title = "Series User A",
                type = MediaType.Series,
                episodes = listOf(
                    EpisodeSummary(id = ep1Ref.mediaId, title = "Episode 1", seasonNumber = 1, episodeNumber = 1),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )
            val reporter = RecordingPlaybackReporter()
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(MediaDetail(ref = ep1Ref, title = "Episode 1", type = MediaType.Episode, seriesId = seriesId))
                        ep2Ref -> DatasourceResult.Success(MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId))
                        seriesRef -> DatasourceResult.Success(series)
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
                reporter = reporter,
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            // 1. Start A on User A, paused in its very first SettingsStore.readString (before readSession returns).
            val requestA = async { useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)) }
            firstReadStarted.await()

            // 2. Start B on the same account: B finishes readSession, prepare, and reportStarted.
            val preparedB = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
            ).value
            assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(preparedB.session, 15.seconds))
            val startB = reporter.starts.single()
            assertEquals(ep2Ref.mediaId, startB.mediaId)

            // 3. Release A: A must NOT receive a higher sequence or replace/stop active B.
            releaseFirstRead.complete(Unit)
            val failureA = assertIs<DomainResult.Failure>(requestA.await())
            assertIs<PlaybackError.MissingSession>(
                failureA.error,
                "Earlier request A paused before readSession returned must be superseded by B",
            )

            assertTrue(reporter.stops.isEmpty(), "Superseded request A must not stop active session B")
            assertIs<DomainResult.Success<Unit>>(
                useCase.reportProgress(preparedB.session, 45.seconds, PlaybackProgressReason.Checkpoint, isPaused = false),
            )
            assertEquals(startB.playSessionId, reporter.progresses.single().playSessionId)
            assertEquals(ep2Ref.mediaId, reporter.progresses.single().mediaId)

            assertIs<DomainResult.Success<Unit>>(useCase.reportCompleted(preparedB.session, 24.minutes))
            assertEquals(startB.playSessionId, reporter.stops.single().playSessionId)
            assertEquals(ep2Ref.mediaId, reporter.stops.single().mediaId)
        } finally {
            driver.close()
        }
    }

    @Test
    fun accountSwitchDuringCloseForReplacementRejectsStaleSessionInstall() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            val userA = UserId("user-a")
            val userB = UserId("user-b")
            writeSession(settingsStore, tokenStore, sessionId = "session-a", userId = userA.value, token = "token-a")

            val series = MediaDetail(
                ref = seriesRef,
                title = "Series Shared",
                type = MediaType.Series,
                episodes = listOf(
                    EpisodeSummary(id = ep1Ref.mediaId, title = "Episode 1", seasonNumber = 1, episodeNumber = 1),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )
            val stopEntered = CompletableDeferred<Unit>()
            val releaseStop = CompletableDeferred<Unit>()
            var pauseNextStop = false
            val reporter = RecordingPlaybackReporter(
                onStop = {
                    if (pauseNextStop) {
                        pauseNextStop = false
                        stopEntered.complete(Unit)
                        releaseStop.await()
                    }
                },
            )
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(MediaDetail(ref = ep1Ref, title = "Episode 1", type = MediaType.Episode, seriesId = seriesId))
                        ep2Ref -> DatasourceResult.Success(MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId))
                        seriesRef -> DatasourceResult.Success(series)
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
                reporter = reporter,
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            // 1. Start active session S0 on User A.
            val session0 = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)),
            ).value
            assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(session0.session, 10.seconds))

            // 2. Start prepare A (ep-2) on User A and suspend inside closeForReplacement(S0).
            pauseNextStop = true
            val prepareA = async { useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)) }
            stopEntered.await()

            // 3. Switch account to User B while closeForReplacement(S0) is suspended.
            writeSession(settingsStore, tokenStore, sessionId = "session-b", userId = userB.value, token = "token-b")
            releaseStop.complete(Unit)

            // 4. A must NOT return a usable session after account switch during closeForReplacement.
            val failureA = assertIs<DomainResult.Failure>(prepareA.await())
            assertIs<PlaybackError.AuthenticationExpired>(
                failureA.error,
                "Prepare A must fail with AuthenticationExpired when account switches during closeForReplacement",
            )
            assertEquals(1, reporter.stops.size, "Only S0 should have been stopped")
            assertEquals(ep1Ref.mediaId, reporter.stops.single().mediaId)
        } finally {
            driver.close()
        }
    }

    @Test
    fun newerPrepareDuringCloseForReplacementSucceedsWithoutWaitingAndRejectsSupersededPrepare() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            val userA = UserId("user-a")
            writeSession(settingsStore, tokenStore, sessionId = "session-a", userId = userA.value, token = "token-a")

            val series = MediaDetail(
                ref = seriesRef,
                title = "Series User A",
                type = MediaType.Series,
                episodes = listOf(
                    EpisodeSummary(id = ep1Ref.mediaId, title = "Episode 1", seasonNumber = 1, episodeNumber = 1),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                    EpisodeSummary(id = ep3Ref.mediaId, title = "Episode 3", seasonNumber = 1, episodeNumber = 3),
                ),
            )
            val stopS0Entered = CompletableDeferred<Unit>()
            val releaseStopS0 = CompletableDeferred<Unit>()
            var pauseStopForS0 = false
            val reporter = RecordingPlaybackReporter(
                onStop = { report ->
                    if (pauseStopForS0 && report.mediaId == ep1Ref.mediaId) {
                        pauseStopForS0 = false
                        stopS0Entered.complete(Unit)
                        releaseStopS0.await()
                    }
                },
            )
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(MediaDetail(ref = ep1Ref, title = "Episode 1", type = MediaType.Episode, seriesId = seriesId))
                        ep2Ref -> DatasourceResult.Success(MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId))
                        ep3Ref -> DatasourceResult.Success(MediaDetail(ref = ep3Ref, title = "Episode 3", type = MediaType.Episode, seriesId = seriesId))
                        seriesRef -> DatasourceResult.Success(series)
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
                reporter = reporter,
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            // 1. Start active session S0 (ep-1).
            val session0 = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)),
            ).value
            assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(session0.session, 10.seconds))

            // 2. Start prepare A (ep-2) which suspends in closeForReplacement(S0).
            pauseStopForS0 = true
            val prepareA = async { useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)) }
            stopS0Entered.await()

            // 3. While A is STILL suspended in remote reportStop(S0), start newer request B (ep-3).
            // B must NOT block on A's remote stop (no lock held across remote wait).
            val prepareBJob = async { useCase.prepare(PlaybackPrepareRequest(ep3Ref, resume = false)) }
            testScheduler.runCurrent()
            assertTrue(
                prepareBJob.isCompleted,
                "Newer prepare B must not block waiting on A's remote closeForReplacement(S0)",
            )
            val preparedB = assertIs<DomainResult.Success<PreparedPlayback>>(prepareBJob.await()).value
            assertNotEquals(session0.session, preparedB.session)
            assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(preparedB.session, 20.seconds))
            val startB = reporter.starts.last()
            assertEquals(ep3Ref.mediaId, startB.mediaId)

            // 4. Now release A's closeForReplacement(S0): A must fail and must NOT replace or clear B.
            releaseStopS0.complete(Unit)
            val failureA = assertIs<DomainResult.Failure>(prepareA.await())
            assertIs<PlaybackError.MissingSession>(
                failureA.error,
                "Superseded prepare A must fail after closeForReplacement instead of returning a usable session",
            )
            assertEquals(
                listOf(ep1Ref.mediaId),
                reporter.stops.map { it.mediaId },
                "Only S0 should be stopped (once); active B must NOT be stopped",
            )

            // 5. Active B must still accept progress and completion reports cleanly.
            assertIs<DomainResult.Success<Unit>>(
                useCase.reportProgress(preparedB.session, 50.seconds, PlaybackProgressReason.Checkpoint, isPaused = false),
            )
            assertEquals(startB.playSessionId, reporter.progresses.single().playSessionId)
            assertEquals(ep3Ref.mediaId, reporter.progresses.single().mediaId)

            assertIs<DomainResult.Success<Unit>>(useCase.reportCompleted(preparedB.session, 24.minutes))
            assertEquals(startB.playSessionId, reporter.stops.last().playSessionId)
            assertEquals(ep3Ref.mediaId, reporter.stops.last().mediaId)
        } finally {
            driver.close()
        }
    }

    @Test
    fun staleSeriesDetailResponseV1DoesNotOverwriteNewerV2WhenSupersededOnSameAccount() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            val userA = UserId("user-a")
            writeSession(settingsStore, tokenStore, sessionId = "session-a", userId = userA.value, token = "token-a")

            val seriesV1 = MediaDetail(
                ref = seriesRef,
                title = "Series V1 (Stale)",
                type = MediaType.Series,
                watchedState = WatchedState(serverId, userA, seriesId, WatchStatus.Unwatched),
                episodes = listOf(
                    EpisodeSummary(
                        id = ep1Ref.mediaId,
                        title = "Episode 1 V1",
                        seasonNumber = 1,
                        episodeNumber = 1,
                        watchedState = WatchedState(serverId, userA, ep1Ref.mediaId, WatchStatus.Unwatched),
                    ),
                    EpisodeSummary(
                        id = ep2Ref.mediaId,
                        title = "Episode 2 V1",
                        seasonNumber = 1,
                        episodeNumber = 2,
                        watchedState = WatchedState(serverId, userA, ep2Ref.mediaId, WatchStatus.Unwatched),
                    ),
                ),
            )
            val seriesV2 = MediaDetail(
                ref = seriesRef,
                title = "Series V2 (Fresh)",
                type = MediaType.Series,
                watchedState = WatchedState(serverId, userA, seriesId, WatchStatus.InProgress),
                episodes = listOf(
                    EpisodeSummary(
                        id = ep1Ref.mediaId,
                        title = "Episode 1 V2",
                        seasonNumber = 1,
                        episodeNumber = 1,
                        watchedState = WatchedState(serverId, userA, ep1Ref.mediaId, WatchStatus.Watched),
                    ),
                    EpisodeSummary(
                        id = ep2Ref.mediaId,
                        title = "Episode 2 V2",
                        seasonNumber = 1,
                        episodeNumber = 2,
                        watchedState = WatchedState(
                            serverId = serverId,
                            userId = userA,
                            mediaId = ep2Ref.mediaId,
                            status = WatchStatus.InProgress,
                            position = PlaybackPosition(position = 120.seconds, duration = 24.minutes),
                        ),
                    ),
                    EpisodeSummary(
                        id = ep3Ref.mediaId,
                        title = "Episode 3 V2",
                        seasonNumber = 1,
                        episodeNumber = 3,
                        watchedState = WatchedState(serverId, userA, ep3Ref.mediaId, WatchStatus.Unwatched),
                    ),
                ),
            )

            val seriesV1Entered = CompletableDeferred<Unit>()
            val releaseSeriesV1 = CompletableDeferred<Unit>()
            var seriesFetchCount = 0
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(MediaDetail(ref = ep1Ref, title = "Episode 1", type = MediaType.Episode, seriesId = seriesId))
                        ep2Ref -> DatasourceResult.Success(MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId))
                        seriesRef -> {
                            val call = ++seriesFetchCount
                            if (call == 1) {
                                seriesV1Entered.complete(Unit)
                                releaseSeriesV1.await()
                                DatasourceResult.Success(seriesV1)
                            } else {
                                DatasourceResult.Success(seriesV2)
                            }
                        }
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            // 1. Request A fetches full series detail and suspends on stale response V1.
            val prepareA = async { useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)) }
            seriesV1Entered.await()

            // 2. Request B on the same account (no cache clear!) prepares ep-2 and writes fresher V2.
            val preparedB = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
            ).value
            assertEquals("Series V2 (Fresh)", preparedB.media.episodeContext?.seriesTitle)
            assertEquals(3, preparedB.media.episodeContext?.episodes?.size)

            // 3. Release stale V1 for A: A fails with MissingSession AND must NOT overwrite V2 in SQLite.
            releaseSeriesV1.complete(Unit)
            val failureA = assertIs<DomainResult.Failure>(prepareA.await())
            assertIs<PlaybackError.MissingSession>(failureA.error)

            val cachedDetail = repository.readFresh(seriesRef, userA)
            assertEquals("Series V2 (Fresh)", cachedDetail?.title, "Stale V1 must not overwrite V2 in CachedMediaDetail")
            assertEquals(
                listOf(ep1Ref.mediaId, ep2Ref.mediaId, ep3Ref.mediaId),
                cachedDetail?.episodes?.map { it.id },
                "Stale V1 must not overwrite V2 episode list in CachedMediaDetail",
            )
            assertEquals(WatchStatus.Watched, cachedDetail?.episodes?.get(0)?.watchedState?.status)
            assertEquals(WatchStatus.InProgress, cachedDetail?.episodes?.get(1)?.watchedState?.status)

            val userStates = cache.cachedMediaUserStateQueries
                .selectByMediaIds(
                    serverId.value,
                    userA.value,
                    listOf(seriesId.value, ep1Ref.mediaId.value, ep2Ref.mediaId.value),
                )
                .executeAsList()
                .associateBy { it.media_id }
            assertEquals(WatchStatus.InProgress.name, userStates[seriesId.value]?.watched_status)
            assertEquals(WatchStatus.Watched.name, userStates[ep1Ref.mediaId.value]?.watched_status)
            assertEquals(WatchStatus.InProgress.name, userStates[ep2Ref.mediaId.value]?.watched_status)
            assertEquals(120_000L, userStates[ep2Ref.mediaId.value]?.playback_position_ms)
        } finally {
            driver.close()
        }
    }

    @Test
    fun accountSwitchOrCredentialRotationAtMutationLockBoundaryRejectsStaleWriteWithoutCacheClear() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            val userA = UserId("user-a")
            val userB = UserId("user-b")

            val series = MediaDetail(
                ref = seriesRef,
                title = "Series User A Stale",
                type = MediaType.Series,
                watchedState = WatchedState(serverId, userA, seriesId, WatchStatus.InProgress),
                episodes = listOf(
                    EpisodeSummary(
                        id = ep1Ref.mediaId,
                        title = "Episode 1",
                        seasonNumber = 1,
                        episodeNumber = 1,
                        watchedState = WatchedState(serverId, userA, ep1Ref.mediaId, WatchStatus.Watched),
                    ),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(
                            MediaDetail(
                                ref = ep1Ref,
                                title = "Episode 1",
                                type = MediaType.Episode,
                                seriesId = seriesId,
                                watchedState = WatchedState(serverId, userA, ep1Ref.mediaId, WatchStatus.Watched),
                            ),
                        )
                        seriesRef -> DatasourceResult.Success(series)
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            // Sub-case 1: Switch account to User B at mutation lock boundary WITHOUT clearing cache.
            writeSession(settingsStore, tokenStore, sessionId = "session-a-1", userId = userA.value, token = "token-a-1")
            val pausedForAccountSwitch = CompletableDeferred<Unit>()
            val resumeAfterAccountSwitch = CompletableDeferred<Unit>()
            lifecycle.onBeforeWriterAcquireMutationLock = {
                pausedForAccountSwitch.complete(Unit)
                resumeAfterAccountSwitch.await()
            }
            val switchJob = async { useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)) }
            pausedForAccountSwitch.await()
            writeSession(settingsStore, tokenStore, sessionId = "session-b-1", userId = userB.value, token = "token-b-1")
            resumeAfterAccountSwitch.complete(Unit)

            val switchFailure = assertIs<DomainResult.Failure>(switchJob.await())
            assertIs<PlaybackError.AuthenticationExpired>(switchFailure.error)
            assertEquals(
                0,
                cache.cachedMediaDetailQueries.selectByScope(serverId.value, userA.value).executeAsList().size,
                "CachedMediaDetail must reject write after account switch at mutation lock boundary",
            )
            assertEquals(
                0,
                cache.cachedMediaUserStateQueries.selectByMediaIds(
                    serverId.value,
                    userA.value,
                    listOf(seriesId.value, ep1Ref.mediaId.value, ep2Ref.mediaId.value),
                ).executeAsList().size,
                "CachedMediaUserState must reject write after account switch at mutation lock boundary",
            )

            // Sub-case 2: Rotate credentials on the SAME account User A at mutation lock boundary WITHOUT clearing cache.
            writeSession(settingsStore, tokenStore, sessionId = "session-a-2", userId = userA.value, token = "token-a-2")
            val pausedForCredentialRotation = CompletableDeferred<Unit>()
            val resumeAfterCredentialRotation = CompletableDeferred<Unit>()
            lifecycle.onBeforeWriterAcquireMutationLock = {
                pausedForCredentialRotation.complete(Unit)
                resumeAfterCredentialRotation.await()
            }
            val rotationJob = async { useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)) }
            pausedForCredentialRotation.await()
            writeSession(settingsStore, tokenStore, sessionId = "session-a-3", userId = userA.value, token = "token-a-3")
            resumeAfterCredentialRotation.complete(Unit)

            val rotationFailure = assertIs<DomainResult.Failure>(rotationJob.await())
            assertIs<PlaybackError.AuthenticationExpired>(rotationFailure.error)
            assertEquals(
                0,
                cache.cachedMediaDetailQueries.selectByScope(serverId.value, userA.value).executeAsList().size,
                "CachedMediaDetail must reject write after same-account credential rotation at mutation lock boundary",
            )
            assertEquals(
                0,
                cache.cachedMediaUserStateQueries.selectByMediaIds(
                    serverId.value,
                    userA.value,
                    listOf(seriesId.value, ep1Ref.mediaId.value, ep2Ref.mediaId.value),
                ).executeAsList().size,
                "CachedMediaUserState must reject write after same-account credential rotation at mutation lock boundary",
            )
        } finally {
            driver.close()
        }
    }

    @Test
    fun reviewTokenSampledBeforeLastInstallCheckIsObsolete() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val authSessionLifecycle = AuthSessionLifecycle()
            val settingsStore = MemorySettingsStore()
            val memoryTokenStore = MemoryTokenStore()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var tokenReadCount = 0
            val tokenStore = object : TokenStore by memoryTokenStore {
                override suspend fun read(key: String): String? {
                    val result = memoryTokenStore.read(key)
                    tokenReadCount += 1
                    // Pause the 3rd token read (initial read, pre-install check, post-install check)
                    // AFTER sampling User A's token, before returning to caller.
                    if (tokenReadCount == 3) {
                        entered.complete(Unit)
                        release.await()
                    }
                    return result
                }
            }
            val userA = UserId("user-a")
            val userB = UserId("user-b")
            val movieRef = MediaRef(serverId, MediaId("movie-1"))
            writeSession(
                settingsStore,
                memoryTokenStore,
                sessionId = "session-a",
                userId = userA.value,
                token = "token-a",
                authSessionLifecycle = authSessionLifecycle,
            )

            val reporter = RecordingPlaybackReporter()
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    when (ref) {
                        movieRef -> DatasourceResult.Success(
                            MediaDetail(ref = movieRef, title = "Movie 1", type = MediaType.Movie),
                        )
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
                reporter = reporter,
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
                authSessionLifecycle = authSessionLifecycle,
            )
            val useCase = createUseCase(
                datasource = datasource,
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                seriesDetailCache = repository,
                authSessionLifecycle = authSessionLifecycle,
            )

            val prepareA = async { useCase.prepare(PlaybackPrepareRequest(movieRef, resume = false)) }
            entered.await()

            // Switch from A to B while the 3rd token read has already sampled A's token and is suspended.
            writeSession(
                settingsStore,
                memoryTokenStore,
                sessionId = "session-b",
                userId = userB.value,
                token = "token-b",
                authSessionLifecycle = authSessionLifecycle,
            )
            release.complete(Unit)

            val resultA = prepareA.await()
            val failureA = assertIs<DomainResult.Failure>(
                resultA,
                "prepare must fail when account switched after last token read sampled A",
            )
            assertIs<PlaybackError.AuthenticationExpired>(failureA.error)
            assertTrue(reporter.starts.isEmpty(), "Obsolete User A session must never be installed or started")
        } finally {
            driver.close()
        }
    }

    @Test
    fun reviewTokenSampledWhileHoldingCacheMutexIsObsolete() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val authSessionLifecycle = AuthSessionLifecycle()
            val settingsStore = MemorySettingsStore()
            val memoryTokenStore = MemoryTokenStore()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var pauseNextTokenRead = false
            val tokenStore = object : TokenStore by memoryTokenStore {
                override suspend fun read(key: String): String? {
                    val result = memoryTokenStore.read(key)
                    if (pauseNextTokenRead) {
                        pauseNextTokenRead = false
                        entered.complete(Unit)
                        release.await()
                    }
                    return result
                }
            }
            val userA = UserId("user-a")
            val userB = UserId("user-b")
            writeSession(
                settingsStore,
                memoryTokenStore,
                sessionId = "session-a",
                userId = userA.value,
                token = "token-a",
                authSessionLifecycle = authSessionLifecycle,
            )

            val series = MediaDetail(
                ref = seriesRef,
                title = "Series User A",
                type = MediaType.Series,
                watchedState = WatchedState(serverId, userA, seriesId, WatchStatus.InProgress),
                episodes = listOf(
                    EpisodeSummary(
                        id = ep1Ref.mediaId,
                        title = "Episode 1",
                        seasonNumber = 1,
                        episodeNumber = 1,
                        watchedState = WatchedState(serverId, userA, ep1Ref.mediaId, WatchStatus.Watched),
                    ),
                ),
            )
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(
                            MediaDetail(
                                ref = ep1Ref,
                                title = "Episode 1",
                                type = MediaType.Episode,
                                seriesId = seriesId,
                                watchedState = WatchedState(serverId, userA, ep1Ref.mediaId, WatchStatus.Watched),
                            ),
                        )
                        seriesRef -> DatasourceResult.Success(series)
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
                authSessionLifecycle = authSessionLifecycle,
            )
            val useCase = createUseCase(
                datasource = datasource,
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                seriesDetailCache = repository,
                authSessionLifecycle = authSessionLifecycle,
            )

            // Only arm the token read gate at the mutation lock boundary; actual suspension happens
            // inside MediaCacheWrites.writeCachedDetail while holding the cache write mutex.
            lifecycle.onBeforeWriterAcquireMutationLock = {
                pauseNextTokenRead = true
            }

            val prepareA = async { useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)) }
            entered.await()

            // Switch from A to B while MediaCacheWrites holds cacheWriteMutex and has already sampled A's token.
            writeSession(
                settingsStore,
                memoryTokenStore,
                sessionId = "session-b",
                userId = userB.value,
                token = "token-b",
                authSessionLifecycle = authSessionLifecycle,
            )
            release.complete(Unit)

            val failureA = assertIs<DomainResult.Failure>(prepareA.await())
            assertIs<PlaybackError.AuthenticationExpired>(failureA.error)
            assertEquals(
                0,
                cache.cachedMediaDetailQueries.selectByScope(serverId.value, userA.value).executeAsList().size,
                "CachedMediaDetail must not commit stale A row after account switch during in-lock token read",
            )
            assertEquals(
                0,
                cache.cachedMediaUserStateQueries.selectByMediaIds(
                    serverId.value,
                    userA.value,
                    listOf(seriesId.value, ep1Ref.mediaId.value),
                ).executeAsList().size,
                "CachedMediaUserState must not commit stale A rows after account switch during in-lock token read",
            )
        } finally {
            driver.close()
        }
    }

    @Test
    fun realServerRepositoryLoginAdvancesAuthVersionToRejectObsoleteTokenSnapshot() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val authSessionLifecycle = AuthSessionLifecycle()
            val settingsStore = MemorySettingsStore()
            val memoryTokenStore = MemoryTokenStore()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var tokenReadCount = 0
            val tokenStore = object : TokenStore by memoryTokenStore {
                override suspend fun read(key: String): String? {
                    val result = memoryTokenStore.read(key)
                    tokenReadCount += 1
                    if (tokenReadCount == 3) {
                        entered.complete(Unit)
                        release.await()
                    }
                    return result
                }
            }
            val userA = UserId("user-a")
            val userB = UserId("user-b")
            val movieRef = MediaRef(serverId, MediaId("movie-1"))
            writeSession(
                settingsStore,
                memoryTokenStore,
                sessionId = "session-a",
                userId = userA.value,
                token = "token-a",
                authSessionLifecycle = authSessionLifecycle,
            )

            val reporter = RecordingPlaybackReporter()
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    when (ref) {
                        movieRef -> DatasourceResult.Success(
                            MediaDetail(ref = movieRef, title = "Movie 1", type = MediaType.Movie),
                        )
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
                authProvider = { req ->
                    DatasourceResult.Success(
                        DatasourceAuthSession(
                            sessionId = "session-b",
                            serverId = req.serverId,
                            serverUrl = req.serverUrl,
                            user = DatasourceUser(userB, "User B"),
                            authState = DatasourceAuthState.Authenticated,
                            accessToken = "token-b",
                        ),
                    )
                },
                reporter = reporter,
            )
            val serverRepository = RealServerRepository(
                datasource = datasource,
                settingsStore = settingsStore,
                tokenStore = memoryTokenStore,
                invalidateServerCache = lifecycle::invalidateServer,
                cpuDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
                authSessionLifecycle = authSessionLifecycle,
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
                authSessionLifecycle = authSessionLifecycle,
            )
            val useCase = createUseCase(
                datasource = datasource,
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                seriesDetailCache = repository,
                authSessionLifecycle = authSessionLifecycle,
            )

            val prepareA = async { useCase.prepare(PlaybackPrepareRequest(movieRef, resume = false)) }
            entered.await()

            // Switch account via production RealServerRepository.login (no cache clear, no B prepare).
            val loginResult = serverRepository.login(
                ServerLoginRequest(
                    serverUrl = "https://one.example.test",
                    username = "user-b",
                    password = "synthetic-password-b",
                ),
            )
            assertIs<DomainResult.Success<*>>(loginResult)
            release.complete(Unit)

            val failureA = assertIs<DomainResult.Failure>(prepareA.await())
            assertIs<PlaybackError.AuthenticationExpired>(failureA.error)
            assertTrue(reporter.starts.isEmpty())
        } finally {
            driver.close()
        }
    }

    @Test
    fun reviewPrepareDuringExplicitStopMustNotSendTwoPositions() = runTest {
        val nowMs = 10_000L
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache, storageContext = EmptyCoroutineContext)
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            val userA = UserId("user-a")
            writeSession(settingsStore, tokenStore, sessionId = "session-a", userId = userA.value, token = "token-a")

            val series = MediaDetail(
                ref = seriesRef,
                title = "Series User A",
                type = MediaType.Series,
                episodes = listOf(
                    EpisodeSummary(id = ep1Ref.mediaId, title = "Episode 1", seasonNumber = 1, episodeNumber = 1),
                    EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
                ),
            )
            val firstStopEntered = CompletableDeferred<Unit>()
            val releaseFirstStop = CompletableDeferred<Unit>()
            var stopCallCount = 0
            val reporter = RecordingPlaybackReporter(
                onStop = {
                    stopCallCount += 1
                    if (stopCallCount == 1) {
                        firstStopEntered.complete(Unit)
                        releaseFirstStop.await()
                    }
                },
            )
            val datasource = IntegrationFakeDatasource(
                detailsProvider = { _, ref ->
                    when (ref) {
                        ep1Ref -> DatasourceResult.Success(MediaDetail(ref = ep1Ref, title = "Episode 1", type = MediaType.Episode, seriesId = seriesId))
                        ep2Ref -> DatasourceResult.Success(MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId))
                        seriesRef -> DatasourceResult.Success(series)
                        else -> DatasourceResult.Failure(DatasourceError.Unsupported("missing"))
                    }
                },
                reporter = reporter,
            )
            val repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(driver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = this,
                dataChangeBus = RealDataChangeBus(),
                clock = { nowMs },
                storageContext = EmptyCoroutineContext,
            )
            val useCase = createUseCase(datasource, settingsStore, tokenStore, repository)

            // 1. Start A (ep-1) at 10s.
            val preparedA = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)),
            ).value
            assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(preparedA.session, 10.seconds))

            // 2. Start explicit reportStopped(A, 90s) and pause in the first reporter.reportStop call.
            val explicitStopA = async { useCase.reportStopped(preparedA.session, 90.seconds) }
            firstStopEntered.await()

            // 3. While explicit stop for A is in flight, start prepare(B): B must NOT block on A's HTTP stop.
            val prepareBJob = async { useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)) }
            testScheduler.runCurrent()
            assertTrue(prepareBJob.isCompleted, "New prepare(B) must not stall waiting on A's in-flight explicit stop")
            val preparedB = assertIs<DomainResult.Success<PreparedPlayback>>(prepareBJob.await()).value
            assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(preparedB.session, 5.seconds))

            // 4. Release A's explicit stop and verify A was only stopped ONCE at its authoritative 90s position.
            releaseFirstStop.complete(Unit)
            assertIs<DomainResult.Success<Unit>>(explicitStopA.await())

            val stopsForA = reporter.stops.filter { it.mediaId == ep1Ref.mediaId }.map { it.position }
            assertEquals(
                listOf(90.seconds),
                stopsForA,
                "In-flight explicit stop and concurrent prepare must not send two stop positions for A",
            )
        } finally {
            driver.close()
        }
    }

    private fun createUseCase(
        datasource: MediaDatasource,
        settingsStore: SettingsStore,
        tokenStore: TokenStore,
        seriesDetailCache: PlaybackSeriesDetailCache,
        authSessionLifecycle: AuthSessionLifecycle = AuthSessionLifecycle(),
    ): RealPlaybackUseCase = RealPlaybackUseCase(
        datasource = datasource,
        settingsStore = settingsStore,
        systemLanguageProvider = object : SystemLanguageProvider {
            override fun currentLanguageTag(): String = "en"
        },
        tokenStore = tokenStore,
        resolver = DefaultPlaybackResolver(),
        sessionManager = DefaultPlaybackSessionManager(),
        playerFactory = object : MediaPlayerFactory {
            override val capabilities: PlayerCapabilities = PlayerCapabilities()
            override suspend fun createPlayer(): MediaPlayer = error("Not needed")
        },
        trackSelectionRepository = RealTrackSelectionRepository(settingsStore),
        seriesDetailCache = seriesDetailCache,
        authSessionLifecycle = authSessionLifecycle,
    )

    private suspend fun writeSession(
        settingsStore: SettingsStore,
        tokenStore: TokenStore,
        sessionId: String,
        userId: String,
        token: String,
        authSessionLifecycle: AuthSessionLifecycle? = null,
    ) {
        settingsStore.writeString(
            "emby.servers",
            """
            {"servers":[{"id":"server-1","name":"One","type":"Emby","baseUrl":"https://one.example.test","session":{"sessionId":"$sessionId","userId":"$userId","userName":"Demo"}}]}
            """.trimIndent(),
        )
        tokenStore.write(RealServerRepository.tokenKey(serverId), token)
        authSessionLifecycle?.advance(serverId)
    }

    private class RecordingPlaybackReporter(
        private val onStop: suspend (PlaybackStopReport) -> Unit = {},
    ) : DatasourcePlaybackReporter {
        val starts = mutableListOf<PlaybackStartReport>()
        val progresses = mutableListOf<PlaybackProgressReport>()
        val stops = mutableListOf<PlaybackStopReport>()

        override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
            starts += report
            return DatasourceResult.Success(Unit)
        }

        override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> {
            progresses += report
            return DatasourceResult.Success(Unit)
        }

        override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> {
            onStop(report)
            stops += report
            return DatasourceResult.Success(Unit)
        }

        override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> =
            DatasourceResult.Success(Unit)
    }

    private class IntegrationFakeDatasource(
        private val detailsProvider: suspend (DatasourceAuthSession, MediaRef) -> DatasourceResult<MediaDetail>,
        private val onPlayback: suspend () -> Unit = {},
        private val authProvider: (suspend (DatasourceAuthRequest) -> DatasourceResult<DatasourceAuthSession>)? = null,
        private val reporter: DatasourcePlaybackReporter? = null,
    ) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()
        private val detailHistory = mutableListOf<Pair<MediaRef, DatasourceAuthSession>>()
        private var playbackCounter = 0

        fun detailCallsFor(ref: MediaRef): Int = detailHistory.count { it.first == ref }
        fun detailSessionsFor(ref: MediaRef): List<DatasourceAuthSession> =
            detailHistory.filter { it.first == ref }.map { it.second }

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> =
            authProvider?.invoke(request) ?: unsupported()
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unsupported()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = unsupported()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
            detailHistory += ref to session
            return detailsProvider(session, ref)
        }
        override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> = unsupported()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> = unsupported()
        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> {
            onPlayback()
            return DatasourceResult.Success(
                DatasourcePlayback(
                    serverId = request.ref.serverId,
                    mediaId = request.ref.mediaId,
                    sources = listOf(
                        DatasourcePlaybackSource(
                            id = "source-1",
                            uri = "https://example.test/${request.ref.mediaId.value}.mp4",
                            delivery = PlaybackDelivery.Direct,
                            mediaSourceId = "file-1",
                        ),
                    ),
                    duration = 24.minutes,
                    playSessionId = "play-session-${session.user.id.value}-${request.ref.mediaId.value}-${++playbackCounter}",
                ),
            )
        }
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = reporter
        private fun unsupported(): DatasourceResult.Failure = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private class MemorySettingsStore(
        private val onReadString: suspend (String) -> Unit = {},
    ) : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? {
            onReadString(key)
            return strings[key]
        }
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
}

package me.paxton.yanamix.data.playback

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.media.CacheInFlightCoordinator
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.sync.enqueueStop
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourceAudioCodec
import me.paxton.yanamix.datasource.api.DatasourceMediaContainer
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceStreamingProtocol
import me.paxton.yanamix.datasource.api.DatasourceSubtitleDelivery
import me.paxton.yanamix.datasource.api.DatasourceSubtitleFormat
import me.paxton.yanamix.datasource.api.DatasourceSurfaceHost
import me.paxton.yanamix.datasource.api.DatasourceVideoDecoder
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.playback.resolver.DefaultPlaybackResolver
import me.paxton.yanamix.playback.session.DefaultPlaybackSessionManager
import me.paxton.yanamix.playback.testing.FakePlaybackReporter
import me.paxton.yanamix.playback.testing.PlaybackTestMediaPlayerFactory
import me.paxton.yanamix.playback.testing.datasourcePlaybackFixture
import me.paxton.yanamix.playback.testing.directPlaybackSourceFixture
import me.paxton.yanamix.playback.testing.mpvDesktopPlayerCapabilitiesFixture
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider

class RealPlaybackUseCaseTest {
    private val serverId = ServerId("server-1")
    private val mediaRef = MediaRef(serverId, MediaId("media-1"))

    @Test
    fun prepareRestoresSessionResolvesMediaAndCreatesPreparedSessionWithoutStartReport() = runTest {
        val reporter = FakePlaybackReporter()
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
        assertEquals(mediaRef, datasource.playbackRequests.single().ref)
        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.progresses.size)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun preparePassesCurrentPlayerProfileToDatasourcePlaybackRequest() = runTest {
        val datasource = FakePlaybackDatasource()
        val useCase = useCase(
            datasource = datasource,
            playerFactory = PlaybackTestMediaPlayerFactory(
                capabilities = mpvDesktopPlayerCapabilitiesFixture(),
            ),
        )

        val result = useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false))

        assertIs<DomainResult.Success<PreparedPlayback>>(result)
        val profile = datasource.playbackRequests.single().profile
        assertEquals(
            setOf(
                DatasourceMediaContainer.Mkv,
                DatasourceMediaContainer.Mka,
                DatasourceMediaContainer.Mp4,
                DatasourceMediaContainer.M4v,
                DatasourceMediaContainer.Mov,
                DatasourceMediaContainer.MpegTs,
                DatasourceMediaContainer.M2ts,
                DatasourceMediaContainer.WebM,
                DatasourceMediaContainer.Avi,
                DatasourceMediaContainer.Flv,
                DatasourceMediaContainer.Asf,
            ),
            profile.containers,
        )
        assertTrue(DatasourceVideoDecoder.Hevc10Bit in profile.video.decoders)
        assertTrue(DatasourceVideoDecoder.Vp9 in profile.video.decoders)
        assertTrue(DatasourceVideoDecoder.Av1 in profile.video.decoders)
        assertTrue(DatasourceVideoDecoder.Vc1 in profile.video.decoders)
        assertTrue(DatasourceAudioCodec.Dts in profile.audio.decoders)
        assertTrue(DatasourceAudioCodec.Flac in profile.audio.decoders)
        assertTrue(DatasourceAudioCodec.Alac in profile.audio.decoders)
        assertTrue(DatasourceAudioCodec.TrueHd in profile.audio.decoders)
        assertTrue(profile.audio.passthrough.isEmpty())
        assertTrue(
            profile.subtitles.profiles.any { subtitle ->
                subtitle.format == DatasourceSubtitleFormat.Pgs &&
                    DatasourceSubtitleDelivery.Embedded in subtitle.deliveries
            },
        )
        assertTrue(
            profile.subtitles.profiles.any { subtitle ->
                subtitle.format == DatasourceSubtitleFormat.VobSub &&
                    DatasourceSubtitleDelivery.Embedded in subtitle.deliveries &&
                    DatasourceSubtitleDelivery.BurnInRequired !in subtitle.deliveries
            },
        )
        assertEquals(
            setOf(
                DatasourceStreamingProtocol.Http,
                DatasourceStreamingProtocol.Https,
                DatasourceStreamingProtocol.Hls,
            ),
            profile.network.protocols,
        )
        assertEquals(true, profile.network.supportsCustomHttpHeaders)
        assertEquals(true, profile.network.supportsRangeSeek)
        assertEquals(true, profile.controls.supportsPlayPause)
        assertEquals(true, profile.controls.supportsStop)
        assertEquals(true, profile.controls.supportsSeek)
        assertEquals(true, profile.controls.supportsResume)
        assertEquals(true, profile.controls.supportsAudioTrackSelection)
        assertTrue(DatasourceSurfaceHost.DesktopComposeCanvas in profile.surface.supportedHosts)
        assertEquals(true, profile.events.supportsSeekCompleted)
        assertEquals(true, profile.events.supportsPauseCheckpoint)
    }

    @Test
    fun prepareAndResolvePlaybackUseResolveCapabilitiesOncePerCall() = runTest {
        val datasource = FakePlaybackDatasource()
        val expectedCapabilities = mpvDesktopPlayerCapabilitiesFixture()
        var resolveCalls = 0
        val playerFactory = object : me.paxton.yanamix.videoplayer.api.MediaPlayerFactory {
            override val capabilities: me.paxton.yanamix.videoplayer.api.PlayerCapabilities
                get() = error("Expected RealPlaybackUseCase to call resolveCapabilities() instead of synchronous capabilities")

            override suspend fun resolveCapabilities(): me.paxton.yanamix.videoplayer.api.PlayerCapabilities {
                resolveCalls += 1
                return expectedCapabilities
            }

            override suspend fun createPlayer(): me.paxton.yanamix.videoplayer.api.MediaPlayer =
                error("Not needed in this test")
        }
        val useCase = useCase(
            datasource = datasource,
            playerFactory = playerFactory,
        )

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false)),
        ).value
        assertEquals("media-1", prepared.media.id)
        assertEquals(1, resolveCalls)

        val resolved = assertIs<DomainResult.Success<me.paxton.yanamix.videoplayer.api.PlayerMedia>>(
            useCase.resolvePlayback(mediaRef),
        ).value
        assertEquals("media-1", resolved.id)
        assertEquals(2, resolveCalls)
        assertEquals(2, datasource.playbackRequests.size)
        assertEquals(
            expectedCapabilities.toDatasourcePlaybackProfile(),
            datasource.playbackRequests[0].profile,
        )
        assertEquals(
            expectedCapabilities.toDatasourcePlaybackProfile(),
            datasource.playbackRequests[1].profile,
        )
    }

    @Test
    fun prepareUsesStoredPlaybackLanguagePreferencesForDefaultTracks() = runTest {
        val datasource = FakePlaybackDatasource()
        val useCase = useCase(
            datasource = datasource,
            settings = mapOf(
                PlaybackLanguageSettings.preferredAudioLanguageKey to "eng",
                PlaybackLanguageSettings.preferredSubtitleLanguageKey to "zho",
            ),
        )

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false)),
        ).value
        val source = prepared.media.sources.single()

        assertEquals("eng", source.tracks.audio.first().language)
        assertEquals("audio-2", source.selectedTracks.audioTrackId)
        assertEquals("subtitle-1", source.selectedTracks.subtitleTrackId)
    }

    @Test
    fun prepareFallsBackToSystemLanguageWhenPlaybackLanguagePreferenceIsUnset() = runTest {
        val datasource = FakePlaybackDatasource()
        val useCase = useCase(
            datasource = datasource,
            systemLanguageTag = "zh-CN",
        )

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false)),
        ).value
        val source = prepared.media.sources.single()

        assertEquals("subtitle-1", source.selectedTracks.subtitleTrackId)
    }

    @Test
    fun playbackLanguageOptionsExposeCommonLanguagesWithScriptedChineseOnly() {
        assertEquals(
            listOf("zh-Hans", "zh-Hant", "eng", "jpn", "kor", "fra", "deu", "spa", "por", "rus", "ita"),
            PlaybackLanguageSettings.commonLanguageOptions.map { it.code },
        )
        assertEquals(
            listOf("简体中文", "繁体中文"),
            PlaybackLanguageSettings.commonLanguageOptions.take(2).map { it.label },
        )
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
    fun prepareWithResumeUsesLocalEffectivePendingOrInFlightProgressOverOlderRemotePosition() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        try {
            val cache = YanamixCache(driver)
            val store = PendingOperationStore(cache, clock = { 2_000L })
            val remotePosition = PlaybackPosition(position = 90.seconds, duration = 10.minutes)
            val datasource = FakePlaybackDatasource(
                detail = MediaDetail(
                    ref = mediaRef,
                    title = "Movie",
                    type = MediaType.Movie,
                    watchedState = WatchedState(serverId, UserId("user-1"), mediaRef.mediaId, WatchStatus.InProgress, remotePosition),
                ),
            )
            val useCase = useCase(datasource = datasource, cache = cache)

            // Pending stop row overrides older remote details position.
            val pendingStop = store.enqueueStop(
                PlaybackStopReport(
                    serverId = serverId,
                    userId = UserId("user-1"),
                    mediaId = mediaRef.mediaId,
                    position = 240.seconds,
                    duration = 10.minutes,
                ),
                lastPlayedEpochMs = 2_000L,
            )
            val preparedFromPending = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
            ).value
            assertEquals(
                PlaybackPosition(position = 240.seconds, duration = 10.minutes),
                preparedFromPending.resumePosition,
            )

            // InFlight SetProgress row also overrides older remote details position.
            store.markInFlight(pendingStop.id)
            val preparedFromInFlight = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
            ).value
            assertEquals(
                PlaybackPosition(position = 240.seconds, duration = 10.minutes),
                preparedFromInFlight.resumePosition,
            )

            // Once confirmed (no Pending/InFlight row), remote details remains authoritative.
            store.completeProgress(
                id = pendingStop.id,
                positionMs = 240.seconds.inWholeMilliseconds,
                durationMs = 10.minutes.inWholeMilliseconds,
                lastPlayedEpochMs = 2_000L,
                responseReceivedAtEpochMs = 3_000L,
            )
            val preparedAfterSync = assertIs<DomainResult.Success<PreparedPlayback>>(
                useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true)),
            ).value
            assertEquals(remotePosition, preparedAfterSync.resumePosition)
        } finally {
            driver.close()
        }
    }

    @Test
    fun prepareForEpisodeBuildsSiblingEpisodeContextFromSeriesDetail() = runTest {
        val seriesId = MediaId("series-1")
        val episodeRef = MediaRef(serverId, MediaId("ep-2"))
        val seriesRef = MediaRef(serverId, seriesId)
        val episodes = listOf(
            episodeSummary("ep-1", season = 1, number = 1),
            episodeSummary("ep-2", season = 1, number = 2),
            episodeSummary("ep-3", season = 1, number = 3),
        )
        val datasource = FakePlaybackDatasource(
            playback = datasourcePlaybackFixture(
                mediaId = episodeRef.mediaId,
                sources = listOf(directPlaybackSourceFixture(id = "source-1", uri = "https://media.example.invalid/ep-2.mp4")),
                duration = 10.minutes,
            ),
            detailsByRef = mapOf(
                episodeRef to MediaDetail(ref = episodeRef, title = "Episode Two", type = MediaType.Episode, seriesId = seriesId),
                seriesRef to MediaDetail(ref = seriesRef, title = "Series", type = MediaType.Series, episodes = episodes),
            ),
        )
        val useCase = useCase(datasource)

        val result = useCase.prepare(PlaybackPrepareRequest(episodeRef, resume = false))

        val context = assertIs<DomainResult.Success<PreparedPlayback>>(result).value.media.episodeContext
        assertEquals(3, context?.episodes?.size)
        assertEquals(1, context?.currentIndex)
        assertEquals("ep-1", context?.previous?.id)
        assertEquals("ep-3", context?.next?.id)
        assertEquals(2, context?.current?.episodeNumber)
    }

    @Test
    fun prepareForEpisodeUsesLightweightPlaybackSeriesContextAndPreservesAllFields() = runTest {
        val seriesId = MediaId("series-1")
        val episodeRef = MediaRef(serverId, MediaId("ep-2"))
        val seriesRef = MediaRef(serverId, seriesId)
        val seasons = listOf(
            SeasonSummary(id = MediaId("s-1"), title = "第一季", seasonNumber = 1),
            SeasonSummary(id = MediaId("s-2"), title = "第二季", seasonNumber = 2),
        )
        val episodes = listOf(
            EpisodeSummary(
                id = MediaId("ep-1"),
                title = "序幕",
                seasonNumber = 1,
                episodeNumber = 1,
                runtime = 45.minutes,
                images = listOf(MediaImage(url = "https://img.test/ep-1.jpg", kind = MediaImageKind.Primary)),
                watchedState = WatchedState(serverId, UserId("user-1"), MediaId("ep-1"), WatchStatus.Watched),
            ),
            EpisodeSummary(
                id = MediaId("ep-2"),
                title = "转折",
                seasonNumber = 1,
                episodeNumber = 2,
                runtime = 40.minutes,
                images = listOf(MediaImage(url = "https://img.test/ep-2.jpg", kind = MediaImageKind.Primary)),
                watchedState = WatchedState(
                    serverId,
                    UserId("user-1"),
                    MediaId("ep-2"),
                    WatchStatus.InProgress,
                    PlaybackPosition(position = 10.minutes, duration = 40.minutes),
                ),
            ),
            EpisodeSummary(
                id = MediaId("ep-3"),
                title = "新章",
                seasonNumber = 2,
                episodeNumber = 1,
                runtime = 50.minutes,
                images = listOf(MediaImage(url = "https://img.test/ep-3.jpg", kind = MediaImageKind.Primary)),
            ),
        )
        val lightweightSeries = MediaDetail(
            ref = seriesRef,
            title = "剑来",
            type = MediaType.Series,
            productionYear = 2024,
            seasons = seasons,
            episodes = episodes,
        )
        val datasource = FakePlaybackDatasource(
            playback = datasourcePlaybackFixture(
                mediaId = episodeRef.mediaId,
                sources = listOf(directPlaybackSourceFixture(id = "source-1", uri = "https://media.example.invalid/ep-2.mp4")),
                duration = 40.minutes,
            ),
            detailsByRef = mapOf(
                episodeRef to MediaDetail(ref = episodeRef, title = "转折", type = MediaType.Episode, seriesId = seriesId),
            ),
            playbackSeriesContextByRef = mapOf(seriesRef to lightweightSeries),
        )
        val useCase = useCase(datasource)

        val result = useCase.prepare(PlaybackPrepareRequest(episodeRef, resume = false))

        val context = assertIs<DomainResult.Success<PreparedPlayback>>(result).value.media.episodeContext
        assertEquals(1, datasource.playbackSeriesContextCalls, "应走轻量 playbackSeriesContext 而非全量 series details")
        assertEquals(1, datasource.detailsCalls, "details 只应为当前 episode 调用一次")
        assertEquals("剑来", context?.seriesTitle)
        assertEquals(2024, context?.seriesYear)
        assertEquals(1, context?.currentIndex)
        assertEquals(3, context?.episodes?.size)

        val first = context!!.episodes[0]
        assertEquals("ep-1", first.id)
        assertEquals("序幕", first.title)
        assertEquals(1, first.seasonNumber)
        assertEquals(1, first.episodeNumber)
        assertEquals("第一季", first.seasonName)
        assertEquals("https://img.test/ep-1.jpg", first.thumbnailUrl)
        assertEquals(true, first.watched)
        assertEquals(null, first.progress)

        val second = context.episodes[1]
        assertEquals("ep-2", second.id)
        assertEquals("转折", second.title)
        assertEquals("第一季", second.seasonName)
        assertEquals("https://img.test/ep-2.jpg", second.thumbnailUrl)
        assertEquals(false, second.watched)
        assertEquals(0.25f, second.progress)

        val third = context.episodes[2]
        assertEquals("ep-3", third.id)
        assertEquals("新章", third.title)
        assertEquals(2, third.seasonNumber)
        assertEquals(1, third.episodeNumber)
        assertEquals("第二季", third.seasonName)
        assertEquals("https://img.test/ep-3.jpg", third.thumbnailUrl)
        assertEquals(false, third.watched)
        assertEquals(null, third.progress)
    }

    @Test
    fun prepareForMovieHasNoEpisodeContext() = runTest {
        val datasource = FakePlaybackDatasource(
            detail = MediaDetail(ref = mediaRef, title = "Movie", type = MediaType.Movie),
        )
        val useCase = useCase(datasource)

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false)),
        ).value

        assertEquals(null, prepared.media.episodeContext)
        assertEquals("Movie", prepared.media.title)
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
        val useCase = useCase(FakePlaybackDatasource(playback = datasourcePlaybackFixture(sources = emptyList())))

        val result = useCase.prepare(PlaybackPrepareRequest(mediaRef))

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ResolverFailure>(failure.error)
    }

    @Test
    fun concurrentResolvePlaybackCallsShareOnePlaybackInfoRequest() = runTest {
        val gate = CompletableDeferred<Unit>()
        val datasource = FakePlaybackDatasource(playbackGate = gate)
        val useCase = useCase(datasource)

        val first = async { useCase.resolvePlayback(mediaRef) }
        val second = async { useCase.resolvePlayback(mediaRef) }
        testScheduler.runCurrent()

        assertEquals(1, datasource.playbackCalls)
        gate.complete(Unit)
        assertIs<DomainResult.Success<*>>(first.await())
        assertIs<DomainResult.Success<*>>(second.await())
        assertEquals(1, datasource.playbackCalls)
    }

    @Test
    fun accountSwitchWhilePlaybackInfoIsInFlightRejectsOldCacheCommit() = runTest {
        val gate = CompletableDeferred<Unit>()
        val datasource = FakePlaybackDatasource(playbackGate = gate)
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore)
        val cache = RecordingPlaybackTracksCache()
        val useCase = useCase(
            datasource = datasource,
            writeSession = false,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            playbackTracksCache = cache,
        )

        val result = async { useCase.resolvePlayback(mediaRef) }
        testScheduler.runCurrent()
        writeStoredSession(settingsStore, tokenStore, sessionId = "session-2", userId = "user-2", token = "token-2")
        gate.complete(Unit)

        assertIs<DomainResult.Success<*>>(result.await())
        assertTrue(cache.writes.isEmpty(), "旧账号请求不得写入播放轨道缓存")
    }

    @Test
    fun logoutWhilePlaybackInfoIsInFlightRejectsCacheCommit() = runTest {
        val gate = CompletableDeferred<Unit>()
        val datasource = FakePlaybackDatasource(playbackGate = gate)
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore)
        val cache = RecordingPlaybackTracksCache()
        val useCase = useCase(
            datasource = datasource,
            writeSession = false,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            playbackTracksCache = cache,
        )

        val result = async { useCase.resolvePlayback(mediaRef) }
        testScheduler.runCurrent()
        settingsStore.writeString("emby.servers", "{\"servers\":[]}")
        tokenStore.write(RealServerRepository.tokenKey(serverId), null)
        gate.complete(Unit)

        assertIs<DomainResult.Success<*>>(result.await())
        assertTrue(cache.writes.isEmpty(), "登出后的旧请求不得写入播放轨道缓存")
    }

    /**
     * `.8` 主判据：`resolvePlayback` 必须自建 trace，使**协调器日志**与 datasource 取数落进同一个操作节点。
     *
     * 本文件此前零 trace 包裹：`CacheInFlightCoordinator` 的协调日志（真机实测 `PlaybackTracks` 每会话
     * 7 条）写在 `datasource.playback` **之前**，既落在 datasource 自开的 trace（生产由
     * `TracingMediaDatasource` 建）之外，也没有父 trace 可依附，于是整批协调日志都成了素行。
     * 红态：协调器观察到的 traceId 为 null（而 datasource 侧因自开 trace 仍非 null，两摊互不相干）。
     */
    @Test
    fun resolvePlaybackOpensOneTraceSharedByCoordinatorAndDatasource() = runTest {
        val coordinatorTraceIds = mutableListOf<String?>()
        val datasource = FakePlaybackDatasource()
        val useCase = useCase(
            datasource = datasource,
            playbackCacheCoordinator = CacheInFlightCoordinator { coordinatorTraceIds += currentTraceId() },
        )

        assertIs<DomainResult.Success<*>>(useCase.resolvePlayback(mediaRef))

        assertTrue(coordinatorTraceIds.isNotEmpty(), "协调器必须留下协调日志（producer / joined）")
        assertTrue(
            coordinatorTraceIds.all { it != null },
            "协调日志必须带 traceId：为 null 时它在查看器里是没有操作节点的素行——$coordinatorTraceIds",
        )
        assertEquals(
            1,
            (coordinatorTraceIds + datasource.playbackTraceIds).toSet().size,
            "协调日志与 datasource 取数必须共享同一 trace：$coordinatorTraceIds / ${datasource.playbackTraceIds}",
        )
    }

    @Test
    fun startedProgressAndCompletedForwardToSessionManagerReporter() = runTest {
        val reporter = FakePlaybackReporter()
        val useCase = useCase(FakePlaybackDatasource(reporter = reporter))
        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(useCase.prepare(PlaybackPrepareRequest(mediaRef))).value

        assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(prepared.session, 5.seconds))
        assertIs<DomainResult.Success<Unit>>(
            useCase.reportProgress(
                prepared.session,
                40.seconds,
                PlaybackProgressReason.Checkpoint,
                isPaused = true,
            )
        )
        assertIs<DomainResult.Success<Unit>>(useCase.reportCompleted(prepared.session, 10.minutes))

        assertEquals(5.seconds, reporter.starts.single().position)
        assertEquals(40.seconds, reporter.progresses.single().position)
        assertEquals(true, reporter.progresses.single().isPaused)
        assertEquals(10.minutes, reporter.stops.single().position)
        assertEquals("play-session-1", reporter.starts.single().playSessionId)
        assertEquals("media-source-1", reporter.progresses.single().mediaSourceId)
        assertEquals(0, reporter.watchStates.size)
    }

    /** 生产接线：替换会话时的 stop 失败经 use case 原样交给 route（不阻断新会话，也不在 data 层丢失）。 */
    @Test
    fun replacedSessionStopFailureIsForwardedWithTheNewSession() = runTest {
        val reporter = FakePlaybackReporter(
            stopResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("offline", cause = "offline")),
        )
        val useCase = useCase(FakePlaybackDatasource(reporter = reporter))
        val first = assertIs<DomainResult.Success<PreparedPlayback>>(useCase.prepare(PlaybackPrepareRequest(mediaRef))).value
        assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(first.session, 1.seconds))

        val second = assertIs<DomainResult.Success<PreparedPlayback>>(useCase.prepare(PlaybackPrepareRequest(mediaRef))).value

        assertIs<PlaybackError.NetworkFailure>(second.replacedSessionStopFailure)
        assertEquals(null, first.replacedSessionStopFailure)
    }

    @Test
    fun reporterFailureIsExposedThroughEventForwarding() = runTest {
        val reporter = FakePlaybackReporter(
            progressResult = DatasourceResult.Failure(DatasourceError.ResponseFailure("server failed", statusCode = 500)),
        )
        val useCase = useCase(FakePlaybackDatasource(reporter = reporter))
        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(useCase.prepare(PlaybackPrepareRequest(mediaRef))).value
        assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(prepared.session, 1.seconds))

        val result = useCase.reportProgress(prepared.session, 2.seconds, PlaybackProgressReason.Checkpoint)

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ResponseFailure>(failure.error)
    }

    private fun episodeSummary(id: String, season: Int, number: Int): EpisodeSummary = EpisodeSummary(
        id = MediaId(id),
        title = "Episode $number",
        seasonNumber = season,
        episodeNumber = number,
    )

    private suspend fun useCase(
        datasource: MediaDatasource,
        writeSession: Boolean = true,
        playerFactory: me.paxton.yanamix.videoplayer.api.MediaPlayerFactory = PlaybackTestMediaPlayerFactory(),
        systemLanguageTag: String? = "en",
        settings: Map<String, String> = emptyMap(),
        settingsStore: MemorySettingsStore = MemorySettingsStore(),
        tokenStore: MemoryTokenStore = MemoryTokenStore(),
        playbackTracksCache: PlaybackTracksCache? = null,
        playbackCacheCoordinator: CacheInFlightCoordinator = CacheInFlightCoordinator(),
        cache: YanamixCache? = null,
    ): RealPlaybackUseCase {
        if (writeSession) writeStoredSession(settingsStore, tokenStore)
        settings.forEach { (key, value) -> settingsStore.writeString(key, value) }
        return RealPlaybackUseCase(
            datasource = datasource,
            settingsStore = settingsStore,
            systemLanguageProvider = TestSystemLanguageProvider(systemLanguageTag),
            tokenStore = tokenStore,
            resolver = DefaultPlaybackResolver(),
            sessionManager = DefaultPlaybackSessionManager(
                sessionIdFactory = { me.paxton.yanamix.domain.id.PlaybackSessionId("session-1") },
            ),
            playerFactory = playerFactory,
            trackSelectionRepository = RealTrackSelectionRepository(settingsStore),
            playbackTracksCache = playbackTracksCache,
            playbackCacheCoordinator = playbackCacheCoordinator,
            cache = cache,
        )
    }

    private suspend fun writeStoredSession(
        settingsStore: SettingsStore,
        tokenStore: TokenStore,
        sessionId: String = "session-1",
        userId: String = "user-1",
        token: String = "token-1",
    ) {
        settingsStore.writeString(
            "emby.servers",
            """
            {"servers":[{"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"$sessionId","userId":"$userId","userName":"Demo"}}]}
            """.trimIndent(),
        )
        tokenStore.write(RealServerRepository.tokenKey(serverId), token)
    }

    private inner class FakePlaybackDatasource(
        private val playback: DatasourcePlayback = datasourcePlaybackFixture(
            sources = listOf(
                directPlaybackSourceFixture(
                    id = "source-1",
                    uri = "https://media.example.invalid/media-1.mp4",
                    mediaSourceId = "media-source-1",
                    requiredHttpHeaders = mapOf("Authorization" to "MediaBrowser Token=placeholder"),
                )
            ),
            duration = 10.minutes,
        ),
        private val playbackResult: DatasourceResult<DatasourcePlayback> = DatasourceResult.Success(playback),
        private val detail: MediaDetail = MediaDetail(ref = mediaRef, title = "Movie", type = MediaType.Movie),
        private val detailsByRef: Map<MediaRef, MediaDetail> = emptyMap(),
        private val playbackSeriesContextByRef: Map<MediaRef, MediaDetail> = emptyMap(),
        private val reporter: DatasourcePlaybackReporter? = FakePlaybackReporter(),
        private val playbackGate: CompletableDeferred<Unit>? = null,
    ) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()
        var playbackCalls = 0
        var detailsCalls = 0
        var playbackSeriesContextCalls = 0
        val playbackSessions = mutableListOf<DatasourceAuthSession>()
        val playbackRequests = mutableListOf<DatasourcePlaybackRequest>()

        // `.8`：就地观察取数发生时协程上下文里的 traceId——data 层测试无法依赖 `TracingMediaDatasource`
        // 的日志（那是 datasource:emby 侧的生产包裹），故与 `CountingMediaDatasource.watchHistoryTraceId`
        // 同一范式，在替身内部直接读。
        val playbackTraceIds = mutableListOf<String?>()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unsupported()
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unsupported()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = unsupported()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
            detailsCalls += 1
            return DatasourceResult.Success(detailsByRef[ref] ?: detail)
        }
        override suspend fun playbackSeriesContext(
            session: DatasourceAuthSession,
            seriesRef: MediaRef,
        ): DatasourceResult<MediaDetail> {
            playbackSeriesContextCalls += 1
            return playbackSeriesContextByRef[seriesRef]?.let { DatasourceResult.Success(it) }
                ?: details(session, seriesRef)
        }
        override suspend fun personDetails(
            session: DatasourceAuthSession,
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DatasourceResult<me.paxton.yanamix.domain.media.PersonDetail> = unsupported()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> =
            unsupported()
        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> {
            playbackCalls += 1
            playbackSessions += session
            playbackRequests += request
            playbackTraceIds += currentTraceId()
            playbackGate?.await()
            return playbackResult
        }
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = reporter

        private fun <T> unsupported(): DatasourceResult<T> = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class RecordingPlaybackTracksCache : PlaybackTracksCache {
        val writes = mutableListOf<Pair<UserId, DatasourcePlayback>>()

        override fun read(ref: MediaRef, userId: UserId) = null

        // 写入改为 suspend（ADR-0051 v1.2）：真实 store 要能切到 storageContext 上落库。
        override suspend fun write(
            ref: MediaRef,
            userId: UserId,
            playback: DatasourcePlayback,
            media: me.paxton.yanamix.videoplayer.api.PlayerMedia,
        ) {
            writes += userId to playback
        }
    }

    private class TestSystemLanguageProvider(
        private val languageTag: String?,
    ) : SystemLanguageProvider {
        override fun currentLanguageTag(): String? = languageTag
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

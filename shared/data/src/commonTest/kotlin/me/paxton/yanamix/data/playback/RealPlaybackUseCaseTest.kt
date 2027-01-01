package me.paxton.yanamix.data.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.media.CacheCoordinationEvent
import me.paxton.yanamix.data.media.CacheInFlightCoordinator
import me.paxton.yanamix.data.server.RealServerRepository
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
import me.paxton.yanamix.domain.error.DomainError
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
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.playback.UserTrackSelection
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

@OptIn(ExperimentalCoroutinesApi::class)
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

        val failure = assertIs<DomainResult.Failure>(result.await())
        assertIs<PlaybackError.AuthenticationExpired>(failure.error)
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

        val failure = assertIs<DomainResult.Failure>(result.await())
        assertIs<PlaybackError.AuthenticationExpired>(failure.error)
        assertTrue(cache.writes.isEmpty(), "登出后的旧请求不得写入播放轨道缓存")
    }

    @Test
    fun sameAccountReLoginDuringInFlightResolvePlaybackIsolatesSessionsAndNeverReturnsRevokedUrls() = runTest {
        val oldToken = "secret-playback-token-old"
        val newToken = "secret-playback-token-new"
        for (withCache in listOf(true, false)) {
            val oldEntered = CompletableDeferred<Unit>()
            val releaseOld = CompletableDeferred<Unit>()
            val newEntered = CompletableDeferred<Unit>()
            val releaseNew = CompletableDeferred<Unit>()
            var oldCalls = 0
            var newCalls = 0
            val base = FakePlaybackDatasource()
            val datasource = object : MediaDatasource by base {
                override suspend fun playback(
                    session: DatasourceAuthSession,
                    request: DatasourcePlaybackRequest,
                ): DatasourceResult<DatasourcePlayback> = when (session.accessToken) {
                    oldToken -> {
                        oldCalls += 1
                        oldEntered.complete(Unit)
                        releaseOld.await()
                        DatasourceResult.Success(
                            datasourcePlaybackFixture(
                                sources = listOf(
                                    directPlaybackSourceFixture(
                                        uri = "https://stream.example.test/old/video.mkv?api_key=$oldToken",
                                    ),
                                ),
                                playSessionId = "play-session-old",
                            ),
                        )
                    }
                    newToken -> {
                        newCalls += 1
                        newEntered.complete(Unit)
                        releaseNew.await()
                        DatasourceResult.Success(
                            datasourcePlaybackFixture(
                                sources = listOf(
                                    directPlaybackSourceFixture(
                                        uri = "https://stream.example.test/new/video.mkv?api_key=$newToken",
                                    ),
                                ),
                                playSessionId = "play-session-new",
                            ),
                        )
                    }
                    else -> error("Unexpected token: ${session.accessToken}")
                }
            }
            val settingsStore = MemorySettingsStore()
            val tokenStore = MemoryTokenStore()
            writeStoredSession(settingsStore, tokenStore, sessionId = "session-1", userId = "user-1", token = oldToken)
            val cache = if (withCache) RecordingPlaybackTracksCache() else null
            val events = mutableListOf<CacheCoordinationEvent>()
            val coordinator = CacheInFlightCoordinator { events += it }
            val useCase = useCase(
                datasource = datasource,
                writeSession = false,
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                playbackTracksCache = cache,
                playbackCacheCoordinator = coordinator,
            )

            val oldCall = async { useCase.resolvePlayback(mediaRef) }
            oldEntered.await()

            // Same-account re-login rotates session & token while old resolvePlayback is suspended.
            writeStoredSession(settingsStore, tokenStore, sessionId = "session-2", userId = "user-1", token = newToken)

            val newCall = async { useCase.resolvePlayback(mediaRef) }
            newEntered.await()

            // Release the new session first: it must succeed with fresh URLs without coalescing onto oldCall.
            releaseNew.complete(Unit)
            val newSuccess = assertIs<DomainResult.Success<me.paxton.yanamix.videoplayer.api.PlayerMedia>>(newCall.await())
            assertTrue(newSuccess.value.sources.single().uri.contains("/new/"), "New session must receive fresh playback URL")

            // Release the old session: it must fail with AuthenticationExpired and never return revoked URLs.
            releaseOld.complete(Unit)
            val oldFailure = assertIs<DomainResult.Failure>(oldCall.await())
            assertIs<PlaybackError.AuthenticationExpired>(oldFailure.error)

            assertEquals(1, oldCalls, "withCache=$withCache")
            assertEquals(1, newCalls, "withCache=$withCache: new session must not coalesce onto old session")
            if (cache != null) {
                assertEquals(1, cache.writes.size, "Only the valid new session may write playback tracks cache")
                assertTrue(cache.writes.single().second.sources.single().uri.contains("/new/"))
            }
            events.forEach { event ->
                val text = event.identity.toString()
                assertFalse(text.contains(oldToken), "CacheIdentity.toString() must redact old token: $text")
                assertFalse(text.contains(newToken), "CacheIdentity.toString() must redact new token: $text")
                assertFalse(text.contains("java.lang.Object@"), "CacheIdentity.toString() must not expose epoch hash: $text")
            }
        }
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

    @Test
    fun prepareRunsPlaybackAndDetailsConcurrently() = runTest {
        val playbackGate = CompletableDeferred<Unit>()
        val detailsGate = CompletableDeferred<Unit>()
        val datasource = FakePlaybackDatasource(
            playbackGate = playbackGate,
            detailsGate = detailsGate,
        )
        val useCase = useCase(datasource)

        val preparedDeferred = async { useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false)) }
        testScheduler.runCurrent()

        assertEquals(1, datasource.playbackCalls, "playback should be in flight")
        assertEquals(1, datasource.detailsCalls, "details should start concurrently without waiting for playback")
        assertTrue(!preparedDeferred.isCompleted)

        detailsGate.complete(Unit)
        playbackGate.complete(Unit)
        assertIs<DomainResult.Success<PreparedPlayback>>(preparedDeferred.await())
    }

    @Test
    fun prepareWarmCacheEpisodeCompletesInOneSimulatedRoundTrip() = runTest {
        val rttMs = 50L
        val seriesId = MediaId("series-1")
        val episodeRef = MediaRef(serverId, MediaId("ep-2"))
        val seriesRef = MediaRef(serverId, seriesId)
        val episodes = listOf(
            episodeSummary("ep-1", season = 1, number = 1),
            episodeSummary("ep-2", season = 1, number = 2),
            episodeSummary("ep-3", season = 1, number = 3),
        )
        val seriesDetail = MediaDetail(ref = seriesRef, title = "Series", type = MediaType.Series, episodes = episodes)
        val datasource = FakePlaybackDatasource(
            playback = datasourcePlaybackFixture(
                mediaId = episodeRef.mediaId,
                sources = listOf(directPlaybackSourceFixture(id = "source-1", uri = "https://media.example.invalid/ep-2.mp4")),
                duration = 10.minutes,
            ),
            detailsByRef = mapOf(
                episodeRef to MediaDetail(ref = episodeRef, title = "Episode Two", type = MediaType.Episode, seriesId = seriesId),
                seriesRef to seriesDetail,
            ),
            playbackDelayMs = rttMs,
            detailsDelayByRefMs = mapOf(
                episodeRef to rttMs,
                // EmbyDetailsResource loads a Series in 2 sequential RTTs (3 HTTP calls).
                seriesRef to rttMs * 2,
            ),
        )
        val seriesCache = FakePlaybackSeriesDetailCache(
            initialEntries = mapOf((seriesRef to UserId("user-1")) to CachedSeriesEntry(seriesDetail, cachedAtMs = 0L)),
        )
        val useCase = useCase(
            datasource = datasource,
            seriesDetailCache = seriesCache,
        )

        val startTime = testScheduler.currentTime
        val result = useCase.prepare(PlaybackPrepareRequest(episodeRef, resume = false))
        val elapsedMs = testScheduler.currentTime - startTime

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(result).value
        assertEquals(rttMs, elapsedMs, "Warm-cache episode prepare must complete in 1 simulated RTT ($rttMs ms)")
        assertEquals(1, datasource.playbackCalls)
        assertEquals(listOf(episodeRef), datasource.detailsRefs, "Warm cache must not fetch parent series over network")
        assertEquals(listOf(seriesRef to UserId("user-1")), seriesCache.readRequests)
        assertEquals(0, seriesCache.writeAttempts.size)
        assertEquals(3, prepared.media.episodeContext?.episodes?.size)
        assertEquals(1, prepared.media.episodeContext?.currentIndex)
    }

    @Test
    fun prepareColdCacheEpisodePopulatesCacheThenSubsequentSwitchCompletesInOneRoundTrip() = runTest {
        val rttMs = 50L
        val seriesId = MediaId("series-1")
        val ep1Ref = MediaRef(serverId, MediaId("ep-1"))
        val ep2Ref = MediaRef(serverId, MediaId("ep-2"))
        val seriesRef = MediaRef(serverId, seriesId)
        val episodes = listOf(
            episodeSummary("ep-1", season = 1, number = 1),
            episodeSummary("ep-2", season = 1, number = 2),
        )
        val seriesDetail = MediaDetail(ref = seriesRef, title = "Series", type = MediaType.Series, episodes = episodes)
        val datasource = FakePlaybackDatasource(
            detailsByRef = mapOf(
                ep1Ref to MediaDetail(ref = ep1Ref, title = "Episode One", type = MediaType.Episode, seriesId = seriesId),
                ep2Ref to MediaDetail(ref = ep2Ref, title = "Episode Two", type = MediaType.Episode, seriesId = seriesId),
                seriesRef to seriesDetail,
            ),
            playbackDelayMs = rttMs,
            detailsDelayByRefMs = mapOf(
                ep1Ref to rttMs,
                ep2Ref to rttMs,
                seriesRef to rttMs * 2,
            ),
        )
        val seriesCache = FakePlaybackSeriesDetailCache()
        val useCase = useCase(
            datasource = datasource,
            seriesDetailCache = seriesCache,
        )

        val coldStart = testScheduler.currentTime
        val first = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)),
        ).value
        val coldElapsedMs = testScheduler.currentTime - coldStart

        assertEquals(rttMs * 3, coldElapsedMs, "Cold-cache episode prepare should take 3 RTTs (1 parallel + 2 series)")
        assertEquals(0, first.media.episodeContext?.currentIndex)
        assertEquals(1, seriesCache.committedWrites.size)
        assertEquals(listOf(ep1Ref, seriesRef), datasource.detailsRefs)

        val warmStart = testScheduler.currentTime
        val second = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
        ).value
        val warmElapsedMs = testScheduler.currentTime - warmStart

        assertEquals(rttMs, warmElapsedMs, "Subsequent episode switch in same series should hit cache and take 1 RTT")
        assertEquals(1, second.media.episodeContext?.currentIndex)
        assertEquals(1, seriesCache.committedWrites.size, "Warm switch must reuse CachedMediaDetail")
        assertEquals(listOf(ep1Ref, seriesRef, ep2Ref), datasource.detailsRefs)
    }

    @Test
    fun prepareForMovieCompletesInOneSimulatedRoundTrip() = runTest {
        val rttMs = 50L
        val datasource = FakePlaybackDatasource(
            detail = MediaDetail(ref = mediaRef, title = "Movie", type = MediaType.Movie),
            playbackDelayMs = rttMs,
            detailsDelayByRefMs = mapOf(mediaRef to rttMs),
        )
        val useCase = useCase(datasource)

        val startTime = testScheduler.currentTime
        val result = useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false))
        val elapsedMs = testScheduler.currentTime - startTime

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(result).value
        assertEquals(rttMs, elapsedMs, "Movie prepare must complete in 1 simulated RTT ($rttMs ms)")
        assertNull(prepared.media.episodeContext)
        assertEquals("Movie", prepared.media.title)
    }

    @Test
    fun prepareStaleCachedSeriesMissingCurrentEpisodeFallsBackToDatasourceAndRefreshesCache() = runTest {
        val seriesId = MediaId("series-1")
        val ep3Ref = MediaRef(serverId, MediaId("ep-3"))
        val seriesRef = MediaRef(serverId, seriesId)
        val staleSeries = MediaDetail(
            ref = seriesRef,
            title = "Series",
            type = MediaType.Series,
            episodes = listOf(
                episodeSummary("ep-1", season = 1, number = 1),
                episodeSummary("ep-2", season = 1, number = 2),
            ),
        )
        val freshSeries = MediaDetail(
            ref = seriesRef,
            title = "Series",
            type = MediaType.Series,
            episodes = listOf(
                episodeSummary("ep-1", season = 1, number = 1),
                episodeSummary("ep-2", season = 1, number = 2),
                episodeSummary("ep-3", season = 1, number = 3),
            ),
        )
        val datasource = FakePlaybackDatasource(
            detailsByRef = mapOf(
                ep3Ref to MediaDetail(ref = ep3Ref, title = "Episode Three", type = MediaType.Episode, seriesId = seriesId),
                seriesRef to freshSeries,
            ),
        )
        val seriesCache = FakePlaybackSeriesDetailCache(
            initialEntries = mapOf((seriesRef to UserId("user-1")) to CachedSeriesEntry(staleSeries, cachedAtMs = 0L)),
        )
        val useCase = useCase(
            datasource = datasource,
            seriesDetailCache = seriesCache,
        )

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(ep3Ref, resume = false)),
        ).value

        assertEquals(1, seriesCache.readRequests.size)
        assertEquals(listOf(ep3Ref, seriesRef), datasource.detailsRefs)
        assertEquals(1, seriesCache.committedWrites.size)
        assertEquals(3, prepared.media.episodeContext?.episodes?.size)
        assertEquals(2, prepared.media.episodeContext?.currentIndex)
        assertEquals("ep-2", prepared.media.episodeContext?.previous?.id)
    }

    @Test
    fun prepareExpiredCachedSeriesFetchesFreshSeriesAndRefreshesCache() = runTest {
        val ttlMs = 12 * 60 * 60 * 1000L
        var nowMs = 1_000L
        val seriesId = MediaId("series-1")
        val ep2Ref = MediaRef(serverId, MediaId("ep-2"))
        val seriesRef = MediaRef(serverId, seriesId)
        val staleSeries = MediaDetail(
            ref = seriesRef,
            title = "Series",
            type = MediaType.Series,
            episodes = listOf(
                episodeSummary("ep-1", season = 1, number = 1),
                episodeSummary("ep-2", season = 1, number = 2),
            ),
        )
        val freshSeries = MediaDetail(
            ref = seriesRef,
            title = "Series",
            type = MediaType.Series,
            episodes = listOf(
                episodeSummary("ep-1", season = 1, number = 1),
                episodeSummary("ep-2", season = 1, number = 2),
                episodeSummary("ep-3", season = 1, number = 3),
            ),
        )
        val datasource = FakePlaybackDatasource(
            detailsByRef = mapOf(
                ep2Ref to MediaDetail(ref = ep2Ref, title = "Episode Two", type = MediaType.Episode, seriesId = seriesId),
                seriesRef to freshSeries,
            ),
        )
        val seriesCache = FakePlaybackSeriesDetailCache(
            initialEntries = mapOf((seriesRef to UserId("user-1")) to CachedSeriesEntry(staleSeries, cachedAtMs = nowMs)),
            clock = { nowMs },
            maxAgeMs = ttlMs,
        )
        val useCase = useCase(
            datasource = datasource,
            seriesDetailCache = seriesCache,
        )

        // Advance past the cache TTL so the cached episode list is stale even though ep-2 is present.
        nowMs += ttlMs
        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
        ).value

        assertEquals(listOf(ep2Ref, seriesRef), datasource.detailsRefs)
        assertEquals(3, prepared.media.episodeContext?.episodes?.size)
        assertEquals("ep-3", prepared.media.episodeContext?.next?.id)
        assertEquals(1, seriesCache.committedWrites.size)
    }

    @Test
    fun prepareStaleCachedEpisodeWatchedStateFetchesFreshSeries() = runTest {
        val seriesId = MediaId("series-1")
        val ep1Id = MediaId("ep-1")
        val ep2Id = MediaId("ep-2")
        val ep2Ref = MediaRef(serverId, ep2Id)
        val seriesRef = MediaRef(serverId, seriesId)
        val userId = UserId("user-1")
        val cachedEp2State = WatchedState(serverId, userId, ep2Id, WatchStatus.Unwatched)
        val freshEp2State = WatchedState(
            serverId = serverId,
            userId = userId,
            mediaId = ep2Id,
            status = WatchStatus.InProgress,
            position = PlaybackPosition(position = 5.minutes, duration = 10.minutes),
        )
        val staleSeries = MediaDetail(
            ref = seriesRef,
            title = "Series",
            type = MediaType.Series,
            episodes = listOf(
                episodeSummary("ep-1", season = 1, number = 1, watchedState = WatchedState(serverId, userId, ep1Id, WatchStatus.Unwatched)),
                episodeSummary("ep-2", season = 1, number = 2, watchedState = cachedEp2State),
            ),
        )
        val freshSeries = MediaDetail(
            ref = seriesRef,
            title = "Series",
            type = MediaType.Series,
            episodes = listOf(
                episodeSummary("ep-1", season = 1, number = 1, watchedState = WatchedState(serverId, userId, ep1Id, WatchStatus.Watched)),
                episodeSummary("ep-2", season = 1, number = 2, watchedState = freshEp2State),
            ),
        )
        val datasource = FakePlaybackDatasource(
            detailsByRef = mapOf(
                ep2Ref to MediaDetail(
                    ref = ep2Ref,
                    title = "Episode Two",
                    type = MediaType.Episode,
                    seriesId = seriesId,
                    watchedState = freshEp2State,
                ),
                seriesRef to freshSeries,
            ),
        )
        val seriesCache = FakePlaybackSeriesDetailCache(
            initialEntries = mapOf((seriesRef to userId) to CachedSeriesEntry(staleSeries, cachedAtMs = 0L)),
        )
        val useCase = useCase(
            datasource = datasource,
            seriesDetailCache = seriesCache,
        )

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = true)),
        ).value

        assertEquals(listOf(ep2Ref, seriesRef), datasource.detailsRefs)
        assertEquals(1, seriesCache.committedWrites.size)
        val context = prepared.media.episodeContext
        assertEquals(true, context?.episodes?.get(0)?.watched, "Fresh sibling watched state must replace stale cache")
        assertEquals(0.5f, context?.episodes?.get(1)?.progress)
    }

    @Test
    fun prepareCacheMissWithoutSeriesCacheFallsBackToDatasourceDetails() = runTest {
        val seriesId = MediaId("series-1")
        val ep2Ref = MediaRef(serverId, MediaId("ep-2"))
        val seriesRef = MediaRef(serverId, seriesId)
        val seriesDetail = MediaDetail(
            ref = seriesRef,
            title = "Series",
            type = MediaType.Series,
            episodes = listOf(
                episodeSummary("ep-1", season = 1, number = 1),
                episodeSummary("ep-2", season = 1, number = 2),
            ),
        )
        val datasource = FakePlaybackDatasource(
            detailsByRef = mapOf(
                ep2Ref to MediaDetail(ref = ep2Ref, title = "Episode Two", type = MediaType.Episode, seriesId = seriesId),
                seriesRef to seriesDetail,
            ),
        )
        val useCase = useCase(
            datasource = datasource,
            seriesDetailCache = null,
        )

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
        ).value

        assertEquals(listOf(ep2Ref, seriesRef), datasource.detailsRefs)
        assertEquals(1, prepared.media.episodeContext?.currentIndex)
    }

    @Test
    fun accountSwitchDuringInFlightPrepareDoesNotMixCachedOrWrittenSeriesAcrossAccounts() = runTest {
        val seriesId = MediaId("series-1")
        val ep2Ref = MediaRef(serverId, MediaId("ep-2"))
        val seriesRef = MediaRef(serverId, seriesId)
        val userA = UserId("user-a")
        val userB = UserId("user-b")
        val userASeries = MediaDetail(
            ref = seriesRef,
            title = "Series For User A",
            type = MediaType.Series,
            episodes = listOf(
                episodeSummary("ep-1", season = 1, number = 1),
                episodeSummary("ep-2", season = 1, number = 2),
            ),
        )
        val userBSeries = MediaDetail(
            ref = seriesRef,
            title = "Series For User B",
            type = MediaType.Series,
            episodes = listOf(
                episodeSummary("ep-1", season = 1, number = 1, watchedState = WatchedState(serverId, userB, MediaId("ep-1"), WatchStatus.Watched)),
                episodeSummary("ep-2", season = 1, number = 2),
            ),
        )
        val playbackGate = CompletableDeferred<Unit>()
        val detailsGate = CompletableDeferred<Unit>()
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore, sessionId = "session-a", userId = userA.value, token = "token-a")

        val datasource = FakePlaybackDatasource(
            detailsByRef = mapOf(
                ep2Ref to MediaDetail(ref = ep2Ref, title = "Episode Two", type = MediaType.Episode, seriesId = seriesId),
                seriesRef to userASeries,
            ),
            playbackGate = playbackGate,
            detailsGate = detailsGate,
            detailsGateRefs = setOf(ep2Ref),
        )
        val seriesCache = FakePlaybackSeriesDetailCache(
            initialEntries = mapOf((seriesRef to userB) to CachedSeriesEntry(userBSeries, cachedAtMs = 0L)),
            activeSessionCheck = { session ->
                me.paxton.yanamix.data.media.readStoredSession(serverId, settingsStore, tokenStore)?.let { current ->
                    current.sessionId == session.sessionId &&
                        current.user.id == session.user.id &&
                        current.accessToken == session.accessToken
                } ?: false
            },
        )
        val useCase = useCase(
            datasource = datasource,
            writeSession = false,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            seriesDetailCache = seriesCache,
        )

        val inFlight = async { useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)) }
        testScheduler.runCurrent()

        // Switch the active account to User B while User A's playback + episode detail are in flight.
        writeStoredSession(settingsStore, tokenStore, sessionId = "session-b", userId = userB.value, token = "token-b")
        playbackGate.complete(Unit)
        detailsGate.complete(Unit)

        val failure = assertIs<DomainResult.Failure>(inFlight.await())
        assertIs<PlaybackError.AuthenticationExpired>(
            failure.error,
            "Stale User A prepare must fail instead of installing a session after account switch",
        )

        assertEquals(listOf(seriesRef to userA), seriesCache.readRequests, "Cache read must bind to originating User A")
        assertEquals(userA, datasource.detailsSessionsByRef[seriesRef]?.single()?.user?.id, "Series fetch must use originating User A session")
        assertEquals(1, seriesCache.writeAttempts.size)
        assertEquals(0, seriesCache.committedWrites.size, "Write-back must be rejected after account switch")
        assertNull(seriesCache.storedEntry(seriesRef, userA), "User A must not be written after switching to User B")
        assertEquals(userBSeries, seriesCache.storedEntry(seriesRef, userB)?.detail, "User B cache must remain untouched")
    }

    @Test
    fun accountSwitchDuringInFlightSeriesFetchRejectsCacheWriteBack() = runTest {
        val seriesId = MediaId("series-1")
        val ep1Ref = MediaRef(serverId, MediaId("ep-1"))
        val seriesRef = MediaRef(serverId, seriesId)
        val userA = UserId("user-a")
        val userB = UserId("user-b")
        val userASeries = MediaDetail(
            ref = seriesRef,
            title = "Series For User A",
            type = MediaType.Series,
            episodes = listOf(episodeSummary("ep-1", season = 1, number = 1)),
        )
        val seriesGate = CompletableDeferred<Unit>()
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore, sessionId = "session-a", userId = userA.value, token = "token-a")

        val datasource = FakePlaybackDatasource(
            detailsByRef = mapOf(
                ep1Ref to MediaDetail(ref = ep1Ref, title = "Episode One", type = MediaType.Episode, seriesId = seriesId),
                seriesRef to userASeries,
            ),
            detailsGate = seriesGate,
            detailsGateRefs = setOf(seriesRef),
        )
        val seriesCache = FakePlaybackSeriesDetailCache(
            activeSessionCheck = { session ->
                me.paxton.yanamix.data.media.readStoredSession(serverId, settingsStore, tokenStore)?.let { current ->
                    current.sessionId == session.sessionId &&
                        current.user.id == session.user.id &&
                        current.accessToken == session.accessToken
                } ?: false
            },
        )
        val useCase = useCase(
            datasource = datasource,
            writeSession = false,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            seriesDetailCache = seriesCache,
        )

        val inFlight = async { useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)) }
        testScheduler.runCurrent()

        // Confirm series fetch is in flight for User A, then switch account to User B before it resolves.
        assertEquals(listOf(ep1Ref, seriesRef), datasource.detailsRefs)
        writeStoredSession(settingsStore, tokenStore, sessionId = "session-b", userId = userB.value, token = "token-b")
        seriesGate.complete(Unit)

        val failure = assertIs<DomainResult.Failure>(inFlight.await())
        assertIs<PlaybackError.AuthenticationExpired>(
            failure.error,
            "Stale User A prepare must fail when session changed during series fetch",
        )
        assertEquals(1, seriesCache.writeAttempts.size)
        assertEquals(0, seriesCache.committedWrites.size, "Write-back must be rejected when session changed during series fetch")
        assertNull(seriesCache.storedEntry(seriesRef, userA))
        assertNull(seriesCache.storedEntry(seriesRef, userB))
    }

    @Test
    fun cacheClearDuringInFlightSeriesFetchRejectsStaleWriteBack() = runTest {
        val seriesId = MediaId("series-1")
        val ep1Ref = MediaRef(serverId, MediaId("ep-1"))
        val seriesRef = MediaRef(serverId, seriesId)
        val userId = UserId("user-1")
        val preClearSeries = MediaDetail(
            ref = seriesRef,
            title = "Series Pre-Clear",
            type = MediaType.Series,
            episodes = listOf(episodeSummary("ep-1", season = 1, number = 1)),
        )
        val seriesGate = CompletableDeferred<Unit>()
        val datasource = FakePlaybackDatasource(
            detailsByRef = mapOf(
                ep1Ref to MediaDetail(ref = ep1Ref, title = "Episode One", type = MediaType.Episode, seriesId = seriesId),
                seriesRef to preClearSeries,
            ),
            detailsGate = seriesGate,
            detailsGateRefs = setOf(seriesRef),
        )
        val seriesCache = FakePlaybackSeriesDetailCache()
        val useCase = useCase(
            datasource = datasource,
            seriesDetailCache = seriesCache,
        )

        val inFlight = async { useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)) }
        testScheduler.runCurrent()

        // Clear cache while series fetch is in flight for the same user.
        assertEquals(listOf(ep1Ref, seriesRef), datasource.detailsRefs)
        seriesCache.invalidate()
        seriesGate.complete(Unit)

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(inFlight.await()).value
        assertEquals("Series Pre-Clear", prepared.media.episodeContext?.seriesTitle)
        assertEquals(1, seriesCache.writeAttempts.size)
        assertEquals(0, seriesCache.committedWrites.size, "Write-back must be rejected after in-flight cache clear")
        assertNull(seriesCache.storedEntry(seriesRef, userId))
    }

    @Test
    fun sameAccountRapidEpisodeSwitchPreventsLatePrepareFromReplacingActiveSession() = runTest {
        val seriesId = MediaId("series-1")
        val ep1Ref = MediaRef(serverId, MediaId("ep-1"))
        val ep2Ref = MediaRef(serverId, MediaId("ep-2"))
        val seriesRef = MediaRef(serverId, seriesId)
        val seriesDetail = MediaDetail(
            ref = seriesRef,
            title = "Series",
            type = MediaType.Series,
            episodes = listOf(
                episodeSummary("ep-1", season = 1, number = 1),
                episodeSummary("ep-2", season = 1, number = 2),
            ),
        )
        val ep1Gate = CompletableDeferred<Unit>()
        val reporter = FakePlaybackReporter()
        val datasource = FakePlaybackDatasource(
            detailsByRef = mapOf(
                ep1Ref to MediaDetail(ref = ep1Ref, title = "Episode One", type = MediaType.Episode, seriesId = seriesId),
                ep2Ref to MediaDetail(ref = ep2Ref, title = "Episode Two", type = MediaType.Episode, seriesId = seriesId),
                seriesRef to seriesDetail,
            ),
            detailsGate = ep1Gate,
            detailsGateRefs = setOf(ep1Ref),
            reporter = reporter,
        )
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore)
        val useCase = RealPlaybackUseCase(
            datasource = datasource,
            settingsStore = settingsStore,
            systemLanguageProvider = TestSystemLanguageProvider("en"),
            tokenStore = tokenStore,
            resolver = DefaultPlaybackResolver(),
            sessionManager = DefaultPlaybackSessionManager(),
            playerFactory = PlaybackTestMediaPlayerFactory(),
            trackSelectionRepository = RealTrackSelectionRepository(settingsStore),
        )

        val staleEp1 = async { useCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)) }
        testScheduler.runCurrent()

        val activeEp2 = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
        ).value
        assertIs<DomainResult.Success<Unit>>(useCase.reportStarted(activeEp2.session, 1.minutes))

        ep1Gate.complete(Unit)
        val staleFailure = assertIs<DomainResult.Failure>(staleEp1.await())
        assertIs<PlaybackError.MissingSession>(staleFailure.error)

        assertEquals(0, reporter.stops.size, "Late ep-1 prepare must not stop active ep-2 session")
        assertIs<DomainResult.Success<Unit>>(
            useCase.reportProgress(activeEp2.session, 2.minutes, PlaybackProgressReason.Checkpoint, isPaused = false),
        )
        assertEquals(listOf(ep2Ref.mediaId), reporter.progresses.map { it.mediaId })
        assertIs<DomainResult.Success<Unit>>(useCase.reportCompleted(activeEp2.session, 10.minutes))
        assertEquals(listOf(ep2Ref.mediaId), reporter.stops.map { it.mediaId })
    }

    @Test
    fun playbackFailureReturnsImmediatelyAndCancelsInFlightDetails() = runTest {
        val neverCompletingDetailsGate = CompletableDeferred<Unit>()
        var detailsCancelled = false
        val datasource = FakePlaybackDatasource(
            playbackResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("offline", cause = "network down")),
            detailsGate = neverCompletingDetailsGate,
            onDetailsCancelled = { detailsCancelled = true },
        )
        val useCase = useCase(datasource)

        val result = useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true))

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.NetworkFailure>(failure.error)
        assertTrue(detailsCancelled, "In-flight details call must be cancelled when playback fails")
    }

    @Test
    fun resolverFailureReturnsImmediatelyAndCancelsInFlightDetails() = runTest {
        val neverCompletingDetailsGate = CompletableDeferred<Unit>()
        var detailsCancelled = false
        val datasource = FakePlaybackDatasource(
            playback = datasourcePlaybackFixture(sources = emptyList()),
            detailsGate = neverCompletingDetailsGate,
            onDetailsCancelled = { detailsCancelled = true },
        )
        val useCase = useCase(datasource)

        val result = useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false))

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ResolverFailure>(failure.error)
        assertTrue(detailsCancelled, "In-flight details call must be cancelled when resolver fails")
    }

    @Test
    fun trackSelectionFailureReturnsResolverErrorAndCancelsInFlightDetails() = runTest {
        val neverCompletingDetailsGate = CompletableDeferred<Unit>()
        var detailsCancelled = false
        val datasource = FakePlaybackDatasource(
            detailsGate = neverCompletingDetailsGate,
            onDetailsCancelled = { detailsCancelled = true },
        )
        val failingTrackSelections = object : TrackSelectionRepository {
            override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> =
                DomainResult.Failure(DomainError.StorageFailure("disk read failed"))
            override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> =
                DomainResult.Success(Unit)
            override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = flowOf(null)
        }
        val useCase = useCase(
            datasource = datasource,
            trackSelectionRepository = failingTrackSelections,
        )

        val result = useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false))

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ResolverFailure>(failure.error)
        assertTrue(detailsCancelled, "In-flight details call must be cancelled when track selection read fails")
    }

    @Test
    fun detailsFailureAbortsOnlyWhenResumeIsTrue() = runTest {
        val failingDetailsDatasource = FakePlaybackDatasource(
            detailsResultsByRef = mapOf(
                mediaRef to DatasourceResult.Failure(DatasourceError.NetworkFailure("detail failed")),
            ),
        )
        val useCase = useCase(failingDetailsDatasource)

        val resumeResult = useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = true))
        val failure = assertIs<DomainResult.Failure>(resumeResult)
        assertIs<PlaybackError.NetworkFailure>(failure.error)

        val freshResult = useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false))
        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(freshResult).value
        assertNull(prepared.media.title)
        assertNull(prepared.media.episodeContext)
        assertNull(prepared.resumePosition)
    }

    @Test
    fun seriesFetchFailureDegradesEpisodeContextToNull() = runTest {
        val seriesId = MediaId("series-1")
        val episodeRef = MediaRef(serverId, MediaId("ep-1"))
        val seriesRef = MediaRef(serverId, seriesId)
        val datasource = FakePlaybackDatasource(
            detailsByRef = mapOf(
                episodeRef to MediaDetail(ref = episodeRef, title = "Episode One", type = MediaType.Episode, seriesId = seriesId),
            ),
            detailsResultsByRef = mapOf(
                seriesRef to DatasourceResult.Failure(DatasourceError.NetworkFailure("series offline")),
            ),
        )
        val seriesCache = FakePlaybackSeriesDetailCache()
        val useCase = useCase(
            datasource = datasource,
            seriesDetailCache = seriesCache,
        )

        val prepared = assertIs<DomainResult.Success<PreparedPlayback>>(
            useCase.prepare(PlaybackPrepareRequest(episodeRef, resume = false)),
        ).value

        assertEquals("Episode One", prepared.media.title)
        assertNull(prepared.media.episodeContext)
        assertEquals(0, seriesCache.writeAttempts.size)
    }

    @Test
    fun cancellingInFlightPrepareCancelsBothPlaybackAndDetailsAndRethrowsCancellation() = runTest {
        val playbackGate = CompletableDeferred<Unit>()
        val detailsGate = CompletableDeferred<Unit>()
        var playbackCancelled = false
        var detailsCancelled = false
        val datasource = FakePlaybackDatasource(
            playbackGate = playbackGate,
            detailsGate = detailsGate,
            onPlaybackCancelled = { playbackCancelled = true },
            onDetailsCancelled = { detailsCancelled = true },
        )
        val useCase = useCase(datasource)

        val job = async { useCase.prepare(PlaybackPrepareRequest(mediaRef, resume = false)) }
        testScheduler.runCurrent()

        assertEquals(1, datasource.playbackCalls)
        assertEquals(1, datasource.detailsCalls)

        job.cancel()
        assertFailsWith<CancellationException> { job.await() }
        assertTrue(playbackCancelled, "In-flight playback call must be cancelled when prepare is cancelled")
        assertTrue(detailsCancelled, "In-flight details call must be cancelled when prepare is cancelled")
    }

    private fun episodeSummary(
        id: String,
        season: Int,
        number: Int,
        watchedState: WatchedState? = null,
    ): EpisodeSummary = EpisodeSummary(
        id = MediaId(id),
        title = "Episode $number",
        seasonNumber = season,
        episodeNumber = number,
        watchedState = watchedState,
    )

    private suspend fun useCase(
        datasource: MediaDatasource,
        writeSession: Boolean = true,
        playerFactory: me.paxton.yanamix.videoplayer.api.MediaPlayerFactory = PlaybackTestMediaPlayerFactory(),
        systemLanguageTag: String? = "en",
        settings: Map<String, String> = emptyMap(),
        settingsStore: MemorySettingsStore = MemorySettingsStore(),
        tokenStore: MemoryTokenStore = MemoryTokenStore(),
        trackSelectionRepository: TrackSelectionRepository = RealTrackSelectionRepository(settingsStore),
        playbackTracksCache: PlaybackTracksCache? = null,
        playbackCacheCoordinator: CacheInFlightCoordinator = CacheInFlightCoordinator(),
        seriesDetailCache: PlaybackSeriesDetailCache? = null,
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
            trackSelectionRepository = trackSelectionRepository,
            playbackTracksCache = playbackTracksCache,
            playbackCacheCoordinator = playbackCacheCoordinator,
            seriesDetailCache = seriesDetailCache,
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
        private val detailsResultsByRef: Map<MediaRef, DatasourceResult<MediaDetail>> = emptyMap(),
        private val playbackSeriesContextByRef: Map<MediaRef, MediaDetail> = emptyMap(),
        private val reporter: DatasourcePlaybackReporter? = FakePlaybackReporter(),
        private val playbackGate: CompletableDeferred<Unit>? = null,
        private val detailsGate: CompletableDeferred<Unit>? = null,
        private val detailsGateRefs: Set<MediaRef>? = null,
        private val playbackDelayMs: Long = 0L,
        private val detailsDelayByRefMs: Map<MediaRef, Long> = emptyMap(),
        private val onPlaybackCancelled: (() -> Unit)? = null,
        private val onDetailsCancelled: (() -> Unit)? = null,
    ) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()
        var playbackCalls = 0
        var detailsCalls = 0
        val detailsRefs = mutableListOf<MediaRef>()
        val detailsSessionsByRef = mutableMapOf<MediaRef, MutableList<DatasourceAuthSession>>()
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
            detailsRefs += ref
            detailsSessionsByRef.getOrPut(ref) { mutableListOf() }.add(session)
            try {
                detailsDelayByRefMs[ref]?.takeIf { it > 0L }?.let { delay(it) }
                if (detailsGateRefs == null || ref in detailsGateRefs) {
                    detailsGate?.await()
                }
            } catch (cancelled: CancellationException) {
                onDetailsCancelled?.invoke()
                throw cancelled
            }
            return detailsResultsByRef[ref] ?: DatasourceResult.Success(detailsByRef[ref] ?: detail)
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
            try {
                if (playbackDelayMs > 0L) delay(playbackDelayMs)
                playbackGate?.await()
            } catch (cancelled: CancellationException) {
                onPlaybackCancelled?.invoke()
                throw cancelled
            }
            return playbackResult
        }
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = reporter

        private fun <T> unsupported(): DatasourceResult<T> = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private data class CachedSeriesEntry(
        val detail: MediaDetail,
        val cachedAtMs: Long,
    )

    private class FakePlaybackSeriesDetailCache(
        initialEntries: Map<Pair<MediaRef, UserId>, CachedSeriesEntry> = emptyMap(),
        private val clock: () -> Long = { 0L },
        private val maxAgeMs: Long = 12 * 60 * 60 * 1000L,
        private val activeSessionCheck: suspend (DatasourceAuthSession) -> Boolean = { true },
    ) : PlaybackSeriesDetailCache {
        private val entries = initialEntries.toMutableMap()
        private var generation: Long = 0L
        val readRequests = mutableListOf<Pair<MediaRef, UserId>>()
        val writeAttempts = mutableListOf<Pair<MediaRef, UserId>>()
        val committedWrites = mutableListOf<Pair<MediaRef, UserId>>()

        fun storedEntry(seriesRef: MediaRef, userId: UserId): CachedSeriesEntry? = entries[seriesRef to userId]

        fun invalidate() {
            entries.clear()
            generation += 1L
        }

        override fun captureCacheGeneration(serverId: ServerId, userId: UserId): Any = generation

        override suspend fun readFresh(seriesRef: MediaRef, userId: UserId): MediaDetail? {
            readRequests += seriesRef to userId
            val entry = entries[seriesRef to userId] ?: return null
            if (maxAgeMs == 0L || (clock() - entry.cachedAtMs) >= maxAgeMs) return null
            return entry.detail
        }

        override suspend fun writeFullSeriesDetailIfSessionMatches(
            session: DatasourceAuthSession,
            seriesRef: MediaRef,
            fullDetail: MediaDetail,
            expectedGeneration: Any?,
            canCommit: () -> Boolean,
        ): Boolean {
            writeAttempts += seriesRef to session.user.id
            if (!activeSessionCheck(session)) return false
            if (expectedGeneration != null && expectedGeneration != generation) return false
            if (!canCommit()) return false
            entries[seriesRef to session.user.id] = CachedSeriesEntry(fullDetail, clock())
            committedWrites += seriesRef to session.user.id
            return true
        }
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

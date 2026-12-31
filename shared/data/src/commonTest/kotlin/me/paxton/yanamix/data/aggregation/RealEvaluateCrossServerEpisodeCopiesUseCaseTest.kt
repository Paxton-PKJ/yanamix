package me.paxton.yanamix.data.aggregation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeUnavailableReason
import me.paxton.yanamix.domain.aggregation.EpisodeMediaDelivery
import me.paxton.yanamix.domain.aggregation.EpisodeRecommendationReason
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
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
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider

class RealEvaluateCrossServerEpisodeCopiesUseCaseTest {
    @Test
    fun defaultVideoQualityPresetPrefersResolutionBeforeDelivery() = runTest {
        val current = server("current")
        val transcoded = server("transcoded")
        val direct = server("direct")
        val repository = EpisodeRepository(
            details = mapOf(
                ref(current, "series") to seriesDetail(current, "series", episode(current, "current-e5", 2, 5)),
                ref(transcoded, "series") to seriesDetail(transcoded, "series", episode(transcoded, "transcoded-e5", 2, 5)),
                ref(direct, "series") to seriesDetail(direct, "series", episode(direct, "direct-e5", 2, 5)),
            ),
        )
        val playback = ResolvingPlaybackUseCase(
            mapOf(
                ref(transcoded, "transcoded-e5") to successMedia("t", PlayerMediaDelivery.Transcoded, 3840, 2160, 30_000_000),
                ref(direct, "direct-e5") to successMedia("d", PlayerMediaDelivery.Direct, 1920, 1080, 8_000_000),
            ),
        )
        val result = evaluator(repository, playback).evaluate(
            currentSeriesRef = ref(current, "series"),
            selectedEpisodeRef = ref(current, "current-e5"),
            seriesMatches = listOf(match(current, true), match(direct), match(transcoded)),
        )

        val evaluation = assertIs<DomainResult.Success<*>>(result).value as me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
        assertEquals(transcoded, evaluation.recommendedServerId)
        assertEquals(ref(transcoded, "transcoded-e5"), evaluation.recommendedEpisodeRef)
        assertEquals(EpisodeRecommendationReason.HigherResolution, evaluation.recommendationReason)
        assertIs<CrossServerEpisodeAvailability.CurrentServer>(evaluation.candidates.first().availability)
        assertEquals(listOf(ref(direct, "direct-e5"), ref(transcoded, "transcoded-e5")), playback.resolvedRefs)
    }

    @Test
    fun bitrateThenInputOrderBreakTiesWithoutMagicScore() = runTest {
        val current = server("current")
        val low = server("low")
        val highBitrate = server("high-bitrate")
        val sameQualityLater = server("same-later")
        val repository = EpisodeRepository(
            listOf(current, low, highBitrate, sameQualityLater).associate { server ->
                ref(server, "series") to seriesDetail(server, "series", episode(server, "$server-e1", 1, 1))
            },
        )
        val playback = ResolvingPlaybackUseCase(
            mapOf(
                ref(low, "$low-e1") to successMedia("low", PlayerMediaDelivery.Direct, 1920, 1080, 5_000_000),
                ref(highBitrate, "$highBitrate-e1") to successMedia("high", PlayerMediaDelivery.Direct, 1920, 1080, 12_000_000),
                ref(sameQualityLater, "$sameQualityLater-e1") to successMedia("later", PlayerMediaDelivery.Direct, 1920, 1080, 12_000_000),
            ),
        )

        val result = evaluator(repository, playback).evaluate(
            ref(current, "series"),
            ref(current, "$current-e1"),
            listOf(match(current, true), match(low), match(highBitrate), match(sameQualityLater)),
        )
        val evaluation = (result as DomainResult.Success).value

        assertEquals(highBitrate, evaluation.recommendedServerId)
        assertEquals(EpisodeRecommendationReason.ServerOrder, evaluation.recommendationReason)
        val quality = assertIs<CrossServerEpisodeAvailability.Available>(evaluation.candidates[2].availability).quality
        assertEquals(EpisodeMediaDelivery.Direct, quality.delivery)
        assertEquals("hevc", quality.videoCodec)
        assertEquals("aac", quality.audioCodec)
        assertEquals(2, quality.subtitleCount)
    }

    @Test
    fun higherResolutionWinsWhenDeliveryMatches() = runTest {
        val current = server("current")
        val hd = server("hd")
        val uhd = server("uhd")
        val repository = EpisodeRepository(
            listOf(current, hd, uhd).associate { server ->
                ref(server, "series") to seriesDetail(server, "series", episode(server, "${server.value}-e1", 1, 1))
            },
        )
        val playback = ResolvingPlaybackUseCase(
            mapOf(
                ref(hd, "${hd.value}-e1") to successMedia("hd", PlayerMediaDelivery.Direct, 1920, 1080, 20_000_000),
                ref(uhd, "${uhd.value}-e1") to successMedia("uhd", PlayerMediaDelivery.Direct, 3840, 2160, 10_000_000),
            ),
        )

        val result = evaluator(repository, playback).evaluate(
            ref(current, "series"),
            ref(current, "${current.value}-e1"),
            listOf(match(current, true), match(hd), match(uhd)),
        )
        val evaluation = (result as DomainResult.Success).value

        assertEquals(uhd, evaluation.recommendedServerId)
        assertEquals(EpisodeRecommendationReason.HigherResolution, evaluation.recommendationReason)
    }

    @Test
    fun currentServerReusesProvidedSourcesAndCanWinWithoutAnotherPlaybackResolve() = runTest {
        val current = server("current")
        val other = server("other")
        val repository = EpisodeRepository(
            mapOf(
                ref(current, "series") to seriesDetail(current, "series", episode(current, "current-e1", 1, 1)),
                ref(other, "series") to seriesDetail(other, "series", episode(other, "other-e1", 1, 1)),
            ),
        )
        val playback = ResolvingPlaybackUseCase(
            mapOf(
                ref(other, "other-e1") to successMedia("other", PlayerMediaDelivery.Direct, 1920, 1080, 8_000_000),
            ),
        )
        val currentSources = (successMedia(
            "current",
            PlayerMediaDelivery.Transcoded,
            3840,
            2160,
            24_000_000,
        ) as DomainResult.Success).value.sources

        val result = evaluator(repository, playback).evaluate(
            currentSeriesRef = ref(current, "series"),
            selectedEpisodeRef = ref(current, "current-e1"),
            seriesMatches = listOf(match(current, true), match(other)),
            currentSources = currentSources,
        )
        val evaluation = (result as DomainResult.Success).value

        assertEquals(current, evaluation.recommendedServerId)
        assertEquals(EpisodeRecommendationReason.HigherResolution, evaluation.recommendationReason)
        assertEquals(listOf(ref(other, "other-e1")), playback.resolvedRefs)
        val currentAvailability = assertIs<CrossServerEpisodeAvailability.CurrentServer>(
            evaluation.candidates.first().availability,
        )
        assertEquals("current-source", currentAvailability.quality?.sourceId)
    }

    @Test
    fun currentOnlyAvailableSourceUsesOnlyAvailableReason() = runTest {
        val current = server("current")
        val currentRef = ref(current, "movie")
        val repository = EpisodeRepository(mapOf(currentRef to MediaDetail(currentRef, "Movie", MediaType.Movie)))
        val playback = ResolvingPlaybackUseCase(emptyMap())
        val currentSources = (successMedia(
            "current",
            PlayerMediaDelivery.Direct,
            1920,
            1080,
            8_000_000,
        ) as DomainResult.Success).value.sources

        val result = evaluator(repository, playback).evaluate(
            currentSeriesRef = currentRef,
            selectedEpisodeRef = currentRef,
            seriesMatches = listOf(match(current, current = true, media = "movie", type = MediaType.Movie)),
            currentSources = currentSources,
        )
        val evaluation = (result as DomainResult.Success).value

        assertEquals(current, evaluation.recommendedServerId)
        assertEquals(EpisodeRecommendationReason.OnlyAvailable, evaluation.recommendationReason)
        assertEquals(emptyList(), playback.resolvedRefs)
    }

    @Test
    fun missingEpisodeAndPlaybackFailuresRemainDistinctAndNoCandidateIsInvented() = runTest {
        val current = server("current")
        val missing = server("missing")
        val auth = server("auth")
        val network = server("network")
        val response = server("response")
        val serverFailure = server("server")
        val noSource = server("no-source")
        val others = listOf(auth, network, response, serverFailure, noSource)
        val details = buildMap {
            put(ref(current, "series"), seriesDetail(current, "series", episode(current, "current-e3", 1, 3)))
            put(ref(missing, "series"), seriesDetail(missing, "series", episode(missing, "missing-e4", 1, 4)))
            others.forEach { put(ref(it, "series"), seriesDetail(it, "series", episode(it, "$it-e3", 1, 3))) }
        }
        val playback = ResolvingPlaybackUseCase(
            mapOf(
                ref(auth, "$auth-e3") to DomainResult.Failure(PlaybackError.AuthenticationExpired("expired")),
                ref(network, "$network-e3") to DomainResult.Failure(PlaybackError.NetworkFailure("offline")),
                ref(response, "$response-e3") to DomainResult.Failure(PlaybackError.ResponseFailure("503")),
                ref(serverFailure, "$serverFailure-e3") to DomainResult.Failure(PlaybackError.ResolverFailure("bad media")),
                ref(noSource, "$noSource-e3") to DomainResult.Success(PlayerMedia("empty", emptyList())),
            ),
        )

        val result = evaluator(EpisodeRepository(details), playback).evaluate(
            ref(current, "series"),
            ref(current, "current-e3"),
            listOf(match(current, true), match(missing)) + others.map { match(it) },
        )
        val evaluation = (result as DomainResult.Success).value

        assertNull(evaluation.recommendedServerId)
        assertNull(evaluation.recommendationReason)
        assertIs<CrossServerEpisodeUnavailableReason.MissingEpisode>(evaluation.reasonAt(1))
        assertIs<CrossServerEpisodeUnavailableReason.Authentication>(evaluation.reasonAt(2))
        assertIs<CrossServerEpisodeUnavailableReason.Network>(evaluation.reasonAt(3))
        assertIs<CrossServerEpisodeUnavailableReason.Response>(evaluation.reasonAt(4))
        assertIs<CrossServerEpisodeUnavailableReason.Server>(evaluation.reasonAt(5))
        assertIs<CrossServerEpisodeUnavailableReason.NoMediaSource>(evaluation.reasonAt(6))
    }

    @Test
    fun movieCopiesResolveMatchedMediaDirectlyAndKeepCurrentServerReadOnly() = runTest {
        val current = server("current")
        val other = server("other")
        val currentMovie = ref(current, "movie")
        val otherMovie = ref(other, "other-movie")
        val repository = EpisodeRepository(
            mapOf(currentMovie to MediaDetail(currentMovie, "Movie", MediaType.Movie)),
        )
        val playback = ResolvingPlaybackUseCase(
            mapOf(otherMovie to successMedia("other", PlayerMediaDelivery.Direct, 1920, 1080, 8_000_000)),
        )

        val result = evaluator(repository, playback).evaluate(
            currentMovie,
            currentMovie,
            listOf(
                match(current, current = true, media = "movie", type = MediaType.Movie),
                match(other, media = "other-movie", type = MediaType.Movie),
            ),
        )
        val evaluation = assertIs<DomainResult.Success<*>>(result).value as
            me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation

        assertEquals(other, evaluation.recommendedServerId)
        assertEquals(otherMovie, evaluation.recommendedEpisodeRef)
        assertEquals(listOf(otherMovie), playback.resolvedRefs)
        assertIs<CrossServerEpisodeAvailability.CurrentServer>(evaluation.candidates.first().availability)
        assertNull(evaluation.candidates.last().seasonNumber)
        assertNull(evaluation.candidates.last().episodeNumber)
    }

    @Test
    fun sourceEpisodeWithoutSeasonIdentityFailsExplicitlyBeforeResolvingPlayback() = runTest {
        val current = server("current")
        val repository = EpisodeRepository(
            mapOf(ref(current, "series") to seriesDetail(current, "series", episode(current, "e", null, 1))),
        )
        val playback = ResolvingPlaybackUseCase(emptyMap())

        val result = evaluator(repository, playback).evaluate(
            ref(current, "series"), ref(current, "e"), listOf(match(current, true)),
        )

        assertIs<DomainError.Validation>(assertIs<DomainResult.Failure>(result).error)
        assertEquals(emptyList(), playback.resolvedRefs)
    }

    @Test
    fun evaluateMatchReusesSourceDetailWithoutFetchingCurrentSeriesAgain() = runTest {
        val current = server("current")
        val otherA = server("other-a")
        val otherB = server("other-b")
        val currentDetail = seriesDetail(current, "series", episode(current, "current-e1", 1, 1))
        val repository = EpisodeRepository(
            mapOf(
                ref(otherA, "series") to seriesDetail(otherA, "series", episode(otherA, "otherA-e1", 1, 1)),
                ref(otherB, "series") to seriesDetail(otherB, "series", episode(otherB, "otherB-e1", 1, 1)),
            ),
        )
        val playback = ResolvingPlaybackUseCase(
            mapOf(
                ref(otherA, "otherA-e1") to successMedia("a", PlayerMediaDelivery.Direct, 1920, 1080, 8_000_000),
                ref(otherB, "otherB-e1") to successMedia("b", PlayerMediaDelivery.Transcoded, 3840, 2160, 24_000_000),
            ),
        )
        val currentSources = (successMedia(
            "current",
            PlayerMediaDelivery.Direct,
            1920,
            1080,
            10_000_000,
        ) as DomainResult.Success).value.sources
        val useCase = evaluator(repository, playback)

        val currentCandidate = assertIs<DomainResult.Success<me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate>>(
            useCase.evaluateMatch(
                sourceDetail = currentDetail,
                selectedEpisodeRef = ref(current, "current-e1"),
                match = match(current, current = true),
                currentSources = currentSources,
            ),
        ).value
        assertIs<CrossServerEpisodeAvailability.CurrentServer>(currentCandidate.availability)
        assertEquals(emptyList(), repository.requestedRefs)
        assertEquals(emptyList(), playback.resolvedRefs)

        val candidateA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate>>(
            useCase.evaluateMatch(
                sourceDetail = currentDetail,
                selectedEpisodeRef = ref(current, "current-e1"),
                match = match(otherA),
            ),
        ).value
        val candidateB = assertIs<DomainResult.Success<me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate>>(
            useCase.evaluateMatch(
                sourceDetail = currentDetail,
                selectedEpisodeRef = ref(current, "current-e1"),
                match = match(otherB),
            ),
        ).value

        assertIs<CrossServerEpisodeAvailability.Available>(candidateA.availability)
        assertIs<CrossServerEpisodeAvailability.Available>(candidateB.availability)
        assertEquals(listOf(ref(otherA, "series"), ref(otherB, "series")), repository.requestedRefs)
        assertEquals(listOf(ref(otherA, "otherA-e1"), ref(otherB, "otherB-e1")), playback.resolvedRefs)
    }

    @Test
    fun evaluateMatchEvaluatesMovieDirectlyWithoutFetchingAnyDetails() = runTest {
        val current = server("current")
        val other = server("other")
        val currentMovie = ref(current, "movie")
        val otherMovie = ref(other, "other-movie")
        val currentDetail = MediaDetail(currentMovie, "Movie", MediaType.Movie)
        val repository = EpisodeRepository(emptyMap())
        val playback = ResolvingPlaybackUseCase(
            mapOf(otherMovie to successMedia("other", PlayerMediaDelivery.Direct, 1920, 1080, 8_000_000)),
        )
        val useCase = evaluator(repository, playback)

        val candidate = assertIs<DomainResult.Success<me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate>>(
            useCase.evaluateMatch(
                sourceDetail = currentDetail,
                selectedEpisodeRef = currentMovie,
                match = match(other, media = "other-movie", type = MediaType.Movie),
            ),
        ).value

        assertIs<CrossServerEpisodeAvailability.Available>(candidate.availability)
        assertEquals(emptyList(), repository.requestedRefs)
        assertEquals(listOf(otherMovie), playback.resolvedRefs)
    }

    private fun me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation.reasonAt(index: Int) =
        (candidates[index].availability as CrossServerEpisodeAvailability.Unavailable).reason

    private fun server(value: String) = ServerId(value)

    private fun evaluator(
        repository: MediaRepository,
        playback: PlaybackUseCase,
        selections: Map<MediaRef, UserTrackSelection?> = emptyMap(),
    ) = RealEvaluateCrossServerEpisodeCopiesUseCase(
        mediaRepository = repository,
        playbackUseCase = playback,
        trackSelectionRepository = SelectionRepository(selections),
        settingsStore = MemorySettingsStore(),
        systemLanguageProvider = object : SystemLanguageProvider {
            override fun currentLanguageTag(): String = "en"
        },
    )
    private fun ref(server: ServerId, media: String) = MediaRef(server, MediaId(media))

    private fun match(
        server: ServerId,
        current: Boolean = false,
        media: String = "series",
        type: MediaType = MediaType.Series,
    ) = MediaMatch(
        ref = ref(server, media),
        server = ServerProfile(server, server.value, "https://${server.value}", participatesInAggregation = true),
        item = MediaItem(ref(server, media), if (type == MediaType.Movie) "Movie" else "Series", type),
        confidence = MatchConfidence.Strong,
        isCurrentServer = current,
    )

    private fun episode(server: ServerId, id: String, season: Int?, number: Int?) =
        EpisodeSummary(MediaId(id), "Episode", season, number)

    private fun seriesDetail(server: ServerId, id: String, vararg episodes: EpisodeSummary) = MediaDetail(
        ref = ref(server, id),
        title = "Series",
        type = MediaType.Series,
        episodes = episodes.toList(),
    )

    private fun successMedia(
        id: String,
        delivery: PlayerMediaDelivery,
        width: Int,
        height: Int,
        bitrate: Long,
    ): DomainResult<PlayerMedia> = DomainResult.Success(
        PlayerMedia(
            id = id,
            sources = listOf(
                PlayerMediaSource(
                    id = "$id-source",
                    uri = "https://media/$id",
                    delivery = delivery,
                    container = "mkv",
                    sizeBytes = 1_000,
                    tracks = PlayerTracks(
                        video = listOf(PlayerVideoTrack("video", "hevc", width = width, height = height, bitrate = bitrate, videoRangeType = "HDR10")),
                        audio = listOf(PlayerAudioTrack("audio", "aac", channels = 6, channelLayout = "5.1", isDefault = true)),
                        subtitles = listOf(
                            me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack("s1"),
                            me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack("s2"),
                        ),
                    ),
                ),
            ),
        ),
    )

    private class EpisodeRepository(
        private val details: Map<MediaRef, MediaDetail>,
    ) : MediaRepository {
        val requestedRefs = mutableListOf<MediaRef>()

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = error("not used")
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = error("not used")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("not used")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> {
            requestedRefs += ref
            return details[ref]?.let(DomainResult<MediaDetail>::Success)
                ?: DomainResult.Failure(DomainError.NotFound("missing detail"))
        }
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = error("not used")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not used")
    }

    private class ResolvingPlaybackUseCase(
        private val results: Map<MediaRef, DomainResult<PlayerMedia>>,
    ) : PlaybackUseCase {
        val resolvedRefs = mutableListOf<MediaRef>()

        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> {
            resolvedRefs += ref
            return results.getValue(ref)
        }
        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("must not prepare playback")
        override suspend fun reportStarted(session: PlaybackSessionRef, position: kotlin.time.Duration): DomainResult<Unit> = error("must not report")
        override suspend fun reportProgress(session: PlaybackSessionRef, position: kotlin.time.Duration, reason: PlaybackProgressReason, isPaused: Boolean): DomainResult<Unit> = error("must not report")
        override suspend fun reportCompleted(session: PlaybackSessionRef, position: kotlin.time.Duration): DomainResult<Unit> = error("must not report")
        override suspend fun reportStopped(session: PlaybackSessionRef, position: kotlin.time.Duration): DomainResult<Unit> = error("must not report")
        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> = error("must not close")
    }

    private class SelectionRepository(
        private val selections: Map<MediaRef, UserTrackSelection?>,
    ) : TrackSelectionRepository {
        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> =
            DomainResult.Success(selections[ref])

        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> =
            error("must not write selection")

        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = flowOf(selections[ref])
    }

    private class MemorySettingsStore : SettingsStore {
        override suspend fun readString(key: String): String? = null
        override suspend fun writeString(key: String, value: String?) = error("must not write settings")
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = error("must not write settings")
    }
}

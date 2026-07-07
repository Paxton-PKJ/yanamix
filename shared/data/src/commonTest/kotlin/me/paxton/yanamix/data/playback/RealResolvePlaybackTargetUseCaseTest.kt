package me.paxton.yanamix.data.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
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
import me.paxton.yanamix.domain.repository.MediaRepository

class RealResolvePlaybackTargetUseCaseTest {
    private val serverId = ServerId("server-1")
    private val seriesRef = MediaRef(serverId, MediaId("series-1"))

    @Test
    fun seriesResolvesMostRecentUnfinishedEpisode() = runTest {
        val detail = seriesDetail(
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Watched, lastPlayed = "2026-01-01T00:00:00Z"),
                episode("e2", 1, 2, WatchStatus.InProgress, lastPlayed = "2026-03-01T00:00:00Z"),
                episode("e3", 1, 3, WatchStatus.InProgress, lastPlayed = "2026-02-01T00:00:00Z"),
            ),
        )
        val useCase = RealResolvePlaybackTargetUseCase(FakeMediaRepository(detail))

        val result = assertIs<DomainResult.Success<MediaRef>>(useCase.resolve(seriesRef))
        assertEquals(MediaRef(serverId, MediaId("e2")), result.value)
    }

    @Test
    fun seriesWithoutHistoryResolvesFirstEpisode() = runTest {
        val detail = seriesDetail(
            episodes = listOf(
                episode("e2", 1, 2, WatchStatus.Unwatched),
                episode("e1", 1, 1, WatchStatus.Unwatched),
            ),
        )
        val useCase = RealResolvePlaybackTargetUseCase(FakeMediaRepository(detail))

        val result = assertIs<DomainResult.Success<MediaRef>>(useCase.resolve(seriesRef))
        assertEquals(MediaRef(serverId, MediaId("e1")), result.value)
    }

    @Test
    fun movieResolvesToItself() = runTest {
        val movieRef = MediaRef(serverId, MediaId("movie-1"))
        val detail = MediaDetail(ref = movieRef, title = "Movie", type = MediaType.Movie)
        val useCase = RealResolvePlaybackTargetUseCase(FakeMediaRepository(detail))

        val result = assertIs<DomainResult.Success<MediaRef>>(useCase.resolve(movieRef))
        assertEquals(movieRef, result.value)
    }

    @Test
    fun detailsFailurePropagates() = runTest {
        val useCase = RealResolvePlaybackTargetUseCase(FakeMediaRepository(null))

        assertIs<DomainResult.Failure>(useCase.resolve(seriesRef))
    }

    private fun seriesDetail(episodes: List<EpisodeSummary>): MediaDetail = MediaDetail(
        ref = seriesRef,
        title = "Series",
        type = MediaType.Series,
        episodes = episodes,
    )

    private fun episode(
        id: String,
        season: Int,
        number: Int,
        status: WatchStatus,
        lastPlayed: String? = null,
    ): EpisodeSummary = EpisodeSummary(
        id = MediaId(id),
        title = "Episode $id",
        seasonNumber = season,
        episodeNumber = number,
        watchedState = WatchedState(
            serverId = serverId,
            userId = UserId("user-1"),
            mediaId = MediaId(id),
            status = status,
            position = if (status == WatchStatus.InProgress) PlaybackPosition(kotlin.time.Duration.ZERO) else null,
            lastPlayedDate = lastPlayed?.let { Instant.parse(it) },
        ),
    )

    private class FakeMediaRepository(private val detail: MediaDetail?) : MediaRepository {
        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = error("not needed")
        override suspend fun latest(query: MediaQuery): DomainResult<List<MediaItem>> = error("not needed")
        override suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> = error("not needed")
        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery): DomainResult<List<me.paxton.yanamix.domain.media.Genre>> = error("not needed")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("not needed")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
            detail?.let { DomainResult.Success(it) } ?: DomainResult.Failure(DomainError.NotFound("missing"))
        override suspend fun personDetails(ref: me.paxton.yanamix.domain.id.PersonRef) = error("not needed")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not needed")
    }
}

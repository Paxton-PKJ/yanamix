package me.paxton.yanamix.data.playback

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.data.fake.fakeMediaDetail
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.PlaybackHistory
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.videoplayer.api.CachedPlaybackSource
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack

class FakePlaybackUseCase(
    private val onHistoryUpsert: (PlaybackHistory) -> Unit = {},
) : PlaybackUseCase, CachedPlaybackTracksSource {

    private val sessions = mutableMapOf<PlaybackSessionId, PlaybackPrepareRequest>()

    /**
     * fake 环境背后没有 SQL 缓存，故文件固有部分的读永远「本地没有」（ADR-0057）。
     * 与 [me.paxton.yanamix.data.fake.FakeMediaRepository.cachedSummary] 同理：这不是降级兜底，
     * 而是真实答复——详情页据此照旧等真协商（在 fake 环境里那也是立刻返回的）。
     */
    override suspend fun cachedPlaybackTracks(ref: MediaRef): DomainResult<List<CachedPlaybackSource>> =
        DomainResult.Failure(DomainError.NotFound("Fake playback use case has no local track cache"))

    override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> {
        val detail = fakeMediaDetail(request.ref)
            ?: return DomainResult.Failure(DomainError.NotFound("Media not found"))

        val media = fakePlayerMedia(request.ref, detail.title, detail.runtime)

        val sessionId = PlaybackSessionId("session-${request.ref.mediaId.value}")
        val session = PlaybackSessionRef(sessionId)
        sessions[sessionId] = request

        return DomainResult.Success(PreparedPlayback(media, session))
    }

    override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> {
        val detail = fakeMediaDetail(ref)
            ?: return DomainResult.Failure(DomainError.NotFound("Media not found"))
        return DomainResult.Success(fakePlayerMedia(ref, detail.title, detail.runtime))
    }

    private fun fakePlayerMedia(
        ref: MediaRef,
        title: String,
        runtime: Duration?,
    ): PlayerMedia {
        val sourceId = "src-${ref.mediaId.value}"
        val fakeTracks = PlayerTracks(
            video = listOf(
                PlayerVideoTrack("v1", "h264", displayName = "1080p", width = 1920, height = 1080, bitrate = 5_000_000),
                PlayerVideoTrack("v2", "h264", displayName = "720p", width = 1280, height = 720, bitrate = 2_500_000),
            ),
            audio = listOf(
                PlayerAudioTrack("a1", "aac", "zho", "中文", isDefault = true),
                PlayerAudioTrack("a2", "aac", "eng", "English"),
            ),
            subtitles = listOf(
                PlayerSubtitleTrack("s1", "srt", "zho", "中文"),
                PlayerSubtitleTrack("s2", "srt", "eng", "English"),
            ),
        )

        return PlayerMedia(
            id = ref.mediaId.value,
            title = title,
            duration = runtime ?: 10.minutes,
            tracks = fakeTracks,
            sources = listOf(
                PlayerMediaSource(
                    id = sourceId,
                    uri = "fake://stream/${ref.serverId.value}/${ref.mediaId.value}",
                    container = "mp4",
                    mimeType = "video/mp4",
                    tracks = fakeTracks,
                ),
            ),
        )
    }

    override suspend fun reportProgress(
        session: PlaybackSessionRef,
        position: Duration,
        reason: PlaybackProgressReason,
        isPaused: Boolean,
    ): DomainResult<Unit> {
        val request = sessions[session.id]
            ?: return DomainResult.Failure(PlaybackError.MissingSession("Session not found"))
        val ref = request.ref
        onHistoryUpsert(
            PlaybackHistory(
                serverId = ref.serverId,
                userId = UserId("u1"),
                mediaId = ref.mediaId,
                position = PlaybackPosition(position),
                status = WatchStatus.InProgress,
            )
        )
        return DomainResult.Success(Unit)
    }

    override suspend fun reportStarted(
        session: PlaybackSessionRef,
        position: Duration,
    ): DomainResult<Unit> {
        return reportProgress(session, position, PlaybackProgressReason.Checkpoint)
    }

    override suspend fun reportCompleted(
        session: PlaybackSessionRef,
        position: Duration,
    ): DomainResult<Unit> {
        val request = sessions[session.id]
            ?: return DomainResult.Failure(PlaybackError.MissingSession("Session not found"))
        val ref = request.ref
        onHistoryUpsert(
            PlaybackHistory(
                serverId = ref.serverId,
                userId = UserId("u1"),
                mediaId = ref.mediaId,
                position = PlaybackPosition(position),
                status = WatchStatus.Watched,
            )
        )
        sessions.remove(session.id)
        return DomainResult.Success(Unit)
    }

    override suspend fun reportStopped(
        session: PlaybackSessionRef,
        position: Duration,
    ): DomainResult<Unit> {
        val result = reportProgress(session, position, PlaybackProgressReason.Checkpoint)
        sessions.remove(session.id)
        return result
    }

    override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> {
        sessions.remove(session.id)
        return DomainResult.Success(Unit)
    }
}

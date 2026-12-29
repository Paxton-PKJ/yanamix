package me.paxton.yanamix.data.playback

import kotlin.time.Duration
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.videoplayer.api.PlayerMedia

data class PlaybackPrepareRequest(
    val ref: MediaRef,
    val resume: Boolean = false,
)

data class PreparedPlayback(
    val media: PlayerMedia,
    val session: PlaybackSessionRef,
    val resumePosition: PlaybackPosition? = null,
    /** 被本次 prepare 替换的旧会话 stop 失败原因；不阻断新会话，由调用方记录。见 PreparedPlaybackSession 同名字段。 */
    val replacedSessionStopFailure: DomainError? = null,
)

enum class PlaybackProgressReason {
    Periodic,
    Checkpoint,
}

interface PlaybackUseCase {
    suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback>
    suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia>
    suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit>
    suspend fun reportProgress(
        session: PlaybackSessionRef,
        position: Duration,
        reason: PlaybackProgressReason = PlaybackProgressReason.Periodic,
        isPaused: Boolean = false,
    ): DomainResult<Unit>
    suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit>
    suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit>
    suspend fun close(session: PlaybackSessionRef): DomainResult<Unit>
}

package me.paxton.yanamix.playback.session

import kotlin.time.Duration
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.videoplayer.api.PlayerMedia

data class PlaybackSessionPrepareRequest(
    val ref: MediaRef,
    val userId: UserId,
    val media: PlayerMedia,
    val reporter: DatasourcePlaybackReporter?,
    val playSessionId: String? = null,
    val mediaSourceId: String? = null,
    val resumePosition: PlaybackPosition? = null,
    val serverDeletionEpoch: Long? = null,
    val validateBeforeInstall: (suspend () -> PlaybackError?)? = null,
)

data class PreparedPlaybackSession(
    val ref: PlaybackSessionRef,
    val media: PlayerMedia,
    val resumePosition: PlaybackPosition? = null,
    /**
     * 本次 prepare 替换掉的旧会话 stop 上报失败的原因；null＝没有旧会话、旧会话未 started 或 stop 成功。
     * 失败不阻断新会话（旧会话已丢弃），由调用方记录，见 docs/architecture/playback.md「单活跃会话」。
     */
    val replacedSessionStopFailure: DomainError? = null,
)

enum class PlaybackProgressReportReason {
    Periodic,
    Checkpoint,
}

fun interface PlaybackProgressSink {
    suspend fun enqueue(report: PlaybackProgressReport): DomainResult<Unit>

    suspend fun enqueue(
        report: PlaybackProgressReport,
        clientPlaybackSessionId: String?,
    ): DomainResult<Unit> = enqueue(report)
}

data class PlaybackStopReceipt(
    val operationId: Long,
    val serverId: me.paxton.yanamix.domain.id.ServerId,
    val userId: UserId,
    val clientPlaybackSessionId: String?,
)

interface PlaybackStopSink {
    /**
     * Durably persists the terminal stop intent locally. Must not wait for remote HTTP confirmation.
     */
    suspend fun enqueue(
        report: PlaybackStopReport,
        clientPlaybackSessionId: String? = null,
    ): DomainResult<PlaybackStopReceipt>

    /**
     * Durably persists the terminal stop intent locally and indicates whether the caller intends to
     * invoke [awaitConfirmation] for this stop (true only for natural completion under Option A).
     */
    suspend fun enqueue(
        report: PlaybackStopReport,
        clientPlaybackSessionId: String?,
        expectConfirmation: Boolean,
    ): DomainResult<PlaybackStopReceipt> = enqueue(report, clientPlaybackSessionId)

    /**
     * Awaits the immediate server confirmation outcome of the specific stop operation represented
     * by [receipt]. Invoked only for natural completion (Option A); must not wait for future retry
     * backoff or network recovery.
     */
    suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> =
        DomainResult.Success(Unit)

    /**
     * Releases any pending confirmation-tracking state for [receipt] when the caller decides not
     * to wait (e.g. session closed/replaced while local enqueue was still in flight) or finishes
     * awaiting confirmation.
     */
    fun cancelConfirmation(receipt: PlaybackStopReceipt) {}

    /**
     * Signals that the playback session producer for [clientPlaybackSessionId] has stopped and has
     * no remaining in-flight progress writes, allowing the store to reclaim late-progress isolation
     * state once its stop row is no longer active.
     */
    suspend fun releaseSession(
        serverId: me.paxton.yanamix.domain.id.ServerId,
        userId: UserId,
        mediaId: me.paxton.yanamix.domain.id.MediaId,
        clientPlaybackSessionId: String,
    ) {}
}

data class PlaybackReportingPolicy(
    // 2026-06-03 Stage 5 product safety requirement: prevent fake or real player clock ticks
    // from becoming abnormally frequent Emby progress requests against real accounts.
    val minimumProgressInterval: Duration = 10.seconds,
)

fun interface PlaybackReportClock {
    fun now(): Duration

    companion object {
        fun monotonic(): PlaybackReportClock {
            val startedAt = TimeSource.Monotonic.markNow()
            return PlaybackReportClock { startedAt.elapsedNow() }
        }
    }
}

interface PlaybackSessionManager {
    suspend fun prepare(request: PlaybackSessionPrepareRequest): DomainResult<PreparedPlaybackSession>

    suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit>

    suspend fun reportProgress(
        session: PlaybackSessionRef,
        position: Duration,
        reason: PlaybackProgressReportReason = PlaybackProgressReportReason.Periodic,
        isPaused: Boolean = false,
    ): DomainResult<Unit>

    suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit>

    suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit>

    suspend fun close(session: PlaybackSessionRef): DomainResult<Unit>
}

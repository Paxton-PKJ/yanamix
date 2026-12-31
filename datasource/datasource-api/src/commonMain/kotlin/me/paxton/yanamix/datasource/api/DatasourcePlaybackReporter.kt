package me.paxton.yanamix.datasource.api

import kotlin.time.Duration
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.WatchStatus

data class PlaybackStartReport(
    val serverId: ServerId,
    val userId: UserId,
    val mediaId: MediaId,
    val position: Duration,
    val playSessionId: String? = null,
    val mediaSourceId: String? = null,
)

data class PlaybackProgressReport(
    val serverId: ServerId,
    val userId: UserId,
    val mediaId: MediaId,
    val position: Duration,
    val duration: Duration? = null,
    val playSessionId: String? = null,
    val mediaSourceId: String? = null,
    val isPaused: Boolean = false,
    val serverDeletionEpoch: Long? = null,
)

data class PlaybackStopReport(
    val serverId: ServerId,
    val userId: UserId,
    val mediaId: MediaId,
    val position: Duration,
    val duration: Duration? = null,
    val playSessionId: String? = null,
    val mediaSourceId: String? = null,
    val serverDeletionEpoch: Long? = null,
)

data class WatchStateReport(
    val serverId: ServerId,
    val userId: UserId,
    val mediaId: MediaId,
    val status: WatchStatus,
)

interface DatasourcePlaybackReporter {
    suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit>

    suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit>

    suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit>

    suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit>
}

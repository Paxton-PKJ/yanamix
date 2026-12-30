package me.paxton.yanamix.data.sync

import kotlin.time.Clock
import kotlinx.serialization.encodeToString
import me.paxton.yanamix.data.serialization.DataJson
import kotlinx.serialization.Serializable
import me.paxton.yanamix.datasource.api.PlaybackProgressReport

/** Structured payload for a local-first SetProgress operation. */
@Serializable
internal data class PendingProgressPayload(
    val positionMs: Long?,
    val durationMs: Long?,
    val lastPlayedEpochMs: Long?,
    val isPaused: Boolean = false,
    // Keep the identity captured by the producer, including across delayed replay.
    // Defaults keep existing queued payloads readable without inventing a playback session.
    val playSessionId: String? = null,
    val mediaSourceId: String? = null,
)

private val pendingProgressJson = DataJson.strictQueuePayload

suspend fun PendingOperationStore.enqueueProgress(
    report: PlaybackProgressReport,
    lastPlayedEpochMs: Long = Clock.System.now().toEpochMilliseconds(),
): PendingOperationRecord = enqueue(progressInput(report, lastPlayedEpochMs))

suspend fun PendingOperationStore.enqueueProgressIfCurrent(
    report: PlaybackProgressReport,
    lastPlayedEpochMs: Long = Clock.System.now().toEpochMilliseconds(),
): PendingOperationRecord? {
    val input = progressInput(report, lastPlayedEpochMs)
    val expectedDeletionEpoch = report.serverDeletionEpoch
    return if (expectedDeletionEpoch != null) {
        enqueueIfCurrent(input, expectedDeletionEpoch = expectedDeletionEpoch)
    } else {
        enqueue(input)
    }
}

private fun progressInput(
    report: PlaybackProgressReport,
    lastPlayedEpochMs: Long,
): PendingOperationInput = PendingOperationInput(
    serverId = report.serverId.value,
    userId = report.userId.value,
    entityId = report.mediaId.value,
    kind = PendingOperationKind.SetProgress,
    payload = pendingProgressJson.encodeToString(
        PendingProgressPayload(
            positionMs = report.position.inWholeMilliseconds,
            durationMs = report.duration?.inWholeMilliseconds,
            lastPlayedEpochMs = lastPlayedEpochMs,
            isPaused = report.isPaused,
            playSessionId = report.playSessionId,
            mediaSourceId = report.mediaSourceId,
        ),
    ),
)

internal fun decodePendingProgressPayload(payload: String): PendingProgressPayload =
    pendingProgressJson.decodeFromString(PendingProgressPayload.serializer(), payload)

package me.paxton.yanamix.data.sync

import kotlin.time.Clock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import me.paxton.yanamix.data.serialization.DataJson
import me.paxton.yanamix.datasource.api.PlaybackStopReport

/** Structured payload for a local-first ReportStop operation. */
@Serializable
internal data class PendingStopPayload(
    val positionMs: Long?,
    val durationMs: Long?,
    val lastPlayedEpochMs: Long?,
    // Keep the identity captured by the producer, including across delayed replay.
    // Defaults keep queued payloads readable without inventing a playback session.
    val playSessionId: String? = null,
    val mediaSourceId: String? = null,
    // Local-only client playback session UUID for same-session cleanup and confirmation correlation.
    // Never forwarded to Emby as playSessionId.
    val clientPlaybackSessionId: String? = null,
)

private val pendingStopJson = DataJson.strictQueuePayload

suspend fun PendingOperationStore.enqueueStop(
    report: PlaybackStopReport,
    lastPlayedEpochMs: Long = Clock.System.now().toEpochMilliseconds(),
    clientPlaybackSessionId: String? = null,
    onCommitted: (PendingOperationRecord) -> Unit = {},
): PendingOperationRecord = enqueueStopForSessionInternal(
    input = stopInputForSession(report, clientPlaybackSessionId, lastPlayedEpochMs),
    clientPlaybackSessionId = clientPlaybackSessionId,
    expectedDeletionEpoch = null,
    onCommitted = onCommitted,
) ?: error("Unfenced enqueueStop did not return a row")

suspend fun PendingOperationStore.enqueueStopIfCurrent(
    report: PlaybackStopReport,
    lastPlayedEpochMs: Long = Clock.System.now().toEpochMilliseconds(),
    clientPlaybackSessionId: String? = null,
    onCommitted: (PendingOperationRecord) -> Unit = {},
): PendingOperationRecord? = enqueueStopForSessionInternal(
    input = stopInputForSession(report, clientPlaybackSessionId, lastPlayedEpochMs),
    clientPlaybackSessionId = clientPlaybackSessionId,
    expectedDeletionEpoch = report.serverDeletionEpoch,
    onCommitted = onCommitted,
)

private fun stopInputForSession(
    report: PlaybackStopReport,
    clientPlaybackSessionId: String?,
    lastPlayedEpochMs: Long,
): PendingOperationInput = PendingOperationInput(
    serverId = report.serverId.value,
    userId = report.userId.value,
    entityId = report.mediaId.value,
    kind = PendingOperationKind.ReportStop,
    payload = pendingStopJson.encodeToString(
        PendingStopPayload(
            positionMs = report.position.inWholeMilliseconds,
            durationMs = report.duration?.inWholeMilliseconds,
            lastPlayedEpochMs = lastPlayedEpochMs,
            playSessionId = report.playSessionId,
            mediaSourceId = report.mediaSourceId,
            clientPlaybackSessionId = clientPlaybackSessionId,
        ),
    ),
)

internal fun decodePendingStopPayload(payload: String): PendingStopPayload =
    pendingStopJson.decodeFromString(PendingStopPayload.serializer(), payload)

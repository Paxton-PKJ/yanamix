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
    // Local-only client playback session UUID for same-session cleanup and correlation.
    // Never forwarded to Emby as playSessionId.
    val clientPlaybackSessionId: String? = null,
)

private val pendingProgressJson = DataJson.strictQueuePayload

suspend fun PendingOperationStore.enqueueProgress(
    report: PlaybackProgressReport,
    lastPlayedEpochMs: Long = Clock.System.now().toEpochMilliseconds(),
): PendingOperationRecord = enqueue(
    PendingOperationInput(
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
    ),
)

/**
 * Session-aware progress enqueue: persists [clientPlaybackSessionId] for same-session cleanup on
 * stop, and suppresses late non-terminal progress if that same client playback session has already
 * persisted a terminal [PendingOperationKind.ReportStop].
 */
suspend fun PendingOperationStore.enqueueProgressForSession(
    report: PlaybackProgressReport,
    clientPlaybackSessionId: String?,
    lastPlayedEpochMs: Long = Clock.System.now().toEpochMilliseconds(),
): PendingOperationRecord? = enqueueProgressForSessionInternal(
    input = PendingOperationInput(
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
                clientPlaybackSessionId = clientPlaybackSessionId,
            ),
        ),
    ),
    clientPlaybackSessionId = clientPlaybackSessionId,
)

internal fun decodePendingProgressPayload(payload: String): PendingProgressPayload =
    pendingProgressJson.decodeFromString(PendingProgressPayload.serializer(), payload)

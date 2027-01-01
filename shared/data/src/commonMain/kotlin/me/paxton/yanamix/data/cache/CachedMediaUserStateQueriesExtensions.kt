package me.paxton.yanamix.data.cache

import app.cash.sqldelight.Query
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.decodePendingProgressPayload
import me.paxton.yanamix.data.sync.decodePendingStopPayload

/**
 * Reads the effective user state: the confirmed row with Pending/InFlight favorite, watched, and
 * playback progress/stop overlays. The single effective SELECT (and its one logical overlay join)
 * lives in CachedMediaUserState.sq; every media read path uses this helper.
 */
internal fun CachedMediaUserStateQueries.selectEffectiveUserStates(
    serverId: String,
    userId: String,
    mediaIds: Collection<String>,
): Query<CachedMediaUserState> = this.selectEffectiveByMediaIds(
    server_id = serverId,
    user_id = userId,
    media_id = mediaIds,
    mapper = { dbServerId,
        dbUserId,
        dbMediaId,
        watchedStatus,
        playbackPositionMs,
        playbackDurationMs,
        lastPlayedEpochMs,
        favorite,
        unplayedItemCount,
        cachedAtEpochMs,
        watchedId,
        progressId,
        progressKind,
        progressPayload,
        ->
        val progress = decodePlaybackOverlay(watchedId, progressId, progressKind, progressPayload)
        CachedMediaUserState(
            server_id = dbServerId,
            user_id = dbUserId,
            media_id = dbMediaId,
            watched_status = watchedStatus,
            playback_position_ms = if (progress != null) progress.positionMs else playbackPositionMs,
            playback_duration_ms = if (progress != null) progress.durationMs else playbackDurationMs,
            last_played_epoch_ms = if (progress != null) progress.lastPlayedEpochMs else lastPlayedEpochMs,
            is_favorite = favorite,
            unplayed_item_count = unplayedItemCount,
            cached_at_epoch_ms = requireNotNull(cachedAtEpochMs),
        )
    },
)

/**
 * Reads only active Pending/InFlight user-state overlays without joining confirmed
 * [CachedMediaUserState] rows. Used for unpersisted detail fallbacks so stale confirmed rows
 * never overwrite fresh server payloads.
 */
internal fun CachedMediaUserStateQueries.selectPendingUserStateOverlays(
    serverId: String,
    userId: String,
    mediaIds: Collection<String>,
): Query<CachedMediaUserState> = this.selectPendingByMediaIds(
    server_id = serverId,
    user_id = userId,
    media_id = mediaIds,
    mapper = { dbServerId,
        dbUserId,
        dbMediaId,
        watchedPayload,
        favoritePayload,
        cachedAtEpochMs,
        watchedId,
        progressId,
        progressKind,
        progressPayload,
        ->
        val progress = decodePlaybackOverlay(watchedId, progressId, progressKind, progressPayload)
        val watchedStatus = when (watchedPayload) {
            "Watched" -> "Watched"
            "Unwatched" -> "Unwatched"
            else -> null
        }
        val favorite = when (favoritePayload) {
            "true" -> 1L
            "false" -> 0L
            else -> null
        }
        CachedMediaUserState(
            server_id = dbServerId,
            user_id = dbUserId,
            media_id = dbMediaId,
            watched_status = watchedStatus,
            playback_position_ms = progress?.positionMs,
            playback_duration_ms = progress?.durationMs,
            last_played_epoch_ms = progress?.lastPlayedEpochMs,
            is_favorite = favorite,
            unplayed_item_count = null,
            cached_at_epoch_ms = requireNotNull(cachedAtEpochMs),
        )
    },
)

private fun decodePlaybackOverlay(
    watchedId: Long?,
    progressId: Long?,
    progressKind: String?,
    progressPayload: String?,
): EffectivePlaybackOverlay? {
    if (progressId == null || (watchedId != null && progressId <= watchedId)) {
        return null
    }
    val rawPayload = requireNotNull(progressPayload) { "Playback progress/stop payload is missing." }
    return when (progressKind) {
        PendingOperationKind.ReportStop.name -> {
            val stop = decodePendingStopPayload(rawPayload)
            require(stop.positionMs != null || stop.durationMs != null || stop.lastPlayedEpochMs != null) {
                "ReportStop payload must contain at least one playback value."
            }
            EffectivePlaybackOverlay(
                positionMs = stop.positionMs,
                durationMs = stop.durationMs,
                lastPlayedEpochMs = stop.lastPlayedEpochMs,
            )
        }
        else -> {
            val prog = decodePendingProgressPayload(rawPayload)
            require(prog.positionMs != null || prog.durationMs != null || prog.lastPlayedEpochMs != null) {
                "SetProgress payload must contain at least one playback value."
            }
            EffectivePlaybackOverlay(
                positionMs = prog.positionMs,
                durationMs = prog.durationMs,
                lastPlayedEpochMs = prog.lastPlayedEpochMs,
            )
        }
    }
}

private data class EffectivePlaybackOverlay(
    val positionMs: Long?,
    val durationMs: Long?,
    val lastPlayedEpochMs: Long?,
)

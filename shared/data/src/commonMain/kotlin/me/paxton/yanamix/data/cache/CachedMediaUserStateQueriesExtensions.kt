package me.paxton.yanamix.data.cache

import app.cash.sqldelight.Query
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.sync.PendingProgressPayload
import me.paxton.yanamix.data.sync.decodePendingProgressPayload

/**
 * Decodes a pending SetProgress overlay payload safely.
 *
 * Returns `null` when the payload is missing, malformed JSON, or contains no playback values,
 * allowing callers to fall back to the confirmed cached row instead of failing every media query.
 * Matches the validation rules in `PendingOperationSynchronizer.processProgress()`.
 */
internal fun decodePendingProgressOverlay(progressPayload: String?): PendingProgressPayload? {
    if (progressPayload == null) return null
    val payload = try {
        decodePendingProgressPayload(progressPayload)
    } catch (_: SerializationException) {
        return null
    }
    return payload.takeIf {
        it.positionMs != null || it.durationMs != null || it.lastPlayedEpochMs != null
    }
}

/**
 * Reads the effective user state: the confirmed row with Pending/InFlight favorite and watched
 * overlays. The single effective SELECT (and its one logical overlay join) lives in
 * CachedMediaUserState.sq; every media read path uses this helper.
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
        progressPayload,
        ->
        val progress = if (progressId != null && (watchedId == null || progressId > watchedId)) {
            decodePendingProgressOverlay(progressPayload)
        } else {
            null
        }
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

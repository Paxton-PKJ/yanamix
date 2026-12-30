package me.paxton.yanamix.data.cache

import app.cash.sqldelight.Query
import me.paxton.yanamix.data.sync.decodePendingProgressPayload
import me.paxton.yanamix.domain.playback.WatchStatus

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
            requireNotNull(progressPayload) { "SetProgress payload is missing." }
                .let(::decodePendingProgressPayload)
                .also { payload ->
                    require(payload.positionMs != null || payload.durationMs != null || payload.lastPlayedEpochMs != null) {
                        "SetProgress payload must contain at least one playback value."
                    }
                }
        } else {
            null
        }
        val effectiveWatchedStatus = watchedStatus
            ?: if (progress?.positionMs?.let { it > 0L } == true) WatchStatus.InProgress.name else null
        CachedMediaUserState(
            server_id = dbServerId,
            user_id = dbUserId,
            media_id = dbMediaId,
            watched_status = effectiveWatchedStatus,
            playback_position_ms = if (progress != null) progress.positionMs else playbackPositionMs,
            playback_duration_ms = if (progress != null) progress.durationMs else playbackDurationMs,
            last_played_epoch_ms = if (progress != null) progress.lastPlayedEpochMs else lastPlayedEpochMs,
            is_favorite = favorite,
            unplayed_item_count = unplayedItemCount,
            cached_at_epoch_ms = requireNotNull(cachedAtEpochMs),
        )
    },
)

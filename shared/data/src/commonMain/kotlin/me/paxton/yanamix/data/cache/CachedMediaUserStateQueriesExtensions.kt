package me.paxton.yanamix.data.cache

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.decodePendingProgressPayload
import me.paxton.yanamix.data.sync.decodePendingStopPayload

/**
 * Reads the effective user state: the confirmed row with Pending/InFlight favorite, watched, and
 * playback progress/stop overlays. Executes indexed reads on `CachedMediaUserState` and
 * `PendingOperation` inside a single SQLite read transaction and merges overlays in Kotlin,
 * skipping the `PendingOperation` batch query when `mediaIds` is empty or no active
 * `Pending`/`InFlight` rows exist.
 *
 * Reactive `asFlow()` subscriptions observe both `CachedMediaUserState` and `PendingOperation`
 * without executing SQL on subscribe.
 */
internal fun CachedMediaUserStateQueries.selectEffectiveUserStates(
    serverId: String,
    userId: String,
    mediaIds: Collection<String>,
): Query<CachedMediaUserState> = EffectiveUserStateQuery(
    queries = this,
    serverId = serverId,
    userId = userId,
    mediaIds = mediaIds,
)

private class EffectiveUserStateQuery(
    private val queries: CachedMediaUserStateQueries,
    private val serverId: String,
    private val userId: String,
    private val mediaIds: Collection<String>,
) : Query<CachedMediaUserState>(mapper = { cursor -> (cursor as ListSqlCursor).current }) {
    private val triggerQuery = queries.selectEffectiveByMediaIds(serverId, userId, emptyList())

    override fun addListener(listener: Listener) {
        triggerQuery.addListener(listener)
    }

    override fun removeListener(listener: Listener) {
        triggerQuery.removeListener(listener)
    }

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> {
        val rows = if (mediaIds.isEmpty()) {
            emptyList()
        } else {
            queries.transactionWithResult {
                val confirmed = queries
                    .selectByMediaIds(serverId, userId, mediaIds)
                    .executeAsList()
                val hasActivePending = queries
                    .hasActivePendingOperations()
                    .executeAsOneOrNull() != null
                if (!hasActivePending) {
                    confirmed
                } else {
                    val pendingOps = queries
                        .selectActivePendingUserStateOperationsByMediaIds(serverId, userId, mediaIds)
                        .executeAsList()
                    mergeEffectiveUserStates(
                        serverId = serverId,
                        userId = userId,
                        confirmedRows = confirmed,
                        pendingOperations = pendingOps,
                    )
                }
            }
        }
        return mapper(ListSqlCursor(rows))
    }

    override fun toString(): String = "CachedMediaUserState.sq:selectEffectiveUserStates"
}

internal fun mergeEffectiveUserStates(
    serverId: String,
    userId: String,
    confirmedRows: List<CachedMediaUserState>,
    pendingOperations: List<SelectActivePendingUserStateOperationsByMediaIds>,
): List<CachedMediaUserState> {
    if (pendingOperations.isEmpty()) return confirmedRows

    val pendingByMediaId = LinkedHashMap<String, PendingOverlayBucket>()
    for (op in pendingOperations) {
        val bucket = pendingByMediaId.getOrPut(op.entity_id) { PendingOverlayBucket() }
        if (bucket.latestOp == null || op.id > bucket.latestOp!!.id) {
            bucket.latestOp = op
        }
        when (op.op_kind) {
            PendingOperationKind.SetFavorite.name -> {
                if (bucket.favoriteOp == null || op.id > bucket.favoriteOp!!.id) {
                    bucket.favoriteOp = op
                }
            }
            PendingOperationKind.SetWatched.name -> {
                if (bucket.watchedOp == null || op.id > bucket.watchedOp!!.id) {
                    bucket.watchedOp = op
                }
            }
            PendingOperationKind.SetProgress.name,
            PendingOperationKind.ReportStop.name,
            -> {
                if (bucket.progressOp == null || op.id > bucket.progressOp!!.id) {
                    bucket.progressOp = op
                }
            }
        }
    }

    val results = ArrayList<CachedMediaUserState>(confirmedRows.size + pendingByMediaId.size)
    for (confirmed in confirmedRows) {
        val pending = pendingByMediaId.remove(confirmed.media_id)
        if (pending == null) {
            results.add(confirmed)
        } else {
            results.add(applyPendingOverlay(serverId, userId, confirmed.media_id, confirmed, pending))
        }
    }
    for ((mediaId, pending) in pendingByMediaId) {
        results.add(applyPendingOverlay(serverId, userId, mediaId, confirmed = null, pending = pending))
    }
    return results
}

private fun applyPendingOverlay(
    serverId: String,
    userId: String,
    mediaId: String,
    confirmed: CachedMediaUserState?,
    pending: PendingOverlayBucket,
): CachedMediaUserState {
    val watchedOp = pending.watchedOp
    val watchedStatus = when (watchedOp?.payload) {
        "Watched" -> "Watched"
        "Unwatched" -> "Unwatched"
        else -> confirmed?.watched_status
    }
    val clearsPlayback = watchedOp?.payload == "Watched" || watchedOp?.payload == "Unwatched"
    val basePositionMs = if (clearsPlayback) null else confirmed?.playback_position_ms
    val baseDurationMs = if (clearsPlayback) null else confirmed?.playback_duration_ms
    val baseLastPlayedEpochMs = if (clearsPlayback) null else confirmed?.last_played_epoch_ms

    val watchedId = watchedOp?.id
    val progressOp = pending.progressOp
    val progress = if (progressOp != null && (watchedId == null || progressOp.id > watchedId)) {
        decodeEffectivePlaybackOverlayOrNull(progressOp.op_kind, progressOp.payload)
    } else {
        null
    }

    val favorite = when (pending.favoriteOp?.payload) {
        "true" -> 1L
        "false" -> 0L
        else -> confirmed?.is_favorite
    }

    val cachedAtEpochMs = confirmed?.cached_at_epoch_ms
        ?: requireNotNull(pending.latestOp).created_at_epoch_ms

    return CachedMediaUserState(
        server_id = confirmed?.server_id ?: serverId,
        user_id = confirmed?.user_id ?: userId,
        media_id = mediaId,
        watched_status = watchedStatus,
        playback_position_ms = if (progress != null) progress.positionMs else basePositionMs,
        playback_duration_ms = if (progress != null) progress.durationMs else baseDurationMs,
        last_played_epoch_ms = if (progress != null) progress.lastPlayedEpochMs else baseLastPlayedEpochMs,
        is_favorite = favorite,
        unplayed_item_count = confirmed?.unplayed_item_count,
        cached_at_epoch_ms = cachedAtEpochMs,
    )
}

internal fun decodeEffectivePlaybackOverlayOrNull(
    progressKind: String?,
    rawPayload: String?,
): EffectivePlaybackOverlay? = decodePlaybackOverlayOrNull(
    progressKind = progressKind,
    rawPayload = rawPayload,
    requirePlaybackValue = true,
)

internal fun decodeResumePlaybackOverlayOrNull(
    progressKind: String?,
    rawPayload: String?,
): EffectivePlaybackOverlay? = decodePlaybackOverlayOrNull(
    progressKind = progressKind,
    rawPayload = rawPayload,
    requirePlaybackValue = false,
)

private fun decodePlaybackOverlayOrNull(
    progressKind: String?,
    rawPayload: String?,
    requirePlaybackValue: Boolean,
): EffectivePlaybackOverlay? {
    if (rawPayload == null) return null
    return when (progressKind) {
        PendingOperationKind.ReportStop.name -> {
            val stop = try {
                decodePendingStopPayload(rawPayload)
            } catch (_: SerializationException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (stop.positionMs == null && stop.durationMs == null && stop.lastPlayedEpochMs == null) {
                if (requirePlaybackValue) {
                    throw IllegalArgumentException(
                        "ReportStop payload must contain at least one playback value.",
                    )
                }
                return null
            }
            EffectivePlaybackOverlay(
                positionMs = stop.positionMs,
                durationMs = stop.durationMs,
                lastPlayedEpochMs = stop.lastPlayedEpochMs,
            )
        }
        PendingOperationKind.SetProgress.name -> {
            val prog = try {
                decodePendingProgressPayload(rawPayload)
            } catch (_: SerializationException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (prog.positionMs == null && prog.durationMs == null && prog.lastPlayedEpochMs == null) {
                if (requirePlaybackValue) {
                    throw IllegalArgumentException(
                        "SetProgress payload must contain at least one playback value.",
                    )
                }
                return null
            }
            EffectivePlaybackOverlay(
                positionMs = prog.positionMs,
                durationMs = prog.durationMs,
                lastPlayedEpochMs = prog.lastPlayedEpochMs,
            )
        }
        else -> null
    }
}

private class PendingOverlayBucket {
    var favoriteOp: SelectActivePendingUserStateOperationsByMediaIds? = null
    var watchedOp: SelectActivePendingUserStateOperationsByMediaIds? = null
    var progressOp: SelectActivePendingUserStateOperationsByMediaIds? = null
    var latestOp: SelectActivePendingUserStateOperationsByMediaIds? = null
}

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
    return decodeEffectivePlaybackOverlayOrNull(progressKind, progressPayload)
}

internal data class EffectivePlaybackOverlay(
    val positionMs: Long?,
    val durationMs: Long?,
    val lastPlayedEpochMs: Long?,
)

private class ListSqlCursor(
    private val rows: List<CachedMediaUserState>,
) : SqlCursor {
    private var index = -1

    val current: CachedMediaUserState
        get() = rows[index]

    override fun next(): QueryResult<Boolean> {
        index += 1
        return QueryResult.Value(index < rows.size)
    }

    override fun getString(index: Int): String? = throw UnsupportedOperationException()
    override fun getLong(index: Int): Long? = throw UnsupportedOperationException()
    override fun getBytes(index: Int): ByteArray? = throw UnsupportedOperationException()
    override fun getDouble(index: Int): Double? = throw UnsupportedOperationException()
    override fun getBoolean(index: Int): Boolean? = throw UnsupportedOperationException()
}

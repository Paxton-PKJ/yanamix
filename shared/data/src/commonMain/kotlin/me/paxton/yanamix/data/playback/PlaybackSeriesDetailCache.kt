package me.paxton.yanamix.data.playback

import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaDetail

/**
 * Session- and freshness-bound access to cached parent series [MediaDetail] for playback startup.
 *
 * Unlike [me.paxton.yanamix.domain.repository.CachedMediaSummarySource.cachedDetail] (which
 * re-resolves the active session and returns any cached snapshot for optimistic first-frame
 * rendering), operations here bind explicitly to the originating [DatasourceAuthSession] captured
 * before in-flight playback requests and enforce the repository's cache freshness window.
 */
interface PlaybackSeriesDetailCache {
    /**
     * Reads a cached series [MediaDetail] strictly for [userId] without re-resolving the active
     * session. Returns `null` when absent, incompatible, corrupt, or expired past the cache TTL.
     */
    suspend fun readFresh(seriesRef: MediaRef, userId: UserId): MediaDetail?

    /**
     * Writes [detail] for [seriesRef] under [session]'s scope only if the active stored session
     * for [seriesRef.serverId] still matches [session]. Returns `true` if committed, `false` if
     * rejected (for example after an account switch) or if the write failed.
     */
    suspend fun writeIfSessionMatches(
        session: DatasourceAuthSession,
        seriesRef: MediaRef,
        detail: MediaDetail,
    ): Boolean
}

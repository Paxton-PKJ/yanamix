package me.paxton.yanamix.data.playback

import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaDetail

/**
 * Session- and freshness-bound access to cached **full** parent series [MediaDetail] for playback
 * startup.
 *
 * Unlike [me.paxton.yanamix.domain.repository.CachedMediaSummarySource.cachedDetail] (which
 * re-resolves the active session and returns any cached snapshot for optimistic first-frame
 * rendering), operations here bind explicitly to the originating [DatasourceAuthSession] captured
 * before in-flight playback requests and enforce the repository's cache freshness window.
 *
 * Full-detail vs. lightweight playback context contract (PR #17 coordination):
 * - This cache reads and writes `CachedMediaDetail`, which is shared with the series detail screen.
 * - Callers MUST only pass a **full** series [MediaDetail] fetched via `datasource.details` to
 *   [writeFullSeriesDetailIfSessionMatches]. Never write a lightweight playback-only context
 *   (such as `playbackSeriesContext`) into this cache, as doing so would overwrite full series
 *   metadata (overview, images, cast, chapters, ratings, external URLs) with partial data.
 */
interface PlaybackSeriesDetailCache {
    /**
     * Captures an opaque cache-invalidation fence for `(serverId, userId)` before an in-flight
     * series fetch starts. Passing the returned token to [writeFullSeriesDetailIfSessionMatches]
     * rejects stale pre-clear responses if cache invalidation runs while the request is in flight.
     */
    fun captureCacheGeneration(serverId: ServerId, userId: UserId): Any? = null

    /**
     * Reads a cached full series [MediaDetail] strictly for [userId] without re-resolving the
     * active session. Returns `null` when absent, incompatible, corrupt, or expired past the cache
     * TTL.
     */
    suspend fun readFresh(seriesRef: MediaRef, userId: UserId): MediaDetail?

    /**
     * Writes a **full** series [MediaDetail] for [seriesRef] under [session]'s scope only if:
     * 1. The active stored session for [seriesRef.serverId] still matches [session] (verified by
     *    session fingerprint under the shared cache write lock),
     * 2. If [expectedGeneration] was captured via [captureCacheGeneration], no cache invalidation
     *    covering `(seriesRef.serverId, session.user.id)` has occurred since capture, and
     * 3. [canCommit] returns `true` at the commit boundary under the shared cache write lock (for
     *    example verifying that the originating playback prepare request has not been superseded).
     *
     * Returns `true` if committed, `false` if rejected (for example after an account switch,
     * superseded request, or cache clear) or if the write failed.
     */
    suspend fun writeFullSeriesDetailIfSessionMatches(
        session: DatasourceAuthSession,
        seriesRef: MediaRef,
        fullDetail: MediaDetail,
        expectedGeneration: Any? = null,
        canCommit: () -> Boolean = { true },
    ): Boolean
}

package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.PlayerState as MediampState

/** Source metadata wins duplicate datasource IDs; media-level tracks fill missing entries. */
internal fun androidMediampTracks(media: PlayerMedia, source: PlayerMediaSource): PlayerTracks =
    mergeMediampTracks(media, source)

/**
 * Computes the forward-only [CachedRange] reported by Media3 (`currentPosition..bufferedPosition`).
 *
 * Media3's `bufferedPosition` only guarantees buffered data ahead of the current playback position;
 * behind-playhead segments may already be evicted and must never be advertised.
 * Returns `null` when media is not actively loaded or when no valid forward buffered span exists.
 */
internal fun androidMediampForwardCachedRanges(
    isLoaded: Boolean,
    currentPositionMillis: Long,
    bufferedPositionMillis: Long,
): List<CachedRange>? {
    if (!isLoaded) return null
    if (currentPositionMillis < 0L || bufferedPositionMillis <= currentPositionMillis) return null
    return listOf(
        CachedRange(
            start = currentPositionMillis.milliseconds,
            end = bufferedPositionMillis.milliseconds,
        ),
    )
}

/**
 * Main-thread tracker for [PlayerBufferingState] snapshots on Android.
 * Computes forward-only [CachedRange] values and suppresses duplicate periodic poll emissions
 * when buffering state and buffered extent have not changed.
 */
internal class AndroidMediampBufferingTracker {
    private var lastEmitted: PlayerBufferingState? = null

    fun buildState(
        isLoading: Boolean,
        hasActiveEpoch: Boolean,
        isLoaded: Boolean,
        engineIsBuffering: Boolean,
        currentPositionMillis: Long,
        bufferedPositionMillis: Long,
        downloadRateBytesPerSec: Long?,
    ): PlayerBufferingState = PlayerBufferingState(
        isBuffering = isLoading || (hasActiveEpoch && engineIsBuffering),
        cachedRanges = androidMediampForwardCachedRanges(
            isLoaded = isLoaded,
            currentPositionMillis = currentPositionMillis,
            bufferedPositionMillis = bufferedPositionMillis,
        ),
        downloadRateBytesPerSec = downloadRateBytesPerSec,
    )

    fun record(state: PlayerBufferingState) {
        lastEmitted = state
    }

    fun takeIfChanged(state: PlayerBufferingState): PlayerBufferingState? {
        if (state == lastEmitted) return null
        lastEmitted = state
        return state
    }

    fun reset() {
        lastEmitted = null
    }
}

internal fun androidMediampState(snapshot: MediampState): PlayerState = when (snapshot.mediaStatus) {
    MediaStatus.Idle -> PlayerState.Idle
    MediaStatus.Opening -> PlayerState.Loading
    MediaStatus.Ready -> when {
        snapshot.isBuffering -> PlayerState.Buffering
        snapshot.playWhenReady -> PlayerState.Playing
        else -> PlayerState.Paused
    }
    MediaStatus.Ended -> PlayerState.Completed
    is MediaStatus.Error -> PlayerState.Error
    MediaStatus.Released -> PlayerState.Released
}

/** Main-thread lifecycle gate shared by commands, flow collectors and Media3 analytics. */
internal class AndroidMediampMediaPlayerEpoch {
    private var counter = 0L
    @Volatile
    var current: Long? = null
        private set
    @Volatile
    var loading = false
        private set
    @Volatile
    var released = false
        private set
    private var frameEmitted = false
    private val renderedPeriods = mutableSetOf<Any>()
    private var currentPeriods = emptySet<Any>()

    fun begin(): Long {
        check(!released)
        invalidate()
        loading = true
        return (++counter).also { current = it }
    }

    fun owns(epoch: Long): Boolean = !released && current == epoch

    /** A frame can precede the suspend open's return. Reconcile its period identity at Ready. */
    fun ready(epoch: Long, periodUids: Set<Any>): Boolean {
        if (!owns(epoch)) return false
        loading = false
        currentPeriods = periodUids
        return claimFrame()
    }

    fun rendered(epoch: Long, periodUid: Any): Boolean {
        if (!owns(epoch) || frameEmitted) return false
        renderedPeriods += periodUid
        return claimFrame()
    }

    private fun claimFrame(): Boolean {
        if (loading || frameEmitted || renderedPeriods.none { it in currentPeriods }) return false
        frameEmitted = true
        renderedPeriods.clear()
        return true
    }

    fun invalidate() {
        current = null
        loading = false
        frameEmitted = false
        renderedPeriods.clear()
        currentPeriods = emptySet()
    }

    fun release() {
        invalidate()
        released = true
    }
}

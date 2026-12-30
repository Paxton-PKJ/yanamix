package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.PlayerState as MediampState

/** Source metadata wins duplicate datasource IDs; media-level tracks fill missing entries. */
internal fun androidMediampTracks(media: PlayerMedia, source: PlayerMediaSource): PlayerTracks = PlayerTracks(
    video = (source.tracks.video + media.tracks.video).distinctBy { it.id },
    audio = (source.tracks.audio + media.tracks.audio).distinctBy { it.id },
    subtitles = (source.tracks.subtitles + media.tracks.subtitles).distinctBy { it.id },
)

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
    var current: Long? = null
        private set
    var loading = false
        private set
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

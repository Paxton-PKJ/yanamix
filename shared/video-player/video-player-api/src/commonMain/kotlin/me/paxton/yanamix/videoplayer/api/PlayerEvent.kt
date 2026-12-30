package me.paxton.yanamix.videoplayer.api

sealed interface PlayerEvent {
    /**
     * Monotonic load/session epoch of the backend session that produced this event, matching
     * [MediaPlayer.currentSessionEpoch]. `null` when emitted by a backend that does not yet tag
     * events with a session epoch or for player-level events outside any load session.
     */
    val sessionEpoch: Long?
        get() = null

    data class StateChanged(
        val from: PlayerState,
        val to: PlayerState,
        override val sessionEpoch: Long? = null,
    ) : PlayerEvent

    data class PositionChanged(
        val position: PlayerPosition,
        override val sessionEpoch: Long? = null,
    ) : PlayerEvent

    data class BufferingChanged(
        val buffering: PlayerBufferingState,
        override val sessionEpoch: Long? = null,
    ) : PlayerEvent

    data class TracksChanged(
        val tracks: PlayerTracks,
        val selected: SelectedTrackState,
        val origin: TrackChangeOrigin = TrackChangeOrigin.System,
        override val sessionEpoch: Long? = null,
    ) : PlayerEvent

    data class SourceChanged(
        val sourceId: String,
        override val sessionEpoch: Long? = null,
    ) : PlayerEvent

    data class SeekCompleted(
        val position: PlayerPosition,
        override val sessionEpoch: Long? = null,
    ) : PlayerEvent

    data class PauseCheckpoint(
        val position: PlayerPosition,
        override val sessionEpoch: Long? = null,
    ) : PlayerEvent

    data class SurfaceChanged(
        val handle: PlayerSurfaceHandle?,
    ) : PlayerEvent

    /**
     * The player presented its first decoded video frame to the bound surface for the current load.
     * Distinct from the `Playing` state, which a backend may enter as soon as playback is *commanded*
     * (e.g. mpv emits file-loaded before its video output is configured). Consumers that must wait for
     * actual pixels on the surface — such as the desktop fullscreen overlay that masks mpv's stale
     * embedded-size swapchain until real frames arrive — should key off this event, not the state.
     */
    data class FirstFrameRendered(
        override val sessionEpoch: Long? = null,
    ) : PlayerEvent

    /**
     * Fatal failure: the backend has also moved [MediaPlayer.state] to [PlayerState.Error]. Consumers may
     * replace the video with an error page and end the session's auto-next eligibility.
     */
    data class ErrorOccurred(
        val error: PlayerError,
        override val sessionEpoch: Long? = null,
    ) : PlayerEvent

    /**
     * An action-level failure the backend discovered asynchronously (e.g. an external subtitle or pending
     * seek that mpv rejected at file-loaded). Playback continues and [MediaPlayer.state] is unchanged.
     * Synchronous commands report the same class of failure only through their [PlayerResult.Failure].
     * See docs/architecture/player-backends.md「动作失败语义」.
     */
    data class ActionFailed(
        val error: PlayerError,
        override val sessionEpoch: Long? = null,
    ) : PlayerEvent

    data class SpeedChanged(
        val speed: PlaybackSpeed,
    ) : PlayerEvent

    data class PlaybackCompleted(
        override val sessionEpoch: Long? = null,
    ) : PlayerEvent
}

/**
 * Whether this [PlayerEvent] belongs to a specific media load/session (as opposed to player-global
 * state such as bound surface or playback speed preference).
 *
 * Load/session-scoped events include state transitions, progress/seek/pause checkpoints, buffering,
 * source/tracks, first rendered frame, asynchronous action failures, fatal errors, and completion.
 * When a backend exposes [MediaPlayer.currentSessionEpoch], consumers must validate [PlayerEvent.sessionEpoch]
 * against the active load epoch for every session-scoped event.
 */
val PlayerEvent.isSessionScoped: Boolean
    get() = when (this) {
        is PlayerEvent.StateChanged,
        is PlayerEvent.PositionChanged,
        is PlayerEvent.BufferingChanged,
        is PlayerEvent.TracksChanged,
        is PlayerEvent.SourceChanged,
        is PlayerEvent.SeekCompleted,
        is PlayerEvent.PauseCheckpoint,
        is PlayerEvent.FirstFrameRendered,
        is PlayerEvent.ErrorOccurred,
        is PlayerEvent.ActionFailed,
        is PlayerEvent.PlaybackCompleted,
        -> true
        is PlayerEvent.SurfaceChanged,
        is PlayerEvent.SpeedChanged,
        -> false
    }

/**
 * Unified session-epoch filter shared across independent event consumers (`VideoPlayerUi`,
 * `PlayerDanmakuEffect`, etc.):
 * - Player-global events (`!isSessionScoped`) are always accepted.
 * - Session-scoped events require an exact match when [activeSessionEpoch] is non-null (rejecting
 *   stale epochs as well as untagged `null` events).
 * - Transitional backends that do not yet expose `currentSessionEpoch` (`activeSessionEpoch == null`)
 *   accept only untagged (`sessionEpoch == null`) events, preserving double-`null` compatibility
 *   without allowing half-wired mismatches.
 */
fun PlayerEvent.matchesSessionEpoch(activeSessionEpoch: Long?): Boolean {
    if (!isSessionScoped) return true
    return if (activeSessionEpoch != null) {
        sessionEpoch == activeSessionEpoch
    } else {
        sessionEpoch == null
    }
}

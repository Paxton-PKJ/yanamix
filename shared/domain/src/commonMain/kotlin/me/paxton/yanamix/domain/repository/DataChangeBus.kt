package me.paxton.yanamix.domain.repository

import kotlinx.coroutines.flow.SharedFlow
import me.paxton.yanamix.domain.id.MediaRef

/**
 * A change to server-side user data made on one page that other, currently off-screen pages must
 * reflect the next time they become visible.
 *
 * Only the identity of what changed is carried, not the new full value: a subscriber that cares
 * about the change re-reads its own data through its own repository (the same "event notification +
 * re-read" model used by [TrackSelectionRepository.observe]). This keeps the bus free of any single
 * page's view model shape.
 */
sealed interface DataChangeEvent {
    val ref: MediaRef

    /** Favorite state of [ref] was toggled to [favorite]. */
    data class FavoriteChanged(override val ref: MediaRef, val favorite: Boolean) : DataChangeEvent

    /**
     * Watched state of [ref] was set to [watched] from a source that knows the concrete value:
     * an explicit mark-watched / mark-unwatched, or a playback that ran to completion (watched=true).
     * Never fabricated — a mid-playback stop, whose watched state the client cannot determine, uses
     * [PlaybackProgressChanged] instead.
     */
    data class WatchedChanged(override val ref: MediaRef, val watched: Boolean) : DataChangeEvent

    /**
     * Playback of [ref] ended without a determinable watched state (a mid-playback stop or close):
     * the resume position / continue-watching entry may have changed, but the client does not know
     * whether the item counts as watched — the server decides. Subscribers re-read rather than
     * inferring a boolean, so this event carries no watched flag (see ADR-0041 amendment).
     */
    data class PlaybackProgressChanged(override val ref: MediaRef) : DataChangeEvent
}

/**
 * App-scoped notification channel for user-data mutations that cross page boundaries.
 *
 * The writer (details page, player) calls [emit] right after a successful repository write; readers
 * (library / favorites / details holders) collect [events], mark themselves dirty for the matching
 * refs, and re-read only when they next become visible. The bus does not persist or replay: a page
 * that is not composed at emit time has its holder rebuilt on next entry and reads fresh data
 * anyway, so replay would be redundant.
 */
interface DataChangeBus {
    /**
     * Hot stream of mutation events. `replay = 0`; subscribers only see events emitted while
     * subscribed, which matches the "off-screen pages re-read on next visible" model.
     */
    val events: SharedFlow<DataChangeEvent>

    /**
     * Publishes [event] to current subscribers. Non-suspending so it can be called from a
     * write path without changing that path's success semantics; buffer overflow drops the oldest
     * queued event rather than blocking or failing the write.
     */
    fun emit(event: DataChangeEvent)
}

package me.paxton.yanamix.domain.repository

import kotlinx.coroutines.flow.SharedFlow
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId

/**
 * A change to server or local preference data made on one page that other, currently off-screen
 * pages must reflect the next time they become visible.
 *
 * Only the identity of what changed is carried, not the new full value: a subscriber that cares
 * about the change re-reads its own data through its own repository (the same "event notification +
 * re-read" model used by [TrackSelectionRepository.observe]). This keeps the bus free of any single
 * page's view model shape.
 */
sealed interface DataChangeEvent {
    val serverId: ServerId

    /** Favorite state of [ref] was toggled to [favorite]. */
    data class FavoriteChanged(val ref: MediaRef, val favorite: Boolean) : DataChangeEvent {
        override val serverId: ServerId get() = ref.serverId
    }

    /**
     * Watched state of [ref] was set to [watched] from a source that knows the concrete value:
     * an explicit mark-watched / mark-unwatched, or a playback that ran to completion (watched=true).
     * Never fabricated — a mid-playback stop, whose watched state the client cannot determine, uses
     * [PlaybackProgressChanged] instead.
     */
    data class WatchedChanged(val ref: MediaRef, val watched: Boolean) : DataChangeEvent {
        override val serverId: ServerId get() = ref.serverId
    }

    /**
     * Playback of [ref] ended without a determinable watched state (a mid-playback stop or close):
     * the resume position / continue-watching entry may have changed, but the client does not know
     * whether the item counts as watched — the server decides. Subscribers re-read rather than
     * inferring a boolean, so this event carries no watched flag (see ADR-0041 amendment).
     */
    data class PlaybackProgressChanged(val ref: MediaRef) : DataChangeEvent {
        override val serverId: ServerId get() = ref.serverId
    }

    /** [serverId] 的媒体库分类显隐或顺序偏好已成功保存。 */
    data class LibraryCategoryPreferenceChanged(override val serverId: ServerId) : DataChangeEvent
}

/**
 * App-scoped notification channel for user-data mutations that cross page boundaries.
 *
 * The writer (details page, player, settings repository) calls [emit] right after a successful write;
 * readers (library / favorites / details holders) collect [events], mark themselves dirty for the
 * matching identity, and re-read only when they next become visible. The bus does not persist or
 * replay: a page that is not composed at emit time has its holder rebuilt on next entry and reads
 * fresh data anyway, so replay would be redundant.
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

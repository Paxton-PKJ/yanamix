package me.paxton.yanamix.domain.repository

import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.UserTrackSelection

interface TrackSelectionRepository {
    suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?>

    suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit>

    suspend fun update(
        ref: MediaRef,
        transform: (UserTrackSelection?) -> UserTrackSelection,
    ): DomainResult<Unit> {
        val existing = when (val result = get(ref)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        return set(ref, transform(existing))
    }

    /**
     * Emits the stored selection for [ref] on subscribe and again after every [set] or [update] for
     * the same ref, so a viewer (the details page) reflects a change made elsewhere (the player
     * overlay) without reloading. Emits null when no selection is stored. Reads that fail surface as
     * null rather than terminating the flow.
     */
    fun observe(ref: MediaRef): Flow<UserTrackSelection?>
}

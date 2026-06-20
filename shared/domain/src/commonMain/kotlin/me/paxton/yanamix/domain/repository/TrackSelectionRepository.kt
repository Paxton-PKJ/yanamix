package me.paxton.yanamix.domain.repository

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.UserTrackSelection

interface TrackSelectionRepository {
    suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?>

    suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit>
}

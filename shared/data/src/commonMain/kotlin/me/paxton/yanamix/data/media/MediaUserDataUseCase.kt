package me.paxton.yanamix.data.media

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef

interface MediaUserDataUseCase {
    suspend fun markWatched(ref: MediaRef): DomainResult<Unit>

    suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit>
}
package me.paxton.yanamix.data.media

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef

class FakeMediaUserDataUseCase : MediaUserDataUseCase {
    private val watchedMedia = mutableSetOf<MediaRef>()

    override suspend fun markWatched(ref: MediaRef): DomainResult<Unit> {
        watchedMedia += ref
        return DomainResult.Success(Unit)
    }

    override suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit> {
        watchedMedia -= ref
        return DomainResult.Success(Unit)
    }
}
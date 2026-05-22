package me.paxton.yanamix.domain.repository

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.playback.PlaybackProgress
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.WatchedState

interface PlaybackRepository {
    suspend fun start(progress: PlaybackProgress): DomainResult<PlaybackSessionRef>

    suspend fun reportProgress(
        session: PlaybackSessionRef,
        progress: PlaybackProgress,
    ): DomainResult<Unit>

    suspend fun stop(
        session: PlaybackSessionRef,
        progress: PlaybackProgress,
    ): DomainResult<WatchedState>
}

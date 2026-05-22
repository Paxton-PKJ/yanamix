package me.paxton.yanamix.domain.repository

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.PlaybackHistory
import me.paxton.yanamix.domain.playback.WatchedState

interface PlaybackHistoryRepository {
    suspend fun history(serverId: ServerId, userId: UserId): DomainResult<List<PlaybackHistory>>

    suspend fun watchedState(
        serverId: ServerId,
        userId: UserId,
        mediaId: MediaId,
    ): DomainResult<WatchedState?>
}

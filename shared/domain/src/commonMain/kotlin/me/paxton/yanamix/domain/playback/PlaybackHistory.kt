package me.paxton.yanamix.domain.playback

import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

data class PlaybackHistory(
    val serverId: ServerId,
    val userId: UserId,
    val mediaId: MediaId,
    val position: PlaybackPosition,
    val status: WatchStatus,
)

package me.paxton.yanamix.domain.playback

import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

data class WatchedState(
    val serverId: ServerId,
    val userId: UserId,
    val mediaId: MediaId,
    val status: WatchStatus,
    val position: PlaybackPosition? = null,
)

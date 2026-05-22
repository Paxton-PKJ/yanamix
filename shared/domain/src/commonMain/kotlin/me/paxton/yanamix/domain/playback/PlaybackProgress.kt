package me.paxton.yanamix.domain.playback

import kotlin.time.Duration
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

data class PlaybackProgress(
    val serverId: ServerId,
    val userId: UserId,
    val mediaId: MediaId,
    val position: Duration,
    val duration: Duration? = null,
)

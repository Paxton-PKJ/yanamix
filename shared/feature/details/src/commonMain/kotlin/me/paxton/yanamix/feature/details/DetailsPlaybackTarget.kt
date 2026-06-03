package me.paxton.yanamix.feature.details

import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType

internal fun MediaDetail.primaryPlaybackRef(): MediaRef? = when (type) {
    MediaType.Movie,
    MediaType.Episode,
    -> ref
    MediaType.Series -> episodes.firstOrNull()?.let { episode -> MediaRef(ref.serverId, episode.id) }
    MediaType.Season,
    MediaType.Collection,
    MediaType.Folder,
    MediaType.Unknown,
    -> null
}

internal fun MediaDetail.primaryPlaybackButtonText(): String = when {
    type == MediaType.Series && episodes.isNotEmpty() -> "播放第 1 集"
    type == MediaType.Series -> "暂无可播放剧集"
    primaryPlaybackRef() == null -> "暂不可播放"
    else -> "播放"
}
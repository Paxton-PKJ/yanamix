package me.paxton.yanamix.domain.media

import kotlin.time.Duration
import kotlin.time.Instant
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.playback.WatchedState

data class EpisodeSummary(
    val id: MediaId,
    val title: String,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val runtime: Duration? = null,
    val overview: String? = null,
    val images: List<MediaImage> = emptyList(),
    val watchedState: WatchedState? = null,
    val dateCreated: Instant? = null,
)

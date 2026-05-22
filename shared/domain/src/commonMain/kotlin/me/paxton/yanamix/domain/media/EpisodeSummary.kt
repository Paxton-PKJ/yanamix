package me.paxton.yanamix.domain.media

import kotlin.time.Duration
import me.paxton.yanamix.domain.id.MediaId

data class EpisodeSummary(
    val id: MediaId,
    val title: String,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val runtime: Duration? = null,
)

package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.MediaId

data class SeasonSummary(
    val id: MediaId,
    val title: String,
    val seasonNumber: Int? = null,
    val episodeCount: Int? = null,
)

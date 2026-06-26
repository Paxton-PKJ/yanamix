package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.ServerId

data class SearchFilterOptionsQuery(
    val serverId: ServerId,
)

data class SearchFilterOptions(
    val mediaTypes: List<MediaType> = emptyList(),
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val years: List<Int> = emptyList(),
    val officialRatings: List<String> = emptyList(),
)

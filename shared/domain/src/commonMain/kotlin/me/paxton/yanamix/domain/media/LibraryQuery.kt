package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.ServerId

data class LibraryQuery(
    val serverId: ServerId,
    val mediaTypes: Set<MediaType> = emptySet(),
    val cachePolicy: CachePolicy = CachePolicy.Default,
)

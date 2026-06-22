package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId

data class GenreQuery(
    val serverId: ServerId,
    val libraryId: LibraryId,
    val cachePolicy: CachePolicy = CachePolicy.Default,
)


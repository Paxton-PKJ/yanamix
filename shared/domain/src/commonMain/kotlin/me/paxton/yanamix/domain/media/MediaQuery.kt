package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId

data class MediaQuery(
    val serverId: ServerId,
    val libraryId: LibraryId? = null,
    val genreId: GenreId? = null,
    val recursive: Boolean? = null,
    val mediaTypes: Set<MediaType> = emptySet(),
    val sort: MediaSort? = null,
    val page: PageRequest = PageRequest(),
    val cachePolicy: CachePolicy = CachePolicy.Default,
)

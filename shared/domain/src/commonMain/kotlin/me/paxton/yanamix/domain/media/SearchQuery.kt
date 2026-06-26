package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId

data class SearchQuery(
    val serverId: ServerId,
    val keyword: String,
    val libraryId: LibraryId? = null,
    val mediaTypes: Set<MediaType> = emptySet(),
    val includePeople: Boolean = false,
    val page: PageRequest = PageRequest(),
)

package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId

data class LibrarySummary(
    val id: LibraryId,
    val serverId: ServerId,
    val name: String,
    val supportedTypes: Set<MediaType> = emptySet(),
    val images: List<MediaImage> = emptyList(),
)

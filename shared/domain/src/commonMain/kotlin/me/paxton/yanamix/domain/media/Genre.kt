package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId

@JvmInline
value class GenreId(val value: String)

data class Genre(
    val id: GenreId,
    val serverId: ServerId,
    val libraryId: LibraryId,
    val name: String,
    val images: List<MediaImage> = emptyList(),
)

package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId

data class GenreRef(
    val serverId: ServerId,
    val genreId: GenreId,
    val name: String,
)

data class TagRef(
    val serverId: ServerId,
    val tagId: TagId,
    val name: String,
)

sealed interface MediaListFilter {
    data class Genre(val genreRef: GenreRef) : MediaListFilter
    data class Tag(val tagRef: TagRef) : MediaListFilter
    data class Folder(val folderRef: MediaRef) : MediaListFilter
}


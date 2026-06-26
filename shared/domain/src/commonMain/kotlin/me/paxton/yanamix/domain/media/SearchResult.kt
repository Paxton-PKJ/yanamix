package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.PersonRef

sealed interface SearchResult {
    data class Media(val item: MediaItem) : SearchResult

    data class Person(val person: PersonSearchItem) : SearchResult
}

data class PersonSearchItem(
    val ref: PersonRef,
    val name: String,
    val overview: String? = null,
    val images: List<MediaImage> = emptyList(),
)

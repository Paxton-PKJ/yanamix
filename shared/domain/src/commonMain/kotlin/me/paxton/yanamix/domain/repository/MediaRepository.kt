package me.paxton.yanamix.domain.repository

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestionQuery

interface MediaRepository {
    suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>>

    suspend fun latest(query: MediaQuery): DomainResult<List<MediaItem>>

    suspend fun watchHistory(query: MediaQuery): DomainResult<List<MediaItem>> =
        DomainResult.Failure(DomainError.Unsupported("Media watch history is not supported by this repository."))

    suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>>

    suspend fun genres(query: GenreQuery): DomainResult<List<Genre>>

    suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>>

    suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> =
        when (val result = search(query)) {
            is DomainResult.Success -> DomainResult.Success(result.value.map { SearchResult.Media(it) })
            is DomainResult.Failure -> result
        }

    suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<String>> =
        DomainResult.Failure(DomainError.Unsupported("Search suggestions are not supported by this repository."))

    suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> =
        DomainResult.Failure(DomainError.Unsupported("Search filter options are not supported by this repository."))

    suspend fun details(ref: MediaRef): DomainResult<MediaDetail>

    suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail>

    suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit>
}

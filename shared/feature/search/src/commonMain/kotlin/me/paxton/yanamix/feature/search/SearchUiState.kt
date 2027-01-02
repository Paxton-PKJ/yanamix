package me.paxton.yanamix.feature.search

import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterOptions
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import me.paxton.yanamix.ui.foundation.component.MediaPlaybackFilter
import me.paxton.yanamix.ui.strings.UiText

sealed interface SearchUiState {
    val query: String
    val options: SearchOptions
    val displayStyle: MediaCardDisplayStyle
    val suggestions: SearchSuggestionUiState

    data class Idle(
        override val query: String = "",
        override val options: SearchOptions = SearchOptions(),
        override val displayStyle: MediaCardDisplayStyle = MediaCardDisplayStyle.List,
        override val suggestions: SearchSuggestionUiState = SearchSuggestionUiState.Loading,
    ) : SearchUiState

    data class Loading(
        override val query: String,
        override val options: SearchOptions,
        override val displayStyle: MediaCardDisplayStyle,
        override val suggestions: SearchSuggestionUiState,
    ) : SearchUiState

    data class Content(
        override val query: String,
        override val options: SearchOptions,
        val rawResults: List<SearchResult>,
        val filterOptions: SearchFilterOptionsUiState = SearchFilterOptionsUiState.Loading,
        val filter: SearchFilterState = SearchFilterState(),
        val sortOption: SearchSortOption = SearchSortOption.Relevance,
        val sortDirection: SearchSortDirection = SearchSortDirection.Ascending,
        override val displayStyle: MediaCardDisplayStyle = MediaCardDisplayStyle.List,
        override val suggestions: SearchSuggestionUiState = SearchSuggestionUiState.Loading,
        val isRefreshing: Boolean = false,
    ) : SearchUiState

    data class Empty(
        override val query: String,
        override val options: SearchOptions,
        override val displayStyle: MediaCardDisplayStyle,
        override val suggestions: SearchSuggestionUiState,
    ) : SearchUiState

    data class Error(
        override val query: String,
        override val options: SearchOptions,
        override val displayStyle: MediaCardDisplayStyle,
        override val suggestions: SearchSuggestionUiState,
        val error: DomainError? = null,
        val messageText: UiText? = null,
    ) : SearchUiState
}

sealed interface SearchSuggestionUiState {
    data object Loading : SearchSuggestionUiState
    data class Content(val suggestions: List<String>) : SearchSuggestionUiState
    data class Error(
        val error: DomainError? = null,
        val messageText: UiText? = null,
    ) : SearchSuggestionUiState
}

sealed interface SearchFilterOptionsUiState {
    data object Loading : SearchFilterOptionsUiState
    data class Content(val options: AvailableSearchFilters) : SearchFilterOptionsUiState
    data class Error(val error: DomainError) : SearchFilterOptionsUiState
}

data class SearchOptions(
    val includeMovies: Boolean = true,
    val includeSeries: Boolean = true,
    val includeActors: Boolean = false,
) {
    fun withOption(option: SearchScopeOption, checked: Boolean): SearchOptions? {
        val next = when (option) {
            SearchScopeOption.Movies -> copy(includeMovies = checked)
            SearchScopeOption.Series -> copy(includeSeries = checked)
            SearchScopeOption.Actors -> copy(includeActors = checked)
        }
        return next.takeIf { it.includeMovies || it.includeSeries || it.includeActors }
    }
}

enum class SearchScopeOption { Movies, Series, Actors }

data class SearchFilterState(
    val selectedTypes: Set<SearchResultType> = SearchResultType.entries.toSet(),
    val selectedGenres: Set<String> = emptySet(),
    val selectedTags: Set<String> = emptySet(),
    val selectedYears: Set<Int> = emptySet(),
    val selectedYearDecades: Set<Int> = emptySet(),
    val selectedRatings: Set<String> = emptySet(),
    val playback: MediaPlaybackFilter = MediaPlaybackFilter.All,
    val favoriteOnly: Boolean = false,
) {
    fun toMediaItemFilterState(): MediaItemFilterState = MediaItemFilterState(
        selectedGenres = selectedGenres,
        selectedTags = selectedTags,
        selectedYears = selectedYears,
        selectedYearDecades = selectedYearDecades,
        selectedRatings = selectedRatings,
        playback = playback,
    )

    fun withMediaItemFilter(filter: MediaItemFilterState): SearchFilterState = copy(
        selectedGenres = filter.selectedGenres,
        selectedTags = filter.selectedTags,
        selectedYears = filter.selectedYears,
        selectedYearDecades = filter.selectedYearDecades,
        selectedRatings = filter.selectedRatings,
        playback = filter.playback,
    )
}

enum class SearchResultType { Movie, Series, Actor }

enum class SearchSortOption { Relevance, Title, Year, Playback }

enum class SearchSortDirection { Ascending, Descending }

data class AvailableSearchFilters(
    val types: List<SearchResultType>,
    val genres: List<String>,
    val tags: List<String>,
    val years: List<Int>,
    val yearDecades: List<Int>,
    val ratings: List<String>,
) {
    fun toMediaItemFilterOptions(): MediaItemFilterOptions = MediaItemFilterOptions(
        genres = genres,
        tags = tags,
        years = years,
        yearDecades = yearDecades,
        ratings = ratings,
    )
}

internal fun SearchUiState.withQuery(query: String): SearchUiState = when (this) {
    is SearchUiState.Content -> copy(query = query)
    is SearchUiState.Empty -> copy(query = query)
    is SearchUiState.Error -> copy(query = query)
    is SearchUiState.Loading -> copy(query = query)
    is SearchUiState.Idle -> copy(query = query)
}

internal fun SearchUiState.withOptions(options: SearchOptions): SearchUiState = when (this) {
    is SearchUiState.Content -> copy(options = options)
    is SearchUiState.Empty -> copy(options = options)
    is SearchUiState.Error -> copy(options = options)
    is SearchUiState.Loading -> copy(options = options)
    is SearchUiState.Idle -> copy(options = options)
}

internal fun SearchUiState.withDisplayStyle(displayStyle: MediaCardDisplayStyle): SearchUiState = when (this) {
    is SearchUiState.Content -> copy(displayStyle = displayStyle)
    is SearchUiState.Empty -> copy(displayStyle = displayStyle)
    is SearchUiState.Error -> copy(displayStyle = displayStyle)
    is SearchUiState.Loading -> copy(displayStyle = displayStyle)
    is SearchUiState.Idle -> copy(displayStyle = displayStyle)
}

internal fun SearchUiState.withSuggestions(suggestions: SearchSuggestionUiState): SearchUiState = when (this) {
    is SearchUiState.Content -> copy(suggestions = suggestions)
    is SearchUiState.Empty -> copy(suggestions = suggestions)
    is SearchUiState.Error -> copy(suggestions = suggestions)
    is SearchUiState.Loading -> copy(suggestions = suggestions)
    is SearchUiState.Idle -> copy(suggestions = suggestions)
}

package me.paxton.yanamix.feature.favorites

import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterOptions
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState

enum class FavoritesTab(
    val mediaTypes: Set<MediaType>,
    val favoritePeople: Boolean,
    val storageKey: String,
    val supportsDisplayStyle: Boolean,
) {
    Movies(setOf(MediaType.Movie), false, "movies", true),
    Series(setOf(MediaType.Series), false, "series", true),
    Actors(emptySet(), true, "actors", true),
    Episodes(setOf(MediaType.Episode), false, "episodes", false),
    Seasons(setOf(MediaType.Season), false, "seasons", true);

    val displayStyleKey: String get() = "favorites.$storageKey.displayStyle"
}

data class FavoritesUiState(
    val selectedTab: FavoritesTab = FavoritesTab.Movies,
    val tabStates: Map<FavoritesTab, FavoritesTabState> = emptyMap(),
    val displayStyles: Map<FavoritesTab, MediaCardDisplayStyle> = emptyMap(),
    // ADR-0043：当前可见标签手动刷新中的叠加态（保留旧结果 + 顶部/下拉刷新指示）。页级单值：一次只刷可见标签。
    val isRefreshing: Boolean = false,
) {
    val currentTabState: FavoritesTabState
        get() = tabStates[selectedTab] ?: FavoritesTabState.Loading

    fun displayStyleFor(tab: FavoritesTab): MediaCardDisplayStyle =
        displayStyles[tab] ?: MediaCardDisplayStyle.PosterGrid

    fun withTabState(tab: FavoritesTab, tabState: FavoritesTabState): FavoritesUiState =
        copy(tabStates = tabStates + (tab to tabState))
}

sealed interface FavoritesTabState {
    data object Loading : FavoritesTabState
    data class Content(
        val rawResults: List<SearchResult>,
        val filterOptions: MediaItemFilterOptions,
        val filter: MediaItemFilterState = MediaItemFilterState(),
    ) : FavoritesTabState
    data class Error(val error: DomainError) : FavoritesTabState
}

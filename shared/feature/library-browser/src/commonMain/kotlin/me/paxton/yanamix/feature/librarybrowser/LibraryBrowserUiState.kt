package me.paxton.yanamix.feature.librarybrowser

import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.MediaItem

enum class LibraryBrowserTab {
    All,
    Genres,
    Folders,
}

data class LibraryBrowserContent(
    val libraryName: String,
    val selectedTab: LibraryBrowserTab,
    val allItems: List<MediaItem>? = null,
    val genres: List<Genre>? = null,
    val folders: List<MediaItem>? = null,
    val loadingTab: LibraryBrowserTab? = null,
    val isRefreshing: Boolean = false,
)

sealed interface LibraryBrowserUiState {
    data object Loading : LibraryBrowserUiState
    data class Content(val content: LibraryBrowserContent) : LibraryBrowserUiState
    data class Error(val message: String) : LibraryBrowserUiState
}

sealed interface MediaListUiState {
    data object Loading : MediaListUiState
    data class Content(
        val title: String,
        val items: List<MediaItem>,
        val isRefreshing: Boolean = false,
    ) : MediaListUiState
    data class Error(val message: String) : MediaListUiState
}


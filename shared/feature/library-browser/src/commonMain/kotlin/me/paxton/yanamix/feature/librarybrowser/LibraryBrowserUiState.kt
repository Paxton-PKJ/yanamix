package me.paxton.yanamix.feature.librarybrowser

import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.Tag
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState

enum class LibraryBrowserTab {
    All,
    ContinueWatching,
    Favorites,
    Genres,
    Tags,
    BoxSets,
    Folders,
}

data class LibraryBrowserContent(
    val libraryName: String,
    val selectedTab: LibraryBrowserTab,
    val allItems: List<MediaItem>? = null,
    val continueWatching: List<MediaItem>? = null,
    val favorites: List<MediaItem>? = null,
    val genres: List<Genre>? = null,
    val tags: List<Tag>? = null,
    val boxSets: List<MediaItem>? = null,
    val folders: List<MediaItem>? = null,
    val loadingTab: LibraryBrowserTab? = null,
    val isRefreshing: Boolean = false,
    val displayStyle: MediaCardDisplayStyle = MediaCardDisplayStyle.PosterGrid,
    val filter: MediaItemFilterState = MediaItemFilterState(),
)

sealed interface LibraryBrowserUiState {
    data object Loading : LibraryBrowserUiState
    data class Content(val content: LibraryBrowserContent) : LibraryBrowserUiState
    data class Error(val error: DomainError) : LibraryBrowserUiState
}

sealed interface MediaListUiState {
    data object Loading : MediaListUiState
    data class Content(
        val title: String,
        val items: List<MediaItem>,
        val isRefreshing: Boolean = false,
        // 与库浏览「全部/收藏」同构的本地筛选与展示样式（复用 foundation sheet 组件）。
        val displayStyle: MediaCardDisplayStyle = MediaCardDisplayStyle.PosterGrid,
        val filter: MediaItemFilterState = MediaItemFilterState(),
    ) : MediaListUiState
    data class Error(val error: DomainError) : MediaListUiState
}

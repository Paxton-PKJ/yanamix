package me.paxton.yanamix.feature.library

import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaItem

data class LibrarySection(
    val library: LibrarySummary,
    val items: List<MediaItem>,
)

sealed interface LibraryUiState {
    data object Loading : LibraryUiState
    data class Content(
        val latestItems: List<MediaItem>,
        val watchHistoryItems: List<MediaItem>,
        val sections: List<LibrarySection>,
        val isRefreshing: Boolean = false,
    ) : LibraryUiState
    data object Empty : LibraryUiState
    data class Error(val message: String) : LibraryUiState
}

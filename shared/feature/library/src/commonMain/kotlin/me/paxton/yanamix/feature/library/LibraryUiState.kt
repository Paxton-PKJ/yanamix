package me.paxton.yanamix.feature.library

import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaItem

data class LibrarySection(
    val library: LibrarySummary,
    val items: List<MediaItem>,
)

/**
 * 分类管理弹窗中单个分类的展示态：分类信息 + 当前勾选状态（ADR-0034）。
 */
data class LibraryCategoryUi(
    val library: LibrarySummary,
    val visible: Boolean,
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

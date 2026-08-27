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

data class LibraryLoadFailure(
    val source: LibraryLoadFailureSource,
    val message: String,
    val libraryName: String? = null,
)

enum class LibraryLoadFailureSource {
    WatchHistory,
    LibrarySection,
}

sealed interface LibraryUiState {
    data object Loading : LibraryUiState
    data class Content(
        val latestItems: List<MediaItem>,
        val watchHistoryItems: List<MediaItem>,
        val sections: List<LibrarySection>,
        val isRefreshing: Boolean = false,
    ) : LibraryUiState
    /**
     * 首屏加载已经取得部分媒体库内容，但另一个独立数据源失败。
     * 已取得的 rails/history 继续展示，失败原因保持显式可见，不伪造为空数据。
     */
    data class Partial(
        val latestItems: List<MediaItem>,
        val watchHistoryItems: List<MediaItem>,
        val sections: List<LibrarySection>,
        val errors: List<LibraryLoadFailure>,
        val isRefreshing: Boolean = false,
    ) : LibraryUiState
    data object Empty : LibraryUiState
    data class Error(val message: String) : LibraryUiState
}

package me.paxton.yanamix.feature.library

import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.ui.strings.UiText

/**
 * 分区加载状态（ADR-0062）：与 [LibrarySection.items] **正交**的一根轴，与
 * `ServerPartition`/`PartitionStatus` 同构（见聚合三页既有范式）。
 *
 * 正交是关键：`Degraded` **不代表没有内容**。分区刷新失败时 [LibrarySection.items] 继续持有上一轮
 * 已取得的内容，rail 照常渲染；只有本地也没有任何内容时 `items` 才为空。二者的区分完全由
 * `items.isEmpty()` 给出，不额外设状态位。
 */
sealed interface SectionStatus {
    data object Loaded : SectionStatus

    /**
     * 本轮该分区加载失败。[error] 保留领域层原始错误，不在此处压成字符串——
     * 便于后续按错误类型分流（如只对 [DomainError.ExternalFailure] 自动退避重试）。
     */
    data class Degraded(val error: DomainError) : SectionStatus
}

data class LibrarySection(
    val library: LibrarySummary,
    val items: List<MediaItem>,
    /**
     * 缺省 [SectionStatus.Loaded]：既有构造点（成功路径、静默重读、测试）无需逐个改写，
     * 只有失败路径显式传 [SectionStatus.Degraded]。
     */
    val status: SectionStatus = SectionStatus.Loaded,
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
    val error: DomainError? = null,
    val messageText: UiText? = null,
    val libraryName: String? = null,
    val libraryId: me.paxton.yanamix.domain.id.LibraryId? = null,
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
     * 本轮加载取得了部分媒体库内容，但至少一个独立数据源失败（首屏与手动刷新共用，ADR-0062）。
     * 已取得的 rails/history 继续展示，失败保持显式可见，不伪造为空数据。
     *
     * ADR-0062 起 [errors] **不再驱动页面顶部的错误文本行**——那行会挤压布局、使失败瞬间整页上移。
     * 它现在只承载「本轮有失败」这一事实，由左上角服务器胶囊据此显示一处非侵入提示
     * （不列库名、不列原因）；具体哪个分区失败改由 [LibrarySection.status] 就地表达。
     */
    data class Partial(
        val latestItems: List<MediaItem>,
        val watchHistoryItems: List<MediaItem>,
        val sections: List<LibrarySection>,
        val errors: List<LibraryLoadFailure>,
        val isRefreshing: Boolean = false,
    ) : LibraryUiState
    data object Empty : LibraryUiState
    data class Error(
        val error: DomainError? = null,
        val messageText: UiText? = null,
    ) : LibraryUiState
}

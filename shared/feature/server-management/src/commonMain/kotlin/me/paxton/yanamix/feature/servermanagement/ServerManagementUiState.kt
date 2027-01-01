package me.paxton.yanamix.feature.servermanagement

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.server.ServerProfile

enum class ServerManagementMessageSeverity {
    Info,
    Success,
    Error,
}

sealed interface ServerManagementUiState {
    data object Loading : ServerManagementUiState
    data class Content(
        val servers: List<ServerProfile>,
        val operation: ServerManagementOperation = ServerManagementOperation.Idle,
        val message: String? = null,
        val messageSeverity: ServerManagementMessageSeverity = ServerManagementMessageSeverity.Error,
        val dialogMessage: ServerManagementDialogMessage? = null,
        val displayMode: ServerDisplayMode = ServerDisplayMode.List,
        val iconPresentation: ServerIconPresentation = ServerIconPresentation.Leading,
        // 服务器选项中的「管理分类」弹窗子状态；为 null 表示未打开（ADR-0034）。
        val categoryManager: ServerCategoryManagerUiState? = null,
        // 用户自定义标签编辑器；标签顺序完整保存在 ServerProfile，卡片两行预览不改变此处数据。
        val tagEditor: ServerTagEditorUiState? = null,
        // 「聚合服务器管理」弹窗是否打开（ADR-0042）。弹窗内每台服务器的勾选态直接读 servers 里
        // 的 ServerProfile.participatesInAggregation，无需额外子状态。
        val aggregationManagerOpen: Boolean = false,
        // 每服务器侧边栏钉选独立立即保存；只禁用正在保存的那一个开关，不阻塞登录／测试连接等操作。
        val sidebarPinUpdatesInProgress: Set<ServerId> = emptySet(),
        // 用户名和媒体统计按服务器、按字段独立加载；刷新失败的字段保留旧值，没有旧值时才保留原始
        // DomainResult.Failure，卡片仍可继续操作。
        val cardDetails: Map<ServerId, ServerCardDetails> = emptyMap(),
        val usernameVisibility: ServerUsernameVisibilityState = ServerUsernameVisibilityState.Loading,
        val usernameVisibilityUpdatesInProgress: Set<ServerId> = emptySet(),
        val lastPlayedVisibility: ServerLastPlayedVisibilityState = ServerLastPlayedVisibilityState.Loading,
        val lastPlayedVisibilityUpdatesInProgress: Set<ServerId> = emptySet(),
    ) : ServerManagementUiState
    data class Error(val message: String) : ServerManagementUiState
}

/**
 * 服务器管理页「管理分类」弹窗的子状态（ADR-0034）。
 *
 * 按被管理的 [serverId] 独立存在，随弹窗打开/关闭出现/消失。分类列表拉取与偏好读取
 * 都是异步的，故用 [phase] 表达加载/错误/就绪三态；就绪后 [ServerCategoryManagerPhase.Ready]
 * 携带按偏好顺序对齐后的全部分类（含未勾选）。
 */
data class ServerCategoryManagerUiState(
    val serverId: ServerId,
    val serverName: String,
    val phase: ServerCategoryManagerPhase,
)

sealed interface ServerCategoryManagerPhase {
    data object Loading : ServerCategoryManagerPhase
    data class Error(val message: String) : ServerCategoryManagerPhase
    data class Ready(val categories: List<ServerLibraryCategory>) : ServerCategoryManagerPhase
}

/** 分类管理弹窗展示用的单条分类：真实分类 + 当前勾选态。 */
data class ServerLibraryCategory(
    val library: LibrarySummary,
    val visible: Boolean,
)

data class ServerCardDetails(
    val username: ServerCardFieldState<String?> = ServerCardFieldState.NotRequested,
    val lastPlayedDate: ServerCardFieldState<kotlin.time.Instant?> = ServerCardFieldState.NotRequested,
    val collectionCounts: ServerCardFieldState<ServerCardCollectionCounts> = ServerCardFieldState.NotRequested,
    val serverVersion: String? = null,
    val cachedAt: kotlin.time.Instant? = null,
    val isRefreshing: Boolean = false,
)

/** 卡片详情刷新失败的一次性提示；[message] 已按锁定显示语言生成。 */
data class ServerCardRefreshFailure(
    val serverId: ServerId,
    val message: String,
)

data class ServerCardCollectionCounts(
    val movieCount: Int?,
    val seriesCount: Int?,
)

sealed interface ServerCardFieldState<out T> {
    data object NotRequested : ServerCardFieldState<Nothing>
    data object Loading : ServerCardFieldState<Nothing>
    data class Ready<T>(val value: T) : ServerCardFieldState<T>
    data class Failure(val result: DomainResult.Failure) : ServerCardFieldState<Nothing>
}

sealed interface ServerUsernameVisibilityState {
    data object Loading : ServerUsernameVisibilityState
    data class Ready(val serverIds: Set<ServerId>) : ServerUsernameVisibilityState
    data class Failure(val message: String) : ServerUsernameVisibilityState
}

sealed interface ServerLastPlayedVisibilityState {
    data object Loading : ServerLastPlayedVisibilityState
    data class Ready(val serverIds: Set<ServerId>) : ServerLastPlayedVisibilityState
    data class Failure(val message: String) : ServerLastPlayedVisibilityState
}

data class ServerTagEditorUiState(
    val serverId: ServerId,
    val serverName: String,
    val tags: List<String>,
    val lastPersistedTags: List<String>,
    val saving: Boolean = false,
    val message: String? = null,
)

data class ServerManagementDialogMessage(
    val text: String,
    val type: ServerManagementDialogMessageType,
)

enum class ServerManagementDialogMessageType {
    Success,
    Error,
}

enum class ServerManagementOperation {
    Idle,
    LoggingIn,
    LoggingOut,
    TestingConnection,
    Deleting,
}

enum class ServerDisplayMode {
    List,
    Grid,
}

enum class ServerIconPresentation {
    Leading,
    Background,
}

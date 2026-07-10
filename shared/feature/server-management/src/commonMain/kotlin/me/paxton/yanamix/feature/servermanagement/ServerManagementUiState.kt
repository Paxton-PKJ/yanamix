package me.paxton.yanamix.feature.servermanagement

import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.server.ServerProfile

sealed interface ServerManagementUiState {
    data object Loading : ServerManagementUiState
    data class Content(
        val servers: List<ServerProfile>,
        val operation: ServerManagementOperation = ServerManagementOperation.Idle,
        val message: String? = null,
        val dialogMessage: ServerManagementDialogMessage? = null,
        val displayMode: ServerDisplayMode = ServerDisplayMode.List,
        val iconPresentation: ServerIconPresentation = ServerIconPresentation.Leading,
        // 服务器选项中的「管理分类」弹窗子状态；为 null 表示未打开（ADR-0034）。
        val categoryManager: ServerCategoryManagerUiState? = null,
        // 「聚合服务器管理」弹窗是否打开（ADR-0042）。弹窗内每台服务器的勾选态直接读 servers 里
        // 的 ServerProfile.participatesInAggregation，无需额外子状态。
        val aggregationManagerOpen: Boolean = false,
        // 每服务器侧边栏钉选独立立即保存；只禁用正在保存的那一个开关，不阻塞登录／测试连接等操作。
        val sidebarPinUpdatesInProgress: Set<ServerId> = emptySet(),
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

package me.paxton.yanamix.feature.iconmanagement

import me.paxton.yanamix.domain.icon.IconPack

sealed interface IconManagementUiState {
    data object Loading : IconManagementUiState
    data class Content(
        val packs: List<IconPack>,
        val selectedPackId: String? = null,
        val query: String = "",
        val operation: IconManagementOperation = IconManagementOperation.Idle,
        /** 正在单独更新的图标包 id；用于把「更新中」加载态限定在该标签自身页面/标签内（不全页覆盖）。 */
        val updatingPackId: String? = null,
        val message: String? = null,
        val messageSeverity: IconManagementMessageSeverity = IconManagementMessageSeverity.Info,
        val dialogMessage: String? = null,
    ) : IconManagementUiState
    data class Error(val message: String) : IconManagementUiState
}

enum class IconManagementMessageSeverity {
    Info,
    Success,
    Error,
}

enum class IconManagementOperation {
    Idle,
    Importing,
    Updating,
    UpdatingAll,
    Deleting,
    Picking,
}


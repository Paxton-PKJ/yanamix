package me.paxton.yanamix.feature.iconmanagement

import me.paxton.yanamix.domain.icon.IconPack

sealed interface IconManagementUiState {
    data object Loading : IconManagementUiState
    data class Content(
        val packs: List<IconPack>,
        val selectedPackId: String? = null,
        val query: String = "",
        val operation: IconManagementOperation = IconManagementOperation.Idle,
        val message: String? = null,
        val dialogMessage: String? = null,
    ) : IconManagementUiState
    data class Error(val message: String) : IconManagementUiState
}

enum class IconManagementOperation {
    Idle,
    Importing,
    Updating,
    UpdatingAll,
    Deleting,
    Picking,
}


package me.paxton.yanamix.feature.servermanagement

import me.paxton.yanamix.domain.server.ServerProfile

sealed interface ServerManagementUiState {
    data object Loading : ServerManagementUiState
    data class Content(val servers: List<ServerProfile>) : ServerManagementUiState
    data class Error(val message: String) : ServerManagementUiState
}

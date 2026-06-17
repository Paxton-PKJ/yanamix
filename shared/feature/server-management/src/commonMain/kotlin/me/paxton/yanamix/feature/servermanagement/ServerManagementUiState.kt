package me.paxton.yanamix.feature.servermanagement

import me.paxton.yanamix.domain.server.ServerProfile

sealed interface ServerManagementUiState {
    data object Loading : ServerManagementUiState
    data class Content(
        val servers: List<ServerProfile>,
        val operation: ServerManagementOperation = ServerManagementOperation.Idle,
        val message: String? = null,
        val dialogMessage: String? = null,
    ) : ServerManagementUiState
    data class Error(val message: String) : ServerManagementUiState
}

enum class ServerManagementOperation {
    Idle,
    LoggingIn,
    LoggingOut,
    TestingConnection,
}

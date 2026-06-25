package me.paxton.yanamix.feature.servermanagement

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
    ) : ServerManagementUiState
    data class Error(val message: String) : ServerManagementUiState
}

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

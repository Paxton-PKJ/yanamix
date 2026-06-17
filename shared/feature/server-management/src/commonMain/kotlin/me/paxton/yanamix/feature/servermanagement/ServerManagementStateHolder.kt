package me.paxton.yanamix.feature.servermanagement

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.domain.server.ServerProfile

class ServerManagementStateHolder(
    private val serverRepo: ServerRepository,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<ServerManagementUiState>(ServerManagementUiState.Loading)
    val state: StateFlow<ServerManagementUiState> = _state.asStateFlow()

    init {
        scope.launch { load() }
    }

    fun retry() {
        scope.launch { load() }
    }

    fun clearDialogMessage() {
        val current = _state.value
        if (current is ServerManagementUiState.Content && current.dialogMessage != null) {
            _state.value = current.copy(dialogMessage = null)
        }
    }

    fun testConnection(serverUrl: String) {
        scope.launch {
            val previousServers = currentServers()
            _state.value = ServerManagementUiState.Content(
                servers = previousServers,
                operation = ServerManagementOperation.TestingConnection,
            )
            when (val result = serverRepo.testConnection(serverUrl)) {
                is DomainResult.Success -> {
                    _state.value = ServerManagementUiState.Content(
                        servers = previousServers,
                        dialogMessage = ServerManagementDialogMessage(
                            text = "连接测试成功",
                            type = ServerManagementDialogMessageType.Success,
                        ),
                    )
                }
                is DomainResult.Failure -> {
                    _state.value = ServerManagementUiState.Content(
                        servers = previousServers,
                        dialogMessage = ServerManagementDialogMessage(
                            text = result.error.toDisplayMessage(),
                            type = ServerManagementDialogMessageType.Error,
                        ),
                    )
                }
            }
        }
    }

    fun login(
        serverName: String,
        serverUrl: String,
        alternateLines: List<ServerConnectionLine>,
        username: String,
        password: String,
        onAuthenticated: (ServerProfile) -> Unit,
    ) {
        scope.launch {
            val previousServers = currentServers()
            _state.value = ServerManagementUiState.Content(
                servers = previousServers,
                operation = ServerManagementOperation.LoggingIn,
            )
            when (
                val result = serverRepo.login(
                    ServerLoginRequest(
                        serverUrl = serverUrl,
                        username = username,
                        password = password,
                        serverName = serverName.trim().takeIf { it.isNotBlank() },
                        alternateLines = alternateLines,
                    ),
                )
            ) {
                is DomainResult.Success -> {
                    load()
                    onAuthenticated(result.value.server)
                }
                is DomainResult.Failure -> {
                    _state.value = ServerManagementUiState.Content(
                        servers = previousServers,
                        dialogMessage = ServerManagementDialogMessage(
                            text = result.error.toDisplayMessage(),
                            type = ServerManagementDialogMessageType.Error,
                        ),
                    )
                }
            }
        }
    }

    fun logout(server: ServerProfile) {
        scope.launch {
            val previousServers = currentServers()
            _state.value = ServerManagementUiState.Content(
                servers = previousServers,
                operation = ServerManagementOperation.LoggingOut,
            )
            when (val result = serverRepo.logout(server.id)) {
                is DomainResult.Success -> load(message = "已退出登录")
                is DomainResult.Failure -> _state.value = ServerManagementUiState.Content(
                    servers = previousServers,
                    message = result.error.toDisplayMessage(),
                )
            }
        }
    }

    fun activateServer(server: ServerProfile, onActivated: (ServerProfile) -> Unit) {
        scope.launch {
            val previousServers = currentServers()
            when (val result = serverRepo.activateServer(server.id)) {
                is DomainResult.Success -> onActivated(server)
                is DomainResult.Failure -> _state.value = ServerManagementUiState.Content(
                    servers = previousServers,
                    message = result.error.toDisplayMessage(),
                )
            }
        }
    }

    private suspend fun load(message: String? = null) {
        _state.value = ServerManagementUiState.Loading
        when (val result = serverRepo.servers()) {
            is DomainResult.Success -> {
                _state.value = ServerManagementUiState.Content(
                    servers = result.value,
                    message = message,
                )
            }
            is DomainResult.Failure -> {
                _state.value = ServerManagementUiState.Error(result.error.toDisplayMessage())
            }
        }
    }

    private fun currentServers(): List<ServerProfile> = when (val current = _state.value) {
        is ServerManagementUiState.Content -> current.servers
        else -> emptyList()
    }
}

private fun DomainError.toDisplayMessage(): String = when (this) {
    is DomainError.ExternalFailure -> cause?.takeIf { it.isNotBlank() }?.let { "$message $it" } ?: message
    else -> message
}

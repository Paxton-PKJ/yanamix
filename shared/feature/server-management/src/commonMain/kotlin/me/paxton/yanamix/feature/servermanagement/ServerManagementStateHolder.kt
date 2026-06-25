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
    private val readIconPresentation: suspend () -> ServerIconPresentation,
    private val writeIconPresentation: suspend (ServerIconPresentation) -> Unit,
) {
    private val _state = MutableStateFlow<ServerManagementUiState>(ServerManagementUiState.Loading)
    val state: StateFlow<ServerManagementUiState> = _state.asStateFlow()

    init {
        scope.launch { load() }
    }

    fun retry() {
        scope.launch { load() }
    }

    fun refreshAfterExternalChange() {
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
            val previous = currentContent()
            val previousServers = previous?.servers.orEmpty()
            _state.value = ServerManagementUiState.Content(
                servers = previousServers,
                operation = ServerManagementOperation.TestingConnection,
                displayMode = previous.displayModeOrDefault(),
                iconPresentation = previous.iconPresentationOrDefault(),
            )
            when (val result = serverRepo.testConnection(serverUrl)) {
                is DomainResult.Success -> {
                    _state.value = ServerManagementUiState.Content(
                        servers = previousServers,
                        displayMode = previous.displayModeOrDefault(),
                        iconPresentation = previous.iconPresentationOrDefault(),
                        dialogMessage = ServerManagementDialogMessage(
                            text = "连接测试成功",
                            type = ServerManagementDialogMessageType.Success,
                        ),
                    )
                }
                is DomainResult.Failure -> {
                    _state.value = ServerManagementUiState.Content(
                        servers = previousServers,
                        displayMode = previous.displayModeOrDefault(),
                        iconPresentation = previous.iconPresentationOrDefault(),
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
            val previous = currentContent()
            val previousServers = previous?.servers.orEmpty()
            _state.value = ServerManagementUiState.Content(
                servers = previousServers,
                operation = ServerManagementOperation.LoggingIn,
                displayMode = previous.displayModeOrDefault(),
                iconPresentation = previous.iconPresentationOrDefault(),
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
                        displayMode = previous.displayModeOrDefault(),
                        iconPresentation = previous.iconPresentationOrDefault(),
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
            val previous = currentContent()
            val previousServers = previous?.servers.orEmpty()
            _state.value = ServerManagementUiState.Content(
                servers = previousServers,
                operation = ServerManagementOperation.LoggingOut,
                displayMode = previous.displayModeOrDefault(),
                iconPresentation = previous.iconPresentationOrDefault(),
            )
            when (val result = serverRepo.logout(server.id)) {
                is DomainResult.Success -> load(message = "已退出登录")
                is DomainResult.Failure -> _state.value = ServerManagementUiState.Content(
                    servers = previousServers,
                    displayMode = previous.displayModeOrDefault(),
                    iconPresentation = previous.iconPresentationOrDefault(),
                    message = result.error.toDisplayMessage(),
                )
            }
        }
    }

    fun activateServer(server: ServerProfile, onActivated: (ServerProfile) -> Unit) {
        scope.launch {
            val previous = currentContent()
            val previousServers = previous?.servers.orEmpty()
            when (val result = serverRepo.activateServer(server.id)) {
                is DomainResult.Success -> onActivated(server)
                is DomainResult.Failure -> _state.value = ServerManagementUiState.Content(
                    servers = previousServers,
                    displayMode = previous.displayModeOrDefault(),
                    iconPresentation = previous.iconPresentationOrDefault(),
                    message = result.error.toDisplayMessage(),
                )
            }
        }
    }

    fun deleteServer(server: ServerProfile) {
        scope.launch {
            val previous = currentContent()
            val previousServers = previous?.servers.orEmpty()
            _state.value = ServerManagementUiState.Content(
                servers = previousServers,
                operation = ServerManagementOperation.Deleting,
                displayMode = previous.displayModeOrDefault(),
                iconPresentation = previous.iconPresentationOrDefault(),
            )
            when (val result = serverRepo.deleteServer(server.id)) {
                is DomainResult.Success -> {
                    // 直接更新状态而不是走 load()→Loading→Content，
                    // 避免 Loading 闪烁中断 item 消失动画和网格重排动画。
                    val remainingServers = previousServers.filter { it.id != server.id }
                    _state.value = ServerManagementUiState.Content(
                        servers = remainingServers,
                        displayMode = previous.displayModeOrDefault(),
                        iconPresentation = previous.iconPresentationOrDefault(),
                    )
                }
                is DomainResult.Failure -> _state.value = ServerManagementUiState.Content(
                    servers = previousServers,
                    displayMode = previous.displayModeOrDefault(),
                    iconPresentation = previous.iconPresentationOrDefault(),
                    message = result.error.toDisplayMessage(),
                )
            }
        }
    }

    fun setDisplayMode(mode: ServerDisplayMode) {
        val current = _state.value
        if (current is ServerManagementUiState.Content) {
            _state.value = current.copy(displayMode = mode)
        }
    }

    fun setIconPresentation(presentation: ServerIconPresentation) {
        val current = _state.value
        if (current is ServerManagementUiState.Content) {
            _state.value = current.copy(iconPresentation = presentation)
            scope.launch {
                writeIconPresentation(presentation)
            }
        }
    }

    private suspend fun load(message: String? = null) {
        val previous = currentContent()
        val iconPresentation = previous?.iconPresentation ?: readIconPresentation()
        _state.value = ServerManagementUiState.Loading
        when (val result = serverRepo.servers()) {
            is DomainResult.Success -> {
                _state.value = ServerManagementUiState.Content(
                    servers = result.value,
                    message = message,
                    displayMode = previous.displayModeOrDefault(),
                    iconPresentation = iconPresentation,
                )
            }
            is DomainResult.Failure -> {
                _state.value = ServerManagementUiState.Error(result.error.toDisplayMessage())
            }
        }
    }

    private fun currentContent(): ServerManagementUiState.Content? = _state.value as? ServerManagementUiState.Content
}

private fun ServerManagementUiState.Content?.displayModeOrDefault(): ServerDisplayMode =
    this?.displayMode ?: ServerDisplayMode.List

private fun ServerManagementUiState.Content?.iconPresentationOrDefault(): ServerIconPresentation =
    this?.iconPresentation ?: ServerIconPresentation.Leading

private fun DomainError.toDisplayMessage(): String = when (this) {
    is DomainError.ExternalFailure -> cause?.takeIf { it.isNotBlank() }?.let { "$message $it" } ?: message
    else -> message
}

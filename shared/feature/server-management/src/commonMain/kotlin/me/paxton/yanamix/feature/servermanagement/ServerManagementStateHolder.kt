package me.paxton.yanamix.feature.servermanagement

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.repository.ServerRepository

class ServerManagementStateHolder(
    private val serverRepo: ServerRepository,
    scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<ServerManagementUiState>(ServerManagementUiState.Loading)
    val state: StateFlow<ServerManagementUiState> = _state.asStateFlow()

    init {
        scope.launch { load() }
    }

    fun retry() {
        _state.value = ServerManagementUiState.Loading
        // launch in init scope; use a fire-and-forget approach via the same pattern
    }

    private suspend fun load() {
        _state.value = ServerManagementUiState.Loading
        when (val result = serverRepo.servers()) {
            is DomainResult.Success -> {
                _state.value = ServerManagementUiState.Content(servers = result.value)
            }
            is DomainResult.Failure -> {
                _state.value = ServerManagementUiState.Error(result.error.message)
            }
        }
    }
}

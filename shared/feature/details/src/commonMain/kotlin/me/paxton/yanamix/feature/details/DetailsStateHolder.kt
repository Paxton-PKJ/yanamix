package me.paxton.yanamix.feature.details

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.repository.MediaRepository

class DetailsStateHolder(
    private val mediaRepo: MediaRepository,
    private val ref: MediaRef,
    scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<DetailsUiState>(DetailsUiState.Loading)
    val state: StateFlow<DetailsUiState> = _state.asStateFlow()

    init {
        scope.launch { load() }
    }

    fun retry() {
        _state.value = DetailsUiState.Loading
    }

    private suspend fun load() {
        _state.value = DetailsUiState.Loading
        when (val result = mediaRepo.details(ref)) {
            is DomainResult.Success -> {
                _state.value = DetailsUiState.Content(detail = result.value)
            }
            is DomainResult.Failure -> {
                _state.value = DetailsUiState.Error(result.error.message)
            }
        }
    }
}

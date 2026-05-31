package me.paxton.yanamix.feature.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.repository.MediaRepository

class LibraryStateHolder(
    private val mediaRepo: MediaRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<LibraryUiState>(LibraryUiState.Loading)
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    init {
        scope.launch { load() }
    }

    fun retry() {
        scope.launch { load() }
    }

    private suspend fun load() {
        _state.value = LibraryUiState.Loading

        val libsResult = mediaRepo.libraries(LibraryQuery(serverId))
        val libraries = when (libsResult) {
            is DomainResult.Success -> libsResult.value
            is DomainResult.Failure -> {
                _state.value = LibraryUiState.Error(libsResult.error.message)
                return
            }
        }

        if (libraries.isEmpty()) {
            _state.value = LibraryUiState.Empty
            return
        }

        val sections = libraries.map { lib ->
            val itemsResult = mediaRepo.browse(MediaQuery(serverId, libraryId = lib.id))
            val items = when (itemsResult) {
                is DomainResult.Success -> itemsResult.value
                is DomainResult.Failure -> {
                    _state.value = LibraryUiState.Error(itemsResult.error.message)
                    return
                }
            }
            LibrarySection(library = lib, items = items)
        }

        _state.value = LibraryUiState.Content(sections = sections)
    }
}

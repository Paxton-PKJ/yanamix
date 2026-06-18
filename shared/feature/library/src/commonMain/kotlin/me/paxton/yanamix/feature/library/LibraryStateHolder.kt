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
import me.paxton.yanamix.domain.media.MediaSort
import me.paxton.yanamix.domain.media.MediaSortField
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PageRequest
import me.paxton.yanamix.domain.media.SortDirection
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

        // Fetch latest items for the recommendation carousel.
        // If latest fails, we still build library sections; the carousel
        // will simply have zero recommendations without blocking the page.
        val latestItemsResult = mediaRepo.latest(
            MediaQuery(
                serverId = serverId,
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
                page = PageRequest(limit = 15),
            ),
        )
        val latestItems = (latestItemsResult as? DomainResult.Success)?.value.orEmpty()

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
            val itemsResult = mediaRepo.browse(
                MediaQuery(
                    serverId = serverId,
                    libraryId = lib.id,
                    mediaTypes = setOf(MediaType.Movie, MediaType.Series),
                    sort = MediaSort(MediaSortField.CreatedAt, SortDirection.Descending),
                    // Product requirement: category previews show the latest 15 movie/series root items only.
                    page = PageRequest(limit = 15),
                ),
            )
            val items = when (itemsResult) {
                is DomainResult.Success -> itemsResult.value
                is DomainResult.Failure -> {
                    _state.value = LibraryUiState.Error(itemsResult.error.message)
                    return
                }
            }
            LibrarySection(library = lib, items = items)
        }

        _state.value = LibraryUiState.Content(
            latestItems = latestItems,
            sections = sections,
        )
    }
}

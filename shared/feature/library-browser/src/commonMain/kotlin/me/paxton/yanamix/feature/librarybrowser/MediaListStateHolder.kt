package me.paxton.yanamix.feature.librarybrowser

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.repository.MediaRepository

class MediaListStateHolder(
    private val mediaRepo: MediaRepository,
    private val serverId: ServerId,
    private val libraryId: LibraryId,
    private val title: String,
    private val filter: MediaListFilter,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<MediaListUiState>(MediaListUiState.Loading)
    val state: StateFlow<MediaListUiState> = _state.asStateFlow()

    init {
        scope.launch { load(CachePolicy.Default) }
    }

    fun retry() {
        scope.launch { load(CachePolicy.ForceRefresh) }
    }

    private suspend fun load(cachePolicy: CachePolicy) {
        _state.value = MediaListUiState.Loading
        val query = when (filter) {
            is MediaListFilter.Genre -> MediaQuery(
                serverId = serverId,
                libraryId = libraryId,
                genreId = filter.genreRef.genreId,
                recursive = true,
                mediaTypes = mediaCardTypes,
                cachePolicy = cachePolicy,
            )
            is MediaListFilter.Folder -> MediaQuery(
                serverId = serverId,
                libraryId = LibraryId(filter.folderRef.mediaId.value),
                recursive = true,
                mediaTypes = mediaCardTypes,
                cachePolicy = cachePolicy,
            )
        }
        _state.value = when (val result = mediaRepo.browse(query)) {
            is DomainResult.Success -> MediaListUiState.Content(title = title, items = result.value)
            is DomainResult.Failure -> MediaListUiState.Error(result.error.message)
        }
    }
}


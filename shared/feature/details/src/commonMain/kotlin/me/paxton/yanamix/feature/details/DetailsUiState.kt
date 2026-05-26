package me.paxton.yanamix.feature.details

import me.paxton.yanamix.domain.media.MediaDetail

sealed interface DetailsUiState {
    data object Loading : DetailsUiState
    data class Content(val detail: MediaDetail) : DetailsUiState
    data class Error(val message: String) : DetailsUiState
}

package me.paxton.yanamix.feature.persondetails

import me.paxton.yanamix.domain.media.PersonDetail

sealed interface PersonDetailsUiState {
    data object Loading : PersonDetailsUiState

    data class Content(
        val detail: PersonDetail,
        val isRefreshing: Boolean = false,
    ) : PersonDetailsUiState

    data class Error(val message: String) : PersonDetailsUiState
}

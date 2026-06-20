package me.paxton.yanamix.feature.details

import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks

sealed interface DetailsUiState {
    data object Loading : DetailsUiState

    data class Content(
        val detail: MediaDetail,
        val selectedSeasonNumber: Int? = null,
        val seasonEpisodes: List<EpisodeSummary> = emptyList(),
        val overview: String? = null,
        val playbackTargetRef: MediaRef? = null,
        val playbackButton: PlaybackButtonState = PlaybackButtonState(),
        val tracks: PlayerTracks? = null,
        val sources: List<PlayerMediaSource> = emptyList(),
        val selectedTracks: UserTrackSelection = UserTrackSelection(),
        val tracksError: String? = null,
        val favoriteError: String? = null,
    ) : DetailsUiState {
        val seasons: List<SeasonSummary> get() = detail.seasons
    }

    data class Error(val message: String) : DetailsUiState
}

data class PlaybackButtonState(
    val text: String = "播放",
    val progressFraction: Float? = null,
    val enabled: Boolean = false,
)

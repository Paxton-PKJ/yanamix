package me.paxton.yanamix.feature.details

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.videoplayer.api.PlayerMedia

class DetailsStateHolder(
    private val mediaRepo: MediaRepository,
    private val playbackUseCase: PlaybackUseCase,
    private val resolvePlaybackTargetUseCase: ResolvePlaybackTargetUseCase,
    private val trackSelectionRepository: TrackSelectionRepository,
    private val ref: MediaRef,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<DetailsUiState>(DetailsUiState.Loading)
    val state: StateFlow<DetailsUiState> = _state.asStateFlow()

    // Cancels an in-flight track preview when the season changes again before it completes.
    private var resolveTracksJob: Job? = null

    // The playback target whose track selection this page reads/writes (resume episode for a series,
    // the item itself otherwise). The reverse-sync subscription follows it as the season changes.
    private val activeTargetRef = MutableStateFlow<MediaRef?>(null)

    init {
        scope.launch { load() }
        scope.launch { observeExternalSelectionChanges() }
    }

    // Reflects a selection made elsewhere (the player overlay writes the same repository) back into
    // the details page without a reload. Subscribes to the active playback target ref — the same key
    // the player reads/writes — and re-subscribes when it changes. Only applies once tracks are
    // resolved so the ids map to a track; skips no-op echoes of this page's own writes.
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun observeExternalSelectionChanges() {
        activeTargetRef
            .flatMapLatest { target ->
                if (target == null) flowOf(null) else trackSelectionRepository.observe(target)
            }
            .collect { stored ->
                if (stored == null) return@collect
                val current = _state.value as? DetailsUiState.Content ?: return@collect
                if (current.tracks == null) return@collect
                val merged = current.selectedTracks.copy(
                    videoTrackId = stored.videoTrackId,
                    audioTrackId = stored.audioTrackId,
                    subtitleTrackId = stored.subtitleTrackId,
                )
                if (merged != current.selectedTracks) {
                    _state.value = current.copy(selectedTracks = merged)
                }
            }
    }

    fun retry() {
        scope.launch { load() }
    }

    fun selectSeason(seasonNumber: Int?) {
        val current = _state.value as? DetailsUiState.Content ?: return
        if (current.selectedSeasonNumber == seasonNumber) return
        val episodes = current.detail.episodesForSeason(seasonNumber)
        val targetEpisode = episodes.resumeTargetEpisode()
        val targetRef = targetEpisode?.let { MediaRef(ref.serverId, it.id) }
        _state.value = current.copy(
            selectedSeasonNumber = seasonNumber,
            seasonEpisodes = episodes,
            overview = current.detail.overviewForSeason(seasonNumber),
            playbackTargetRef = targetRef,
            playbackButton = current.detail.playbackButtonState(targetRef),
        )
        targetRef?.let { resolveTracks(it) }
    }

    fun toggleFavorite() {
        val current = _state.value as? DetailsUiState.Content ?: return
        val newFavorite = !current.detail.isFavorite
        scope.launch {
            when (val result = mediaRepo.setFavorite(ref, newFavorite)) {
                is DomainResult.Success ->
                    _state.value = current.copy(detail = current.detail.copy(isFavorite = newFavorite))
                is DomainResult.Failure ->
                    _state.value = current.copy(favoriteError = result.error.message)
            }
        }
    }

    fun clearFavoriteError() {
        val current = _state.value
        if (current is DetailsUiState.Content && current.favoriteError != null) {
            _state.value = current.copy(favoriteError = null)
        }
    }

    fun selectAudioTrack(trackId: String?) = updateSelection { it.copy(audioTrackId = trackId) }

    fun selectSubtitleTrack(trackId: String?) = updateSelection { it.copy(subtitleTrackId = trackId) }

    fun selectVideoTrack(trackId: String?) = updateSelection { it.copy(videoTrackId = trackId) }

    fun selectSource(sourceId: String?) = updateSelection { it.copy(preferredSourceId = sourceId) }

    private fun updateSelection(transform: (UserTrackSelection) -> UserTrackSelection) {
        val current = _state.value as? DetailsUiState.Content ?: return
        val updated = transform(current.selectedTracks)
        _state.value = current.copy(selectedTracks = updated)
        // Persist against the actual playback target (resume episode for a series, the item itself for
        // a movie/episode). prepare() reads the selection by the same target ref; writing it to the
        // details `ref` would store a series-level key the player never reads back.
        val persistRef = current.playbackTargetRef ?: ref
        scope.launch { trackSelectionRepository.set(persistRef, updated) }
    }

    private suspend fun load() {
        _state.value = DetailsUiState.Loading
        val detail = when (val result = mediaRepo.details(ref)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> {
                _state.value = DetailsUiState.Error(result.error.message)
                return
            }
        }

        val targetRef = resolvePlaybackTarget(detail)
        val selectedSeason = targetRef?.let { detail.seasonNumberOf(it) }
            ?: detail.defaultSeasonNumber()
        val episodes = detail.episodesForSeason(selectedSeason)

        _state.value = DetailsUiState.Content(
            detail = detail,
            selectedSeasonNumber = selectedSeason,
            seasonEpisodes = episodes,
            overview = detail.overviewForSeason(selectedSeason),
            playbackTargetRef = targetRef,
            playbackButton = detail.playbackButtonState(targetRef),
        )

        targetRef?.let { resolveTracks(it) }
    }

    private suspend fun resolvePlaybackTarget(detail: MediaDetail): MediaRef? = when (detail.type) {
        MediaType.Movie, MediaType.Episode -> ref
        MediaType.Series -> when (val result = resolvePlaybackTargetUseCase.resolve(ref)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> null
        }
        else -> null
    }

    private fun resolveTracks(targetRef: MediaRef) {
        activeTargetRef.value = targetRef
        resolveTracksJob?.cancel()
        resolveTracksJob = scope.launch {
            when (val result = playbackUseCase.resolvePlayback(targetRef)) {
                is DomainResult.Success -> applyResolvedTracks(result.value)
                is DomainResult.Failure -> {
                    val current = _state.value as? DetailsUiState.Content ?: return@launch
                    // Surface the failure explicitly; do not fabricate an empty track list (AGENTS.md).
                    _state.value = current.copy(tracks = null, tracksError = result.error.message)
                }
            }
        }
    }

    private fun applyResolvedTracks(media: PlayerMedia) {
        val current = _state.value as? DetailsUiState.Content ?: return
        val selected = media.sources.firstOrNull()?.selectedTracks
        _state.value = current.copy(
            tracks = media.tracks,
            sources = media.sources,
            tracksError = null,
            selectedTracks = UserTrackSelection(
                videoTrackId = selected?.videoTrackId,
                audioTrackId = selected?.audioTrackId,
                subtitleTrackId = selected?.subtitleTrackId,
                preferredSourceId = current.selectedTracks.preferredSourceId,
            ),
        )
    }

    private fun MediaDetail.defaultSeasonNumber(): Int? =
        seasons.minByOrNull { it.seasonNumber ?: Int.MAX_VALUE }?.seasonNumber
}

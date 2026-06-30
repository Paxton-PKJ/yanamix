package me.paxton.yanamix.videoplayer.backend.mpv

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerSurfacePlatform
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

internal class MpvMediaPlayer(
    private val engine: MpvEngine,
    override val capabilities: PlayerCapabilities,
    private val errorMapper: MpvErrorMapper = MpvErrorMapper(),
) : MediaPlayer {
    private val commands = MpvCommandAdapter(engine)
    private val mediaLoader = MpvMediaLoader(commands)
    private val _state = MutableStateFlow(PlayerState.Idle)
    private val eventAdapter = MpvEventAdapter(
        engine = engine,
        initialState = { _state.value },
        errorMapper = errorMapper,
    )
    private val localEvents = MutableSharedFlow<PlayerEvent>(replay = 32)
    private var initialized = false
    private var activeSurfaceHandle: PlayerSurfaceHandle? = null
    private var currentMedia: PlayerMedia? = null
    private var currentLoadRequest: MpvLoadRequest? = null
    private var selectedTracks: SelectedTrackState = SelectedTrackState()

    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    override val events: Flow<PlayerEvent> = merge(localEvents.asSharedFlow(), eventAdapter.events)
        .onEach { event -> applyObservedEvent(event) }

    override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        currentMedia = null
        currentLoadRequest = null
        selectedTracks = SelectedTrackState()
        transitionTo(PlayerState.Loading)
        val initializationError = ensureInitialized()
        if (initializationError != null) return fail(initializationError)
        return when (val result = mediaLoader.load(media, startPosition)) {
            is MpvEngineResult.Success -> {
                currentMedia = media
                currentLoadRequest = result.value
                selectedTracks = result.value.selectedTracks
                transitionTo(PlayerState.Ready)
                emit(PlayerEvent.SourceChanged(result.value.sourceId))
                emitTracksChanged(result.value.tracks, selectedTracks, TrackChangeOrigin.System)
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    override suspend fun play(): PlayerResult<Unit> = runPlaybackCommand(PlayerState.Playing) { commands.play() }
    override suspend fun pause(): PlayerResult<Unit> = runPlaybackCommand(PlayerState.Paused) { commands.pause() }
    override suspend fun stop(): PlayerResult<Unit> = runPlaybackCommand(PlayerState.Stopped) { commands.stop() }

    override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        if (!capabilities.supportsSeek) {
            return fail(PlayerError.UnsupportedOperation("Seek is not supported by this mpv runtime."))
        }
        val loadRequest = currentLoadRequest ?: return fail(
            PlayerError.InvalidState("Cannot seek before media is loaded."),
        )
        return when (
            val result = commands.seek(
                MpvSeekRequest(
                    position = position,
                    sourceId = loadRequest.sourceId,
                    delivery = loadRequest.delivery,
                ),
            )
        ) {
            is MpvEngineResult.Success -> {
                emit(PlayerEvent.PositionChanged(position))
                emit(PlayerEvent.SeekCompleted(position))
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        if (!capabilities.supportsMultipleAudioTracks) {
            return fail(PlayerError.UnsupportedOperation("Audio track selection is not supported by this mpv runtime."))
        }
        val loadRequest = currentLoadRequest ?: return fail(
            PlayerError.InvalidState("Cannot select an audio track before media is loaded."),
        )
        if (loadRequest.tracks.audio.none { it.id == trackId }) {
            return fail(PlayerError.InvalidState("Audio track $trackId is not available in the current source."))
        }
        return when (val result = commands.selectAudioTrack(MpvTrackSelection(loadRequest.mpvAudioId(trackId)))) {
            is MpvEngineResult.Success -> {
                updateSelectedTracks(loadRequest.tracks, selectedTracks.copy(audioTrackId = trackId))
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        if (!capabilities.supportsMultipleSubtitleTracks && !capabilities.supportsExternalSubtitles) {
            return fail(PlayerError.UnsupportedOperation("Subtitle selection is not supported by this mpv runtime."))
        }
        val loadRequest = currentLoadRequest ?: return fail(
            PlayerError.InvalidState("Cannot select a subtitle track before media is loaded."),
        )
        val externalSubtitle = if (trackId == null) {
            null
        } else {
            val subtitle = loadRequest.tracks.subtitles.firstOrNull { it.id == trackId }
                ?: return fail(
                    PlayerError.InvalidState("Subtitle track $trackId is not available in the current source."),
                )
            if (subtitle.isExternal && !capabilities.supportsExternalSubtitles) {
                return fail(PlayerError.UnsupportedOperation("External subtitles are not supported by this mpv runtime."))
            }
            loadRequest.externalSubtitles.firstOrNull { it.trackId == trackId }
        }
        // Embedded subtitles select by mpv ordinal; external ones go through sub-add (externalSubtitle
        // non-null, mpvId null). `mpvSubtitleId` returns null exactly for external ids, matching that.
        val mpvSubtitleId = trackId?.let { loadRequest.mpvSubtitleId(it) }
        return when (
            val result = commands.selectSubtitleTrack(
                MpvSubtitleSelection(mpvSubtitleId, externalSubtitle),
            )
        ) {
            is MpvEngineResult.Success -> {
                updateSelectedTracks(loadRequest.tracks, selectedTracks.copy(subtitleTrackId = trackId))
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        if (!capabilities.supportsVideoTrackSelection) {
            return fail(PlayerError.UnsupportedOperation("Video track selection is not supported by this mpv runtime."))
        }
        val loadRequest = currentLoadRequest ?: return fail(
            PlayerError.InvalidState("Cannot select a video track before media is loaded."),
        )
        if (loadRequest.tracks.video.none { it.id == trackId }) {
            return fail(PlayerError.InvalidState("Video track $trackId is not available in the current source."))
        }
        return when (val result = commands.selectVideoTrack(MpvTrackSelection(loadRequest.mpvVideoId(trackId)))) {
            is MpvEngineResult.Success -> {
                updateSelectedTracks(loadRequest.tracks, selectedTracks.copy(videoTrackId = trackId))
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    override suspend fun selectSource(sourceId: String): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        if (!capabilities.supportsSourceSelection) {
            return fail(PlayerError.UnsupportedOperation("Source selection is not supported by this mpv runtime."))
        }
        val media = currentMedia ?: return fail(
            PlayerError.InvalidState("Cannot select a source before media is loaded."),
        )
        if (media.sources.none { it.id == sourceId }) {
            return fail(PlayerError.InvalidState("Source $sourceId is not available in the current media."))
        }
        val loadRequest = when (val request = mediaLoader.buildLoadRequest(media, sourceId)) {
            is MpvEngineResult.Success -> request.value
            is MpvEngineResult.Failure -> return fail(errorMapper.map(request.failure))
        }
        return when (val result = commands.selectSource(MpvSourceSelection(loadRequest))) {
            is MpvEngineResult.Success -> {
                currentLoadRequest = loadRequest
                selectedTracks = loadRequest.selectedTracks
                emit(PlayerEvent.SourceChanged(sourceId))
                emitTracksChanged(loadRequest.tracks, selectedTracks, TrackChangeOrigin.System)
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        if (!capabilities.supportsPlaybackSpeedChange) {
            return fail(
                PlayerError.UnsupportedOperation("Playback speed changes are not supported by this mpv runtime."),
            )
        }
        return runUnitCommand { commands.setPlaybackSpeed(speed) }
    }

    override suspend fun toggleStatsOverlay(): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        if (!capabilities.supportsStatsOverlay) {
            return fail(
                PlayerError.UnsupportedOperation("The stats overlay is not supported by this mpv runtime."),
            )
        }
        if (currentLoadRequest == null) {
            return fail(PlayerError.InvalidState("Cannot toggle the stats overlay before media is loaded."))
        }
        return runUnitCommand { commands.toggleStatsOverlay() }
    }

    override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> {
        if (isReleased()) return invalidReleased()
        val validationError = validateSurfaceRequest(request)
        if (validationError != null) return fail(validationError)
        val releaseError = unbindActiveSurface()
        if (releaseError != null) return fail(releaseError)
        return when (val result = commands.bindSurface(request)) {
            is MpvEngineResult.Success -> {
                activeSurfaceHandle = result.value
                emit(PlayerEvent.SurfaceChanged(result.value))
                PlayerResult.Success(result.value)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        return when (val result = commands.unbindSurface(handle)) {
            is MpvEngineResult.Success -> {
                if (activeSurfaceHandle == handle) {
                    activeSurfaceHandle = null
                }
                emit(PlayerEvent.SurfaceChanged(null))
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    override suspend fun release(): PlayerResult<Unit> {
        val surfaceReleaseError = unbindActiveSurface()
        return when (val result = commands.release()) {
            is MpvEngineResult.Success -> {
                if (surfaceReleaseError != null) {
                    activeSurfaceHandle = null
                    transitionTo(PlayerState.Released)
                    emit(PlayerEvent.ErrorOccurred(surfaceReleaseError))
                    return PlayerResult.Failure(surfaceReleaseError)
                }
                activeSurfaceHandle = null
                transitionTo(PlayerState.Released)
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    private suspend fun updateSelectedTracks(
        tracks: PlayerTracks,
        selected: SelectedTrackState,
    ) {
        selectedTracks = selected
        emitTracksChanged(tracks, selected, TrackChangeOrigin.User)
    }

    // tracks and selected both carry datasource ids (mpv ordinals never leave the engine call site,
    // see ADR-0023), so the event is emitted directly with no id translation.
    private suspend fun emitTracksChanged(
        tracks: PlayerTracks,
        selected: SelectedTrackState,
        origin: TrackChangeOrigin,
    ) {
        emit(
            PlayerEvent.TracksChanged(
                tracks = tracks,
                selected = selected,
                origin = origin,
            ),
        )
    }

    private fun validateSurfaceRequest(request: PlayerSurfaceRequest): PlayerError? {
        if (!capabilities.supportsSurfaceBinding) {
            return PlayerError.SurfaceBindingFailed("Surface binding is not supported by this mpv runtime.")
        }
        val descriptor = request.surface.descriptor
        if (
            descriptor.platform == PlayerSurfacePlatform.Unknown ||
            descriptor.host == PlayerSurfaceHost.Unknown
        ) {
            return PlayerError.SurfaceBindingFailed("Surface descriptor must declare a platform and host.")
        }
        val host = descriptor.host
        if (host !in capabilities.surfaceCapabilities.supportedHosts) {
            return PlayerError.SurfaceBindingFailed(
                "Surface host $host is not supported by this mpv runtime.",
            )
        }
        return null
    }

    private suspend fun unbindActiveSurface(): PlayerError? {
        val handle = activeSurfaceHandle ?: return null
        return when (val result = commands.unbindSurface(handle)) {
            is MpvEngineResult.Success -> {
                activeSurfaceHandle = null
                emit(PlayerEvent.SurfaceChanged(null))
                null
            }
            is MpvEngineResult.Failure -> errorMapper.map(result.failure)
        }
    }

    private suspend fun ensureInitialized(): PlayerError? {
        if (initialized) return null
        return when (val result = commands.initialize()) {
            is MpvEngineResult.Success -> {
                initialized = true
                null
            }
            is MpvEngineResult.Failure -> errorMapper.map(result.failure)
        }
    }

    private suspend fun runPlaybackCommand(nextState: PlayerState, block: suspend () -> MpvEngineResult<Unit>): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        return when (val result = block()) {
            is MpvEngineResult.Success -> {
                transitionTo(nextState)
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    private suspend fun runUnitCommand(block: suspend () -> MpvEngineResult<Unit>): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        return when (val result = block()) {
            is MpvEngineResult.Success -> PlayerResult.Success(Unit)
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    private suspend fun fail(error: PlayerError): PlayerResult.Failure {
        transitionTo(PlayerState.Error)
        emit(PlayerEvent.ErrorOccurred(error))
        return PlayerResult.Failure(error)
    }

    private suspend fun transitionTo(next: PlayerState) {
        val previous = _state.value
        _state.value = next
        emit(PlayerEvent.StateChanged(previous, next))
    }

    private suspend fun emit(event: PlayerEvent) {
        localEvents.emit(event)
    }

    private fun applyObservedEvent(event: PlayerEvent) {
        when (event) {
            is PlayerEvent.StateChanged -> _state.value = event.to
            PlayerEvent.PlaybackCompleted -> _state.value = PlayerState.Completed
            is PlayerEvent.ErrorOccurred -> _state.value = PlayerState.Error
            is PlayerEvent.PositionChanged,
            is PlayerEvent.BufferingChanged,
            is PlayerEvent.TracksChanged,
            is PlayerEvent.SourceChanged,
            is PlayerEvent.SeekCompleted,
            is PlayerEvent.PauseCheckpoint,
            is PlayerEvent.SurfaceChanged,
            is PlayerEvent.SpeedChanged,
            PlayerEvent.FirstFrameRendered,
            -> Unit
        }
    }

    private fun isReleased(): Boolean = _state.value == PlayerState.Released

    private fun <T> invalidReleased(): PlayerResult<T> = PlayerResult.Failure(
        PlayerError.InvalidState("Cannot use mpv player after release"),
    )
}

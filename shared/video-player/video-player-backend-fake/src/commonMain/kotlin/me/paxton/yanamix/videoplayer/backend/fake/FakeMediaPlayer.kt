package me.paxton.yanamix.videoplayer.backend.fake

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

class FakeMediaPlayer(
    private val duration: Duration = 10.minutes,
    override val capabilities: PlayerCapabilities = PlayerCapabilities(
        supportsSeek = true,
        supportsMultipleAudioTracks = true,
        supportsMultipleSubtitleTracks = true,
        supportsVideoTrackSelection = true,
        supportsSourceSelection = true,
        supportsPlaybackSpeedChange = true,
        supportsSurfaceBinding = true,
    ),
) : MediaPlayer {

    private val _state = MutableStateFlow(PlayerState.Idle)
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<PlayerEvent>(replay = 32)
    override val events: Flow<PlayerEvent> = _events.asSharedFlow()

    private val scope = CoroutineScope(SupervisorJob())

    private var currentMedia: PlayerMedia? = null
    private var currentPosition: Duration = Duration.ZERO
    private var playbackSpeed: PlaybackSpeed = PlaybackSpeed.Normal
    private var positionJob: Job? = null
    private var selectedTracks = SelectedTrackState(
        audioTrackId = "a1",
    )

    private var errorOnNextLoad: PlayerError? = null

    private val fakeTracks = PlayerTracks(
        video = listOf(
            PlayerVideoTrack("v1", "h264", language = null, 1920, 1080, 5_000_000, "1080p"),
            PlayerVideoTrack("v2", "h264", language = null, 1280, 720, 2_500_000, "720p"),
            PlayerVideoTrack("v3", "h264", language = null, 640, 480, 1_000_000, "480p"),
        ),
        audio = listOf(
            PlayerAudioTrack("a1", "aac", "eng", "English", isDefault = true),
            PlayerAudioTrack("a2", "aac", "jpn", "Japanese"),
            PlayerAudioTrack("a3", "aac", "zho", "Chinese"),
        ),
        subtitles = listOf(
            PlayerSubtitleTrack("s1", "srt", "eng", "English"),
            PlayerSubtitleTrack("s2", "srt", "zho", "Chinese"),
        ),
    )

    fun triggerErrorOnNextLoad(error: PlayerError) {
        errorOnNextLoad = error
    }

    fun triggerFatalError(error: PlayerError) {
        val from = _state.value
        _state.value = PlayerState.Error
        emitEvent(PlayerEvent.StateChanged(from, PlayerState.Error))
        emitEvent(PlayerEvent.ErrorOccurred(error))
        positionJob?.cancel()
        positionJob = null
    }

    override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> {
        if (_state.value == PlayerState.Released) {
            return PlayerResult.Failure(
                PlayerError.InvalidState("Cannot load: player is released")
            )
        }

        errorOnNextLoad?.let { error ->
            errorOnNextLoad = null
            val from = _state.value
            _state.value = PlayerState.Error
            emitEvent(PlayerEvent.StateChanged(from, PlayerState.Error))
            emitEvent(PlayerEvent.ErrorOccurred(error))
            return PlayerResult.Failure(error)
        }

        currentMedia = media
        currentPosition = startPosition?.position ?: Duration.ZERO

        val from = _state.value
        _state.value = PlayerState.Ready
        emitEvent(PlayerEvent.StateChanged(from, PlayerState.Ready))

        val tracks = if (media.tracks.audio.isNotEmpty() || media.tracks.subtitles.isNotEmpty()) {
            media.tracks
        } else {
            fakeTracks
        }
        val sourceSelection = media.sources.firstOrNull()?.selectedTracks
        selectedTracks = if (tracks == fakeTracks && sourceSelection?.audioTrackId == null) {
            (sourceSelection ?: SelectedTrackState()).copy(audioTrackId = tracks.audio.firstOrNull { it.isDefault }?.id)
        } else {
            sourceSelection ?: SelectedTrackState()
        }
        emitEvent(PlayerEvent.TracksChanged(tracks, selectedTracks, origin = TrackChangeOrigin.System))
        emitEvent(PlayerEvent.FirstFrameRendered)

        return PlayerResult.Success(Unit)
    }

    override suspend fun play(): PlayerResult<Unit> {
        when (_state.value) {
            PlayerState.Ready, PlayerState.Paused, PlayerState.Completed -> {
                val from = _state.value
                _state.value = PlayerState.Playing
                emitEvent(PlayerEvent.StateChanged(from, PlayerState.Playing))
                startPositionAdvancement()
                return PlayerResult.Success(Unit)
            }
            else -> return PlayerResult.Failure(
                PlayerError.InvalidState("Cannot play in state ${_state.value}")
            )
        }
    }

    override suspend fun pause(): PlayerResult<Unit> {
        if (_state.value != PlayerState.Playing) {
            return PlayerResult.Failure(
                PlayerError.InvalidState("Cannot pause in state ${_state.value}")
            )
        }
        val from = _state.value
        _state.value = PlayerState.Paused
        emitEvent(PlayerEvent.StateChanged(from, PlayerState.Paused))
        stopPositionAdvancement()
        return PlayerResult.Success(Unit)
    }

    override suspend fun stop(): PlayerResult<Unit> {
        if (_state.value == PlayerState.Idle || _state.value == PlayerState.Released) {
            return PlayerResult.Failure(
                PlayerError.InvalidState("Cannot stop in state ${_state.value}")
            )
        }
        val from = _state.value
        _state.value = PlayerState.Stopped
        emitEvent(PlayerEvent.StateChanged(from, PlayerState.Stopped))
        stopPositionAdvancement()
        currentPosition = Duration.ZERO
        return PlayerResult.Success(Unit)
    }

    override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> {
        if (_state.value == PlayerState.Idle || _state.value == PlayerState.Released) {
            return PlayerResult.Failure(
                PlayerError.InvalidState("Cannot seek in state ${_state.value}")
            )
        }
        currentPosition = position.position.coerceIn(Duration.ZERO, duration)
        emitEvent(PlayerEvent.PositionChanged(PlayerPosition(currentPosition, duration)))
        return PlayerResult.Success(Unit)
    }

    override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> {
        selectedTracks = selectedTracks.copy(audioTrackId = trackId)
        emitTracksChanged(TrackChangeOrigin.User)
        return PlayerResult.Success(Unit)
    }

    override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> {
        selectedTracks = selectedTracks.copy(subtitleTrackId = trackId)
        emitTracksChanged(TrackChangeOrigin.User)
        return PlayerResult.Success(Unit)
    }

    override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> {
        selectedTracks = selectedTracks.copy(videoTrackId = trackId)
        emitTracksChanged(TrackChangeOrigin.User)
        return PlayerResult.Success(Unit)
    }

    override suspend fun selectSource(sourceId: String): PlayerResult<Unit> {
        selectedTracks = selectedTracks.copy(sourceId = sourceId)
        emitEvent(PlayerEvent.SourceChanged(sourceId))
        emitTracksChanged(TrackChangeOrigin.System)
        return PlayerResult.Success(Unit)
    }

    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> {
        playbackSpeed = speed
        return PlayerResult.Success(Unit)
    }

    override suspend fun toggleStatsOverlay(): PlayerResult<Unit> = PlayerResult.Success(Unit)

    override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> {
        val handle = PlayerSurfaceHandle("fake-surface-${request.hashCode()}")
        emitEvent(PlayerEvent.SurfaceChanged(handle))
        return PlayerResult.Success(handle)
    }

    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> {
        emitEvent(PlayerEvent.SurfaceChanged(null))
        return PlayerResult.Success(Unit)
    }

    override suspend fun release(): PlayerResult<Unit> {
        val from = _state.value
        _state.value = PlayerState.Released
        emitEvent(PlayerEvent.StateChanged(from, PlayerState.Released))
        stopPositionAdvancement()
        scope.cancel()
        currentMedia = null
        return PlayerResult.Success(Unit)
    }

    private fun startPositionAdvancement() {
        positionJob?.cancel()
        positionJob = scope.launch {
            while (currentPosition < duration) {
                delay(250)
                currentPosition = (currentPosition + 250.milliseconds * playbackSpeed.rate.toDouble())
                    .coerceAtMost(duration)
                emitEvent(PlayerEvent.PositionChanged(PlayerPosition(currentPosition, duration)))
            }
            if (currentPosition >= duration) {
                val from = _state.value
                _state.value = PlayerState.Completed
                emitEvent(PlayerEvent.StateChanged(from, PlayerState.Completed))
                emitEvent(PlayerEvent.PlaybackCompleted)
            }
        }
    }

    private fun stopPositionAdvancement() {
        positionJob?.cancel()
        positionJob = null
    }

    private fun emitTracksChanged(origin: TrackChangeOrigin) {
        val tracks = if (currentMedia?.tracks?.audio?.isNotEmpty() == true) {
            currentMedia!!.tracks
        } else {
            fakeTracks
        }
        emitEvent(PlayerEvent.TracksChanged(tracks, selectedTracks, origin = origin))
    }

    private fun emitEvent(event: PlayerEvent) {
        _events.tryEmit(event)
    }
}

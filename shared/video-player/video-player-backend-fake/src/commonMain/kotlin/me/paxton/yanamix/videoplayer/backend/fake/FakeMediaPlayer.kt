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
    private var loadSessionEpoch: Long = 0L
    override val currentSessionEpoch: Long?
        get() = loadSessionEpoch.takeIf { it > 0L }
    private var currentPosition: Duration = Duration.ZERO
    // 播放意图：play() 置 true、pause() 置 false、stop() **不清**（唯一调用方是换集流程 stop→load 下一集）。
    // 与真实后端 DesktopMediampMediaPlayer.desiredPlaying 同义：load 后按该意图落到 Playing/Ready。
    private var desiredPlaying = false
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
        val epoch = currentSessionEpoch
        val from = _state.value
        _state.value = PlayerState.Error
        emitEvent(PlayerEvent.StateChanged(from, PlayerState.Error, sessionEpoch = epoch))
        emitEvent(PlayerEvent.ErrorOccurred(error, sessionEpoch = epoch))
        positionJob?.cancel()
        positionJob = null
    }

    /**
     * 测试钩子：确定地模拟一次「自然播完」（`StateChanged → Completed` + `PlaybackCompleted`），
     * 不必等 [startPositionAdvancement] 的位置推进循环跑到片尾（那会引入计时依赖）。与既有
     * [triggerFatalError] / [triggerErrorOnNextLoad] 同风格。真实后端在引擎报 `MediaEnded` 时发出这一对事件。
     */
    fun completePlayback() {
        val epoch = currentSessionEpoch
        val from = _state.value
        _state.value = PlayerState.Completed
        emitEvent(PlayerEvent.StateChanged(from, PlayerState.Completed, sessionEpoch = epoch))
        emitEvent(PlayerEvent.PlaybackCompleted(sessionEpoch = epoch))
    }

    override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> {
        if (_state.value == PlayerState.Released) {
            return PlayerResult.Failure(
                PlayerError.InvalidState("Cannot load: player is released")
            )
        }

        val epoch = ++loadSessionEpoch

        errorOnNextLoad?.let { error ->
            errorOnNextLoad = null
            val from = _state.value
            _state.value = PlayerState.Error
            emitEvent(PlayerEvent.StateChanged(from, PlayerState.Error, sessionEpoch = epoch))
            emitEvent(PlayerEvent.ErrorOccurred(error, sessionEpoch = epoch))
            return PlayerResult.Failure(error)
        }

        currentMedia = media
        currentPosition = startPosition?.position ?: Duration.ZERO

        val from = _state.value
        // 装载后的落点遵循播放意图（与真实后端 DesktopMediampMediaPlayer.load 的
        // `transitionTo(if (desiredPlaying) Playing else Ready)` 一致）：换集流程 stop→load **不清**播放意图，
        // 故下一集会直接进入 Playing，而不是停在 Ready 等一个换集时不会再来的外部 play()。
        val loadedState = if (desiredPlaying) PlayerState.Playing else PlayerState.Ready
        _state.value = loadedState
        emitEvent(PlayerEvent.StateChanged(from, loadedState, sessionEpoch = epoch))
        if (desiredPlaying) startPositionAdvancement(epoch)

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
        emitEvent(PlayerEvent.TracksChanged(tracks, selectedTracks, origin = TrackChangeOrigin.System, sessionEpoch = epoch))
        emitEvent(PlayerEvent.FirstFrameRendered(sessionEpoch = epoch))

        return PlayerResult.Success(Unit)
    }

    override suspend fun play(): PlayerResult<Unit> {
        when (_state.value) {
            PlayerState.Ready, PlayerState.Paused, PlayerState.Completed -> {
                desiredPlaying = true
                val epoch = currentSessionEpoch
                val from = _state.value
                _state.value = PlayerState.Playing
                emitEvent(PlayerEvent.StateChanged(from, PlayerState.Playing, sessionEpoch = epoch))
                startPositionAdvancement(epoch)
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
        desiredPlaying = false
        _state.value = PlayerState.Paused
        emitEvent(PlayerEvent.StateChanged(from, PlayerState.Paused, sessionEpoch = currentSessionEpoch))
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
        emitEvent(PlayerEvent.StateChanged(from, PlayerState.Stopped, sessionEpoch = currentSessionEpoch))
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
        emitEvent(PlayerEvent.PositionChanged(PlayerPosition(currentPosition, duration), sessionEpoch = currentSessionEpoch))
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
        emitEvent(PlayerEvent.SourceChanged(sourceId, sessionEpoch = currentSessionEpoch))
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

    private fun startPositionAdvancement(epoch: Long?) {
        positionJob?.cancel()
        positionJob = scope.launch {
            while (currentPosition < duration) {
                delay(250)
                currentPosition = (currentPosition + 250.milliseconds * playbackSpeed.rate.toDouble())
                    .coerceAtMost(duration)
                emitEvent(PlayerEvent.PositionChanged(PlayerPosition(currentPosition, duration), sessionEpoch = epoch))
            }
            if (currentPosition >= duration) {
                val from = _state.value
                _state.value = PlayerState.Completed
                emitEvent(PlayerEvent.StateChanged(from, PlayerState.Completed, sessionEpoch = epoch))
                emitEvent(PlayerEvent.PlaybackCompleted(sessionEpoch = epoch))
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
        emitEvent(PlayerEvent.TracksChanged(tracks, selectedTracks, origin = origin, sessionEpoch = currentSessionEpoch))
    }

    private fun emitEvent(event: PlayerEvent) {
        _events.tryEmit(event)
    }
}

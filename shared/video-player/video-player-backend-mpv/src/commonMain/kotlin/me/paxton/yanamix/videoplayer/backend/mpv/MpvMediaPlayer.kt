package me.paxton.yanamix.videoplayer.backend.mpv

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.merge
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
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed

internal class MpvMediaPlayer(
    private val engine: MpvEngine,
    override val capabilities: PlayerCapabilities,
    private val errorMapper: MpvErrorMapper = MpvErrorMapper(),
) : MediaPlayer {
    private val commands = MpvCommandAdapter(engine)
    private val mediaLoader = MpvMediaLoader(commands)
    private val eventAdapter = MpvEventAdapter(engine)
    private val _state = MutableStateFlow(PlayerState.Idle)
    private val localEvents = MutableSharedFlow<PlayerEvent>(replay = 32)
    private var initialized = false
    private var activeSurfaceHandle: PlayerSurfaceHandle? = null

    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    override val events: Flow<PlayerEvent> = merge(localEvents.asSharedFlow(), eventAdapter.events)

    override suspend fun load(media: PlayerMedia): PlayerResult<Unit> {
        if (isReleased()) return invalidReleased()
        transitionTo(PlayerState.Loading)
        val initializationError = ensureInitialized()
        if (initializationError != null) return fail(initializationError)
        return when (val result = mediaLoader.load(media)) {
            is MpvEngineResult.Success -> {
                transitionTo(PlayerState.Ready)
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    override suspend fun play(): PlayerResult<Unit> = runPlaybackCommand(PlayerState.Playing) { commands.play() }
    override suspend fun pause(): PlayerResult<Unit> = runPlaybackCommand(PlayerState.Paused) { commands.pause() }
    override suspend fun stop(): PlayerResult<Unit> = runPlaybackCommand(PlayerState.Stopped) { commands.stop() }

    override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> = runUnitCommand { commands.seek(position) }
    override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> =
        runUnitCommand { commands.selectAudioTrack(trackId) }
    override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> =
        runUnitCommand { commands.selectSubtitleTrack(trackId) }
    override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> =
        runUnitCommand { commands.selectVideoTrack(trackId) }
    override suspend fun selectSource(sourceId: String): PlayerResult<Unit> =
        runUnitCommand { commands.selectSource(sourceId) }
    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> =
        runUnitCommand { commands.setPlaybackSpeed(speed) }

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

    private fun isReleased(): Boolean = _state.value == PlayerState.Released

    private fun <T> invalidReleased(): PlayerResult<T> = PlayerResult.Failure(
        PlayerError.InvalidState("Cannot use mpv player after release"),
    )
}

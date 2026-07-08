package me.paxton.yanamix.videoplayer.backend.mpv

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

internal interface MpvEngine {
    val events: Flow<MpvEngineEvent>

    suspend fun initialize(): MpvEngineResult<Unit>
    suspend fun load(request: MpvLoadRequest): MpvEngineResult<Unit>
    suspend fun play(): MpvEngineResult<Unit>
    suspend fun pause(): MpvEngineResult<Unit>
    suspend fun stop(): MpvEngineResult<Unit>
    suspend fun seek(request: MpvSeekRequest): MpvEngineResult<Unit>
    suspend fun selectAudioTrack(selection: MpvTrackSelection): MpvEngineResult<Unit>
    suspend fun selectSubtitleTrack(selection: MpvSubtitleSelection): MpvEngineResult<Unit>
    suspend fun selectVideoTrack(selection: MpvTrackSelection): MpvEngineResult<Unit>
    suspend fun selectSource(selection: MpvSourceSelection): MpvEngineResult<Unit>
    suspend fun setPlaybackSpeed(speed: PlaybackSpeed): MpvEngineResult<Unit>
    suspend fun toggleStatsOverlay(): MpvEngineResult<Unit>
    suspend fun bindSurface(request: PlayerSurfaceRequest): MpvEngineResult<PlayerSurfaceHandle>
    suspend fun unbindSurface(handle: PlayerSurfaceHandle): MpvEngineResult<Unit>
    suspend fun release(): MpvEngineResult<Unit>
}

internal sealed interface MpvEngineResult<out T> {
    data class Success<T>(val value: T) : MpvEngineResult<T>
    data class Failure(val failure: MpvEngineFailure) : MpvEngineResult<Nothing>
}

internal data class MpvEngineFailure(
    val operation: MpvEngineOperation,
    val message: String,
    val cause: String? = null,
)

internal enum class MpvEngineOperation {
    Initialize,
    Load,
    Play,
    Pause,
    Stop,
    Seek,
    SelectAudioTrack,
    SelectSubtitleTrack,
    SelectVideoTrack,
    SelectSource,
    SetPlaybackSpeed,
    ToggleStatsOverlay,
    BindSurface,
    UnbindSurface,
    Release,
}

internal sealed interface MpvEngineEvent {
    data class State(
        val state: PlayerState,
    ) : MpvEngineEvent

    data class Position(
        val position: PlayerPosition,
    ) : MpvEngineEvent

    data class Buffering(
        val buffering: PlayerBufferingState,
    ) : MpvEngineEvent

    data class Tracks(
        val tracks: PlayerTracks,
        val selected: SelectedTrackState,
    ) : MpvEngineEvent

    data class Source(
        val sourceId: String,
    ) : MpvEngineEvent

    data class Speed(
        val speed: PlaybackSpeed,
    ) : MpvEngineEvent

    data class SeekCompleted(
        val position: PlayerPosition,
    ) : MpvEngineEvent

    data class EndFile(
        val reason: MpvEndFileReason,
        val position: PlayerPosition? = null,
        val failure: MpvEngineFailure? = null,
    ) : MpvEngineEvent

    data class Error(
        val failure: MpvEngineFailure,
    ) : MpvEngineEvent

    data class Player(val event: me.paxton.yanamix.videoplayer.api.PlayerEvent) : MpvEngineEvent
}

internal enum class MpvEndFileReason {
    Completed,
    Stopped,
    Error,
}

internal class UnavailableMpvEngine(
    private val runtimeProfile: MpvRuntimeProfile,
    private val reason: String,
) : MpvEngine {
    override val events: Flow<MpvEngineEvent> = emptyFlow()

    override suspend fun initialize(): MpvEngineResult<Unit> = unavailable(MpvEngineOperation.Initialize)
    override suspend fun load(request: MpvLoadRequest): MpvEngineResult<Unit> = unavailable(MpvEngineOperation.Load)
    override suspend fun play(): MpvEngineResult<Unit> = unavailable(MpvEngineOperation.Play)
    override suspend fun pause(): MpvEngineResult<Unit> = unavailable(MpvEngineOperation.Pause)
    override suspend fun stop(): MpvEngineResult<Unit> = unavailable(MpvEngineOperation.Stop)
    override suspend fun seek(request: MpvSeekRequest): MpvEngineResult<Unit> = unavailable(MpvEngineOperation.Seek)
    override suspend fun selectAudioTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> =
        unavailable(MpvEngineOperation.SelectAudioTrack)
    override suspend fun selectSubtitleTrack(selection: MpvSubtitleSelection): MpvEngineResult<Unit> =
        unavailable(MpvEngineOperation.SelectSubtitleTrack)
    override suspend fun selectVideoTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> =
        unavailable(MpvEngineOperation.SelectVideoTrack)
    override suspend fun selectSource(selection: MpvSourceSelection): MpvEngineResult<Unit> =
        unavailable(MpvEngineOperation.SelectSource)
    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): MpvEngineResult<Unit> =
        unavailable(MpvEngineOperation.SetPlaybackSpeed)
    override suspend fun toggleStatsOverlay(): MpvEngineResult<Unit> =
        unavailable(MpvEngineOperation.ToggleStatsOverlay)
    override suspend fun bindSurface(request: PlayerSurfaceRequest): MpvEngineResult<PlayerSurfaceHandle> =
        unavailable(MpvEngineOperation.BindSurface)
    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): MpvEngineResult<Unit> =
        unavailable(MpvEngineOperation.UnbindSurface)
    override suspend fun release(): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)

    private fun <T> unavailable(operation: MpvEngineOperation): MpvEngineResult<T> = MpvEngineResult.Failure(
        MpvEngineFailure(
            operation = operation,
            message = "mpv native runtime is not available for ${runtimeProfile.platform}. $reason",
        ),
    )
}

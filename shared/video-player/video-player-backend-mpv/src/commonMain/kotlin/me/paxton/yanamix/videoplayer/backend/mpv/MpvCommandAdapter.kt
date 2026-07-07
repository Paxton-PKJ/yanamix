package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed

internal class MpvCommandAdapter(
    private val engine: MpvEngine,
) {
    suspend fun initialize(): MpvEngineResult<Unit> = engine.initialize()
    suspend fun load(request: MpvLoadRequest): MpvEngineResult<Unit> = engine.load(request)
    suspend fun play(): MpvEngineResult<Unit> = engine.play()
    suspend fun pause(): MpvEngineResult<Unit> = engine.pause()
    suspend fun stop(): MpvEngineResult<Unit> = engine.stop()
    suspend fun seek(request: MpvSeekRequest): MpvEngineResult<Unit> = engine.seek(request)
    suspend fun selectAudioTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> =
        engine.selectAudioTrack(selection)
    suspend fun selectSubtitleTrack(selection: MpvSubtitleSelection): MpvEngineResult<Unit> =
        engine.selectSubtitleTrack(selection)
    suspend fun selectVideoTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> =
        engine.selectVideoTrack(selection)
    suspend fun selectSource(selection: MpvSourceSelection): MpvEngineResult<Unit> = engine.selectSource(selection)
    suspend fun setPlaybackSpeed(speed: PlaybackSpeed): MpvEngineResult<Unit> = engine.setPlaybackSpeed(speed)
    suspend fun toggleStatsOverlay(): MpvEngineResult<Unit> = engine.toggleStatsOverlay()
    suspend fun bindSurface(request: PlayerSurfaceRequest): MpvEngineResult<PlayerSurfaceHandle> =
        engine.bindSurface(request)
    suspend fun unbindSurface(handle: PlayerSurfaceHandle): MpvEngineResult<Unit> = engine.unbindSurface(handle)
    suspend fun release(): MpvEngineResult<Unit> = engine.release()
}

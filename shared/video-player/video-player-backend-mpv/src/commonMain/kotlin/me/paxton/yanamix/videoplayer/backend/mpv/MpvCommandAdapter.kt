package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed

internal class MpvCommandAdapter(
    private val engine: MpvEngine,
) {
    suspend fun initialize(): MpvEngineResult<Unit> = engine.initialize()
    suspend fun load(media: PlayerMedia): MpvEngineResult<Unit> = engine.load(media)
    suspend fun play(): MpvEngineResult<Unit> = engine.play()
    suspend fun pause(): MpvEngineResult<Unit> = engine.pause()
    suspend fun stop(): MpvEngineResult<Unit> = engine.stop()
    suspend fun seek(position: PlayerPosition): MpvEngineResult<Unit> = engine.seek(position)
    suspend fun selectAudioTrack(trackId: String): MpvEngineResult<Unit> = engine.selectAudioTrack(trackId)
    suspend fun selectSubtitleTrack(trackId: String?): MpvEngineResult<Unit> = engine.selectSubtitleTrack(trackId)
    suspend fun selectVideoTrack(trackId: String): MpvEngineResult<Unit> = engine.selectVideoTrack(trackId)
    suspend fun selectSource(sourceId: String): MpvEngineResult<Unit> = engine.selectSource(sourceId)
    suspend fun setPlaybackSpeed(speed: PlaybackSpeed): MpvEngineResult<Unit> = engine.setPlaybackSpeed(speed)
    suspend fun bindSurface(request: PlayerSurfaceRequest): MpvEngineResult<PlayerSurfaceHandle> =
        engine.bindSurface(request)
    suspend fun unbindSurface(handle: PlayerSurfaceHandle): MpvEngineResult<Unit> = engine.unbindSurface(handle)
    suspend fun release(): MpvEngineResult<Unit> = engine.release()
}

package me.paxton.yanamix.videoplayer.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface MediaPlayer {
    val state: StateFlow<PlayerState>
    val events: Flow<PlayerEvent>
    val capabilities: PlayerCapabilities

    suspend fun load(media: PlayerMedia): PlayerResult<Unit>
    suspend fun play(): PlayerResult<Unit>
    suspend fun pause(): PlayerResult<Unit>
    suspend fun stop(): PlayerResult<Unit>
    suspend fun seek(position: PlayerPosition): PlayerResult<Unit>
    suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit>
    suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit>
    suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit>
    suspend fun selectSource(sourceId: String): PlayerResult<Unit>
    suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit>
    suspend fun toggleStatsOverlay(): PlayerResult<Unit>
    suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle>
    suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit>
    suspend fun release(): PlayerResult<Unit>
}

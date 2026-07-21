package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed

/**
 * MediaMP 后端在未提供平台实现的目标上的占位工厂：capabilities 全关，任何播放操作显式失败。
 * 与 backend-mpv 的 `UnavailableMpvEngine` 同口径——不伪造成功、错误信息指明平台缺失原因。
 */
internal class UnavailableMediampMediaPlayerFactory(
    private val reason: String,
) : MediaPlayerFactory {
    override val capabilities: PlayerCapabilities = PlayerCapabilities(
        supportsSeek = false,
        supportsSurfaceBinding = false,
    )

    override suspend fun createPlayer(): MediaPlayer = UnavailableMediampMediaPlayer(capabilities, reason)
}

private class UnavailableMediampMediaPlayer(
    override val capabilities: PlayerCapabilities,
    private val reason: String,
) : MediaPlayer {
    private val _state = MutableStateFlow(PlayerState.Idle)
    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    override val events: Flow<PlayerEvent> = emptyFlow()

    override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> = unavailable()
    override suspend fun play(): PlayerResult<Unit> = unavailable()
    override suspend fun pause(): PlayerResult<Unit> = unavailable()
    override suspend fun stop(): PlayerResult<Unit> = unavailable()
    override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> = unavailable()
    override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> = unavailable()
    override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> = unavailable()
    override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> = unavailable()
    override suspend fun selectSource(sourceId: String): PlayerResult<Unit> = unavailable()
    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> = unavailable()
    override suspend fun toggleStatsOverlay(): PlayerResult<Unit> = unavailable()
    override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> = unavailable()
    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> = unavailable()

    override suspend fun release(): PlayerResult<Unit> {
        _state.value = PlayerState.Released
        return PlayerResult.Success(Unit)
    }

    private fun <T> unavailable(): PlayerResult<T> = PlayerResult.Failure(
        PlayerError.UnsupportedOperation("MediaMP backend is not available on this platform. $reason"),
    )
}

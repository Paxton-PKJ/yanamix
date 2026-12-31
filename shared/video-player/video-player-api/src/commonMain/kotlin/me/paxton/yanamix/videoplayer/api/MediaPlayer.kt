package me.paxton.yanamix.videoplayer.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface MediaPlayer {
    val state: StateFlow<PlayerState>
    val events: Flow<PlayerEvent>
    val capabilities: PlayerCapabilities

    /**
     * Monotonic load/session epoch assigned by the backend for the currently active [load] session.
     *
     * Backends that tag session-scoped [PlayerEvent]s (such as [PlayerEvent.ErrorOccurred] and
     * [PlayerEvent.StateChanged]) expose the active session's epoch here so consumers (e.g.
     * `PlayerRoute`, `VideoPlayerUi`) can match buffered or delayed events against the exact
     * producing session without guessing from [state] or timing. Returns `null` for backends that
     * do not yet stamp session epochs.
     */
    val currentSessionEpoch: Long?
        get() = null

    // startPosition resumes decoding at that offset with no post-load seek flash (folded into the
    // backend's start option). Null starts from the beginning.
    suspend fun load(media: PlayerMedia, startPosition: PlayerPosition? = null): PlayerResult<Unit>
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

interface VideoEnhancementSupport {
    val videoEnhancementMode: VideoEnhancementMode
    fun setVideoEnhancementViewport(width: Int, height: Int)
    fun setVideoEnhancementVideoSize(width: Int?, height: Int?)
    fun setVideoEnhancementMode(mode: VideoEnhancementMode)
}

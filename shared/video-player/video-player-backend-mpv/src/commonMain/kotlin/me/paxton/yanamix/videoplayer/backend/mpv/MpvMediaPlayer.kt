package me.paxton.yanamix.videoplayer.backend.mpv

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

/**
 * mpv 公共层播放器（Android 与经典 Windows `--wid` 两条路径共用）。
 *
 * ## 事件模型（docs/architecture/player-backends.md「mpv 公共层事件模型」）
 * - 引擎事件只有**一个**收集点：构造时在 [eventScope]（[eventDispatcher]，默认 Default）上订阅 [MpvEngine.events]，
 *   经 [MpvEventAdapter.map] 映射一次、在 [stateMutex] 下写一次 [_state]，再发进唯一的 [eventSink]。宿主有多个
 *   收集者（route 桥 / VideoPlayerUi / 弹幕），它们只读 [eventSink]，不再各自映射、各自写状态。
 * - [eventSink] 的 replay 只是历史通知，晚订阅者拿到旧 StateChanged 不会改写状态。
 * - 公共命令经 [commandMutex] 串行：load 清空并重建 [currentLoadRequest] 的挂起窗口内，seek/选轨等命令排队，
 *   不会读到半装载状态。
 *
 * ## 动作失败语义
 * 选轨、外挂字幕、统计层、倍速、seek 及其前置校验失败只返回 [PlayerResult.Failure]（[actionFailure]），不切
 * [PlayerState.Error]；装载、换源、播放控制、surface 与释放失败仍走 [fail]。
 */
internal class MpvMediaPlayer(
    private val engine: MpvEngine,
    override val capabilities: PlayerCapabilities,
    private val errorMapper: MpvErrorMapper = MpvErrorMapper(),
    // 引擎事件的解释离开 native/渲染回调线程，保持原 adapter `flowOn(Dispatchers.Default)` 的线程边界。
    eventDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : MediaPlayer {
    private val commands = MpvCommandAdapter(engine)
    private val mediaLoader = MpvMediaLoader(commands)
    private val eventAdapter = MpvEventAdapter(errorMapper)
    private val _state = MutableStateFlow(PlayerState.Idle)

    /**
     * replay=32 与原 localEvents 一致，保证 load 早期事件不因收集者晚挂而丢失。
     *
     * **发射不挂起**（[publish] 用 tryEmit）：命令持 [commandMutex] 时会发事件，而 UI 收集者在收集回调里会调用
     * play()（SurfaceChanged 自动起播）去等同一把锁；若发射因慢收集者挂起，「命令等收集者 / 收集者等命令」即成环。
     * extraBufferCapacity 取 SharedFlow 允许的最大值不是新增上限：它表达「不因慢收集者丢事件，也不阻塞发送方」，
     * 缓冲随最慢收集者消费释放（与原冷流各自背压上游的语义不同，后者会把 route 桥的网络上报延迟传回 native 事件循环）。
     */
    private val eventSink = MutableSharedFlow<PlayerEvent>(
        replay = 32,
        extraBufferCapacity = Int.MAX_VALUE - 32,
    )

    /** 公共命令互斥：同一时刻只有一个命令读写装载/选轨/surface 字段。 */
    private val commandMutex = Mutex()

    /**
     * 状态写入 + 事件发射的原子区：命令路径（持 [commandMutex]）与引擎收集协程（不持）都只在这里改 [_state]，
     * 保证 `StateChanged.from` 等于实际发布前的状态、事件顺序等于写入顺序。锁序只有 `commandMutex → stateMutex`；
     * 锁内不挂起（[publish] 不挂起）。
     */
    private val stateMutex = Mutex()

    private val eventScope = CoroutineScope(SupervisorJob() + eventDispatcher)

    private var initialized = false
    private var activeSurfaceHandle: PlayerSurfaceHandle? = null
    private var currentMedia: PlayerMedia? = null
    private var currentLoadRequest: MpvLoadRequest? = null
    private var selectedTracks: SelectedTrackState = SelectedTrackState()

    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    override val events: Flow<PlayerEvent> = eventSink.asSharedFlow()

    init {
        eventScope.launch {
            engine.events.collect { event -> publishEngineEvent(event) }
        }
    }

    override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> =
        commandMutex.withLock {
            if (isReleased()) return@withLock invalidReleased()
            currentMedia = null
            currentLoadRequest = null
            selectedTracks = SelectedTrackState()
            transitionTo(PlayerState.Loading)
            val initializationError = ensureInitialized()
            if (initializationError != null) return@withLock fail(initializationError)
            when (val result = mediaLoader.load(media, startPosition)) {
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

    override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        if (!capabilities.supportsSeek) {
            return@withLock actionFailure(PlayerError.UnsupportedOperation("Seek is not supported by this mpv runtime."))
        }
        val loadRequest = currentLoadRequest ?: return@withLock actionFailure(
            PlayerError.InvalidState("Cannot seek before media is loaded."),
        )
        when (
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
            is MpvEngineResult.Failure -> actionFailure(errorMapper.map(result.failure))
        }
    }

    override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        if (!capabilities.supportsMultipleAudioTracks) {
            return@withLock actionFailure(
                PlayerError.UnsupportedOperation("Audio track selection is not supported by this mpv runtime."),
            )
        }
        val loadRequest = currentLoadRequest ?: return@withLock actionFailure(
            PlayerError.InvalidState("Cannot select an audio track before media is loaded."),
        )
        if (loadRequest.tracks.audio.none { it.id == trackId }) {
            return@withLock actionFailure(
                PlayerError.InvalidState("Audio track $trackId is not available in the current source."),
            )
        }
        when (val result = commands.selectAudioTrack(MpvTrackSelection(loadRequest.mpvAudioId(trackId)))) {
            is MpvEngineResult.Success -> {
                updateSelectedTracks(loadRequest.tracks, selectedTracks.copy(audioTrackId = trackId))
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> actionFailure(errorMapper.map(result.failure))
        }
    }

    override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        if (!capabilities.supportsMultipleSubtitleTracks && !capabilities.supportsExternalSubtitles) {
            return@withLock actionFailure(
                PlayerError.UnsupportedOperation("Subtitle selection is not supported by this mpv runtime."),
            )
        }
        val loadRequest = currentLoadRequest ?: return@withLock actionFailure(
            PlayerError.InvalidState("Cannot select a subtitle track before media is loaded."),
        )
        val externalSubtitle = if (trackId == null) {
            null
        } else {
            val subtitle = loadRequest.tracks.subtitles.firstOrNull { it.id == trackId }
                ?: return@withLock actionFailure(
                    PlayerError.InvalidState("Subtitle track $trackId is not available in the current source."),
                )
            if (subtitle.isExternal && !capabilities.supportsExternalSubtitles) {
                return@withLock actionFailure(
                    PlayerError.UnsupportedOperation("External subtitles are not supported by this mpv runtime."),
                )
            }
            loadRequest.externalSubtitles.firstOrNull { it.trackId == trackId }
        }
        // Embedded subtitles select by mpv ordinal; external ones go through sub-add (externalSubtitle
        // non-null, mpvId null). `mpvSubtitleId` returns null exactly for external ids, matching that.
        val mpvSubtitleId = trackId?.let { loadRequest.mpvSubtitleId(it) }
        when (
            val result = commands.selectSubtitleTrack(
                MpvSubtitleSelection(mpvSubtitleId, externalSubtitle),
            )
        ) {
            is MpvEngineResult.Success -> {
                updateSelectedTracks(loadRequest.tracks, selectedTracks.copy(subtitleTrackId = trackId))
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> actionFailure(errorMapper.map(result.failure))
        }
    }

    override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        if (!capabilities.supportsVideoTrackSelection) {
            return@withLock actionFailure(
                PlayerError.UnsupportedOperation("Video track selection is not supported by this mpv runtime."),
            )
        }
        val loadRequest = currentLoadRequest ?: return@withLock actionFailure(
            PlayerError.InvalidState("Cannot select a video track before media is loaded."),
        )
        if (loadRequest.tracks.video.none { it.id == trackId }) {
            return@withLock actionFailure(
                PlayerError.InvalidState("Video track $trackId is not available in the current source."),
            )
        }
        when (val result = commands.selectVideoTrack(MpvTrackSelection(loadRequest.mpvVideoId(trackId)))) {
            is MpvEngineResult.Success -> {
                updateSelectedTracks(loadRequest.tracks, selectedTracks.copy(videoTrackId = trackId))
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> actionFailure(errorMapper.map(result.failure))
        }
    }

    override suspend fun selectSource(sourceId: String): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        // 前置校验失败时尚未触碰当前媒体，属于动作级失败；换源请求一旦交给引擎即按装载失败处理（下方 fail）。
        if (!capabilities.supportsSourceSelection) {
            return@withLock actionFailure(
                PlayerError.UnsupportedOperation("Source selection is not supported by this mpv runtime."),
            )
        }
        val media = currentMedia ?: return@withLock actionFailure(
            PlayerError.InvalidState("Cannot select a source before media is loaded."),
        )
        if (media.sources.none { it.id == sourceId }) {
            return@withLock actionFailure(
                PlayerError.InvalidState("Source $sourceId is not available in the current media."),
            )
        }
        val loadRequest = when (val request = mediaLoader.buildLoadRequest(media, sourceId)) {
            is MpvEngineResult.Success -> request.value
            is MpvEngineResult.Failure -> return@withLock fail(errorMapper.map(request.failure))
        }
        when (val result = commands.selectSource(MpvSourceSelection(loadRequest))) {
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

    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        if (!capabilities.supportsPlaybackSpeedChange) {
            return@withLock actionFailure(
                PlayerError.UnsupportedOperation("Playback speed changes are not supported by this mpv runtime."),
            )
        }
        runActionCommand { commands.setPlaybackSpeed(speed) }
    }

    override suspend fun toggleStatsOverlay(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        if (!capabilities.supportsStatsOverlay) {
            return@withLock actionFailure(
                PlayerError.UnsupportedOperation("The stats overlay is not supported by this mpv runtime."),
            )
        }
        if (currentLoadRequest == null) {
            return@withLock actionFailure(
                PlayerError.InvalidState("Cannot toggle the stats overlay before media is loaded."),
            )
        }
        runActionCommand { commands.toggleStatsOverlay() }
    }

    override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> =
        commandMutex.withLock {
            if (isReleased()) return@withLock invalidReleased()
            val validationError = validateSurfaceRequest(request)
            if (validationError != null) return@withLock fail(validationError)
            val releaseError = unbindActiveSurface()
            if (releaseError != null) return@withLock fail(releaseError)
            when (val result = commands.bindSurface(request)) {
                is MpvEngineResult.Success -> {
                    activeSurfaceHandle = result.value
                    emit(PlayerEvent.SurfaceChanged(result.value))
                    PlayerResult.Success(result.value)
                }
                is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
            }
        }

    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        when (val result = commands.unbindSurface(handle)) {
            is MpvEngineResult.Success -> {
                if (activeSurfaceHandle == handle) {
                    activeSurfaceHandle = null
                    emit(PlayerEvent.SurfaceChanged(null))
                }
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    override suspend fun release(): PlayerResult<Unit> = commandMutex.withLock {
        val surfaceReleaseError = unbindActiveSurface()
        val result = when (val engineResult = commands.release()) {
            is MpvEngineResult.Success -> {
                activeSurfaceHandle = null
                transitionTo(PlayerState.Released)
                if (surfaceReleaseError != null) {
                    emit(PlayerEvent.ErrorOccurred(surfaceReleaseError))
                    PlayerResult.Failure(surfaceReleaseError)
                } else {
                    PlayerResult.Success(Unit)
                }
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(engineResult.failure))
        }
        // 引擎已释放（或释放失败、调用方不会再用本实例）：停掉唯一的引擎收集协程。此后引擎若仍发事件，
        // 无订阅者的 SharedFlow 直接丢弃，不阻塞 native 事件循环。
        eventScope.cancel()
        result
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

    private suspend fun runPlaybackCommand(
        nextState: PlayerState,
        block: suspend () -> MpvEngineResult<Unit>,
    ): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        when (val result = block()) {
            is MpvEngineResult.Success -> {
                transitionTo(nextState)
                PlayerResult.Success(Unit)
            }
            is MpvEngineResult.Failure -> fail(errorMapper.map(result.failure))
        }
    }

    /** 动作级命令：引擎拒绝只返回失败，不改公共状态。调用方持有 [commandMutex]。 */
    private suspend fun runActionCommand(block: suspend () -> MpvEngineResult<Unit>): PlayerResult<Unit> =
        when (val result = block()) {
            is MpvEngineResult.Success -> PlayerResult.Success(Unit)
            is MpvEngineResult.Failure -> actionFailure(errorMapper.map(result.failure))
        }

    /** 致命失败：公共状态切 Error 并发 ErrorOccurred。只用于装载、换源、播放控制、surface 与释放。 */
    private suspend fun fail(error: PlayerError): PlayerResult.Failure {
        stateMutex.withLock {
            setStateLocked(PlayerState.Error)
            publish(PlayerEvent.ErrorOccurred(error))
        }
        return PlayerResult.Failure(error)
    }

    /** 动作级失败：只返回结果，不改公共状态、不发事件（调用方据结果提示）。见类注释「动作失败语义」。 */
    private fun actionFailure(error: PlayerError): PlayerResult.Failure = PlayerResult.Failure(error)

    private suspend fun transitionTo(next: PlayerState) {
        stateMutex.withLock { setStateLocked(next) }
    }

    private suspend fun emit(event: PlayerEvent) {
        stateMutex.withLock { publish(event) }
    }

    /** 调用方持有 [stateMutex]。命令路径的显式转移保留「同态也发 StateChanged」的既有行为（UI 依赖每次 Loading）。 */
    private fun setStateLocked(next: PlayerState) {
        val previous = _state.value
        _state.value = next
        publish(PlayerEvent.StateChanged(previous, next))
    }

    /**
     * 引擎事件的唯一处理点：在 [stateMutex] 下按当前公共状态映射一次，并把映射出的状态写入 [_state]。
     * 释放后迟到的引擎事件（例如 shutdown 的 Stopped）不得改写 Released。
     */
    private suspend fun publishEngineEvent(event: MpvEngineEvent) {
        stateMutex.withLock {
            if (_state.value == PlayerState.Released) return@withLock
            for (mapped in eventAdapter.map(event, _state.value)) {
                when (mapped) {
                    is PlayerEvent.StateChanged -> _state.value = mapped.to
                    PlayerEvent.PlaybackCompleted -> _state.value = PlayerState.Completed
                    is PlayerEvent.ErrorOccurred -> _state.value = PlayerState.Error
                    else -> Unit
                }
                publish(mapped)
            }
        }
    }

    /** 调用方持有 [stateMutex]；不挂起（见 [eventSink]）。 */
    private fun publish(event: PlayerEvent) {
        check(eventSink.tryEmit(event)) { "mpv event sink rejected $event" }
    }

    private fun isReleased(): Boolean = _state.value == PlayerState.Released

    private fun <T> invalidReleased(): PlayerResult<T> = PlayerResult.Failure(
        PlayerError.InvalidState("Cannot use mpv player after release"),
    )
}

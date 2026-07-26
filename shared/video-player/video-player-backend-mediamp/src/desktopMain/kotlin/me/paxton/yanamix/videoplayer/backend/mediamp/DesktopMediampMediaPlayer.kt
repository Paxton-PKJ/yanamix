package me.paxton.yanamix.videoplayer.backend.mediamp

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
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
import org.openani.mediamp.ExperimentalMediampApi
import org.openani.mediamp.PlaybackState
import org.openani.mediamp.features.Buffering
import org.openani.mediamp.features.PlaybackSpeed as MediampPlaybackSpeed
import org.openani.mediamp.mpv.MPVHandle
import org.openani.mediamp.mpv.MpvMediampPlayer
import org.openani.mediamp.source.MediaExtraFiles
import org.openani.mediamp.source.UriMediaData

/**
 * Yanamix [MediaPlayer] 到 MediaMP [MpvMediampPlayer] 的适配器（Windows，libmpv Render API）。
 *
 * ## 职责划分
 * - 播放控制走 MediaMP 公开 API（setMediaData/resume/pause/stopPlayback/seekTo/close 与 features）。
 * - MediaMP 未建模的功能（起播位置、轨道预选、外挂字幕 sub-add、统计层 OSD、HTTP 头以外的 mpv
 *   属性）走 `impl` 暴露的公开 [MPVHandle]（option/setPropertyString/command）。这些调用不触碰
 *   播放状态机（MediaMP `impl` 文档允许的用法边界），loadfile/stop 一律经 MediaMP 方法执行。
 *
 * ## 状态映射
 * CREATED→Idle，READY→Ready，PLAYING→Playing，PAUSED→Paused，PAUSED_BUFFERING→Buffering，
 * DESTROYED→Released；FINISHED 依据是否本地 stop 请求区分 Stopped / Completed(+PlaybackCompleted)，
 * 装载期间（Loading）出现的 FINISHED 为 setMediaData 内部换源产物，不外发。
 *
 * ## 装载/续播语义（对齐 backend-mpv 与 ADR-0029）
 * MediaMP 的 setMediaData 只登记媒体（READY），真正 `loadfile` 发生在 resume()。适配器维护
 * [desiredPlaying]（play→true / pause→false；stop 不改变——换集流程 stop 后紧跟下一集 load，
 * 播放意图延续），load 完成后若 desiredPlaying 则立即 resume，实现「原地 load 后自动续播」；
 * 首次进入时 autoplay 仍由宿主的 SurfaceChanged→play() 链驱动。起播位置经 mpv `start` 选项在
 * loadfile 前注入（无帧 0 闪现），每次 load 都写确定值防止陈旧位置泄漏。
 *
 * ## 线程模型
 * 命令方法由宿主在主线程协程调用（MediaMP 桌面端不要求 UI 线程但要求单线程调用，满足）；
 * MediaMP 流的观察在 [scope]（Default 调度器）中进行，事件经 [SharedFlow][events] 分发给
 * 宿主的多个收集器（PlayerRoute 桥 / VideoPlayerUi / 弹幕），replay=32 与 backend-mpv 对齐，
 * 保证 load 早期事件不因收集器晚挂而丢失。
 */
internal class DesktopMediampMediaPlayer(
    internal val mediamp: MpvMediampPlayer,
    override val capabilities: PlayerCapabilities,
) : MediaPlayer {
    private val handle: MPVHandle = mediamp.impl as MPVHandle
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val commandMutex = Mutex()

    private val _state = MutableStateFlow(PlayerState.Idle)
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val eventSink = MutableSharedFlow<PlayerEvent>(replay = 32)
    override val events: Flow<PlayerEvent> = eventSink.asSharedFlow()

    private var currentMedia: PlayerMedia? = null
    private var session: MediampLoadSession? = null
    private var activeSurfaceHandle: PlayerSurfaceHandle? = null

    /** 播放意图：play→true，pause→false；stop 不改（见类注释）。 */
    @Volatile
    private var desiredPlaying = false

    /** stop() 已发出、等待 FINISHED 映射为 Stopped 的标志。 */
    @Volatile
    private var stopRequested = false

    /** 每次 load 自增；收集器据此丢弃上一集的残余信号并重置首帧/文件加载门。 */
    private val loadEpoch = AtomicLong(0)

    /** 当前 epoch 是否已发出 FirstFrameRendered。 */
    @Volatile
    private var firstFrameEmitted = false

    /** 当前 epoch 的 resume() 是否已把 loadfile 交给 mpv（此后 time-pos 流即真实解码信号）。 */
    @Volatile
    private var loadfileIssuedEpoch = -1L

    /** seek 期间 MediaMP 没有独立的 Yanamix 事件；合成到 BufferingChanged 供 UI 显示加载态。 */
    @Volatile
    private var seekInProgress = false

    /** 取消上一项 seek 监视，避免旧集的完成信号清掉新集的缓冲态。 */
    private val seekMonitorToken = AtomicLong(0)

    private var statsOverlayVisible = false

    init {
        observePlaybackState()
        observePosition()
        observeSpeed()
        observeBuffering()
    }

    // ---------------------------------------------------------------- load

    override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> =
        commandMutex.withLock {
            if (isReleased()) return@withLock invalidReleased()
            val source = media.sources.firstOrNull()
                ?: return@withLock fail(PlayerError.MediaLoadFailed("Media ${media.id} has no playable sources."))
            executeLoadLocked(media, buildMediampLoadSession(media, source, startPosition))
        }

    /**
     * 共享的装载路径（首载 / 换集 / 换清晰度）。调用方须持有 [commandMutex]。
     */
    private suspend fun executeLoadLocked(
        media: PlayerMedia,
        newSession: MediampLoadSession,
    ): PlayerResult<Unit> {
        currentMedia = null
        session = null
        // 新装载重置终态标志：上一集的 stop 请求不得影响本集的 FINISHED 语义（EOF→Completed）。
        stopRequested = false
        val epoch = loadEpoch.incrementAndGet()
        seekMonitorToken.incrementAndGet()
        seekInProgress = false
        firstFrameEmitted = false
        transitionTo(PlayerState.Loading)

        // mpv `start` 选项在 loadfile 前注入起播位置（续播/章节点播无帧 0 闪现）。每次 load 都写
        // 确定值（秒数或 "none"），防止上一集的续播位置泄漏进后续换源（与 backend-mpv 同一纪律）。
        val startSeconds = newSession.startPosition?.position?.inWholeMilliseconds?.div(1000.0)
        handle.option("start", startSeconds?.toString() ?: "none")

        // 轨道预选以 mpv 属性形式先行写入（idle 态下 aid/vid/sid 属性对下一次 loadfile 生效）：
        // 显式选择写序数；未选择写回 "auto" 恢复 mpv 默认自动选择，防止上一集的显式选择残留。
        // 外挂字幕无序数，待 file-loaded 后经 sub-add 注入（见 observeFileLoadedForExternalSubtitles）。
        // 预选失败不阻断装载（文件仍可按 mpv 默认轨道播放），但显式记录，不静默吞掉。
        val selected = newSession.selectedTracks
        applyPreloadTrackProperty("vid", selected.videoTrackId?.let(newSession::mpvVideoId) ?: "auto")
        applyPreloadTrackProperty("aid", selected.audioTrackId?.let(newSession::mpvAudioId) ?: "auto")
        applyPreloadTrackProperty("sid", selected.subtitleTrackId?.let(newSession::mpvSubtitleId) ?: "auto")

        try {
            mediamp.setMediaData(
                UriMediaData(
                    uri = newSession.uri,
                    headers = newSession.httpHeaders,
                    extraFiles = MediaExtraFiles.EMPTY,
                ),
            )
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            return fail(
                PlayerError.MediaLoadFailed(
                    message = "MediaMP failed to open media ${newSession.mediaId}.",
                    cause = error.message ?: error::class.qualifiedName,
                ),
            )
        }

        currentMedia = media
        session = newSession
        transitionTo(PlayerState.Ready)
        emit(PlayerEvent.SourceChanged(newSession.sourceId))
        emitTracksChanged(newSession.tracks, newSession.selectedTracks, TrackChangeOrigin.System)

        // 原地换集自动续播（ADR-0029）：播放意图延续时立即恢复播放（mediamp resume 从 READY 执行
        // loadfile+pause=no）。首次进入 desiredPlaying=false，由宿主 SurfaceChanged→play() 驱动。
        if (desiredPlaying) {
            resumeFromReadyLocked(epoch)
        }
        return PlayerResult.Success(Unit)
    }

    /** 从 READY 触发 mediamp resume（即 loadfile），并标记本 epoch 的解码信号观察窗口。 */
    private fun resumeFromReadyLocked(epoch: Long) {
        loadfileIssuedEpoch = epoch
        mediamp.resume()
    }

    // ------------------------------------------------------- playback control

    override suspend fun play(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        desiredPlaying = true
        when (mediamp.getCurrentPlaybackState()) {
            PlaybackState.READY -> resumeFromReadyLocked(loadEpoch.get())
            PlaybackState.PAUSED, PlaybackState.PAUSED_BUFFERING -> mediamp.resume()
            // CREATED（尚未 load）：仅记录意图，load 完成后自动续播。其余状态由 mediamp 忽略。
            else -> mediamp.resume()
        }
        transitionTo(PlayerState.Playing)
        PlayerResult.Success(Unit)
    }

    override suspend fun pause(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        desiredPlaying = false
        mediamp.pause()
        transitionTo(PlayerState.Paused)
        PlayerResult.Success(Unit)
    }

    override suspend fun stop(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        // stop 不清 desiredPlaying：唯一的调用方是换集流程（stop→load 下一集，播放意图延续）
        // 与保留的命令链（overlay 已移除 stop 按钮）。
        seekMonitorToken.incrementAndGet()
        seekInProgress = false
        stopRequested = true
        mediamp.stopPlayback()
        transitionTo(PlayerState.Stopped)
        PlayerResult.Success(Unit)
    }

    override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        val activeSession = session ?: return@withLock fail(
            PlayerError.InvalidState("Cannot seek before media is loaded."),
        )
        val performsNativeSeek = mediamp.getCurrentPlaybackState() != PlaybackState.READY
        when (mediamp.getCurrentPlaybackState()) {
            PlaybackState.READY -> {
                // 尚未 loadfile：把目标折进 `start` 选项（与装载路径同一无闪帧机制），不发真 seek。
                val seconds = position.position.inWholeMilliseconds / 1000.0
                handle.option("start", seconds.toString())
                session = activeSession.copy(startPosition = position)
            }
            else -> mediamp.seekTo(position.position.inWholeMilliseconds)
        }
        if (performsNativeSeek) {
            seekInProgress = true
            emitBufferingSnapshot(isBuffering = true)
        }
        emit(PlayerEvent.PositionChanged(position))
        if (performsNativeSeek) {
            val token = seekMonitorToken.incrementAndGet()
            val epoch = loadEpoch.get()
            scope.launch {
                monitorSeekCompletion(epoch, token, position)
            }
        } else {
            emit(PlayerEvent.SeekCompleted(position))
        }
        PlayerResult.Success(Unit)
    }

    // ---------------------------------------------------------- track select

    override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        val activeSession = session ?: return@withLock fail(
            PlayerError.InvalidState("Cannot select an audio track before media is loaded."),
        )
        if (activeSession.tracks.audio.none { it.id == trackId }) {
            return@withLock fail(
                PlayerError.InvalidState("Audio track $trackId is not available in the current source."),
            )
        }
        if (!handle.setPropertyString("aid", activeSession.mpvAudioId(trackId))) {
            return@withLock fail(PlayerError.BackendFailure("mpv rejected audio track selection $trackId."))
        }
        updateSelectedTracksLocked(activeSession, activeSession.selectedTracks.copy(audioTrackId = trackId))
        PlayerResult.Success(Unit)
    }

    override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        val activeSession = session ?: return@withLock fail(
            PlayerError.InvalidState("Cannot select a subtitle track before media is loaded."),
        )
        if (trackId == null) {
            if (!handle.setPropertyString("sid", "no")) {
                return@withLock fail(PlayerError.BackendFailure("mpv rejected disabling subtitles."))
            }
        } else {
            if (activeSession.tracks.subtitles.none { it.id == trackId }) {
                return@withLock fail(
                    PlayerError.InvalidState("Subtitle track $trackId is not available in the current source."),
                )
            }
            val externalUrl = activeSession.externalSubtitles.firstOrNull { it.id == trackId }?.url
            val applied = if (externalUrl != null) {
                val external = activeSession.externalSubtitles.first { it.id == trackId }
                addExternalSubtitle(externalUrl, external.displayName ?: trackId, external.language, select = true)
            } else {
                handle.setPropertyString("sid", activeSession.mpvSubtitleId(trackId) ?: trackId)
            }
            if (!applied) {
                return@withLock fail(PlayerError.BackendFailure("mpv rejected subtitle selection $trackId."))
            }
        }
        updateSelectedTracksLocked(activeSession, activeSession.selectedTracks.copy(subtitleTrackId = trackId))
        PlayerResult.Success(Unit)
    }

    override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        val activeSession = session ?: return@withLock fail(
            PlayerError.InvalidState("Cannot select a video track before media is loaded."),
        )
        if (activeSession.tracks.video.none { it.id == trackId }) {
            return@withLock fail(
                PlayerError.InvalidState("Video track $trackId is not available in the current source."),
            )
        }
        if (!handle.setPropertyString("vid", activeSession.mpvVideoId(trackId))) {
            return@withLock fail(PlayerError.BackendFailure("mpv rejected video track selection $trackId."))
        }
        updateSelectedTracksLocked(activeSession, activeSession.selectedTracks.copy(videoTrackId = trackId))
        PlayerResult.Success(Unit)
    }

    override suspend fun selectSource(sourceId: String): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        val media = currentMedia ?: return@withLock fail(
            PlayerError.InvalidState("Cannot select a source before media is loaded."),
        )
        val source = media.sources.firstOrNull { it.id == sourceId }
            ?: return@withLock fail(
                PlayerError.InvalidState("Source $sourceId is not available in the current media."),
            )
        // 与 backend-mpv 语义一致：换清晰度为整体重载（startPosition=null，从头解码）。
        executeLoadLocked(media, buildMediampLoadSession(media, source, startPosition = null))
    }

    private suspend fun updateSelectedTracksLocked(
        activeSession: MediampLoadSession,
        selected: SelectedTrackState,
    ) {
        session = activeSession.copy(selectedTracks = selected)
        emitTracksChanged(activeSession.tracks, selected, TrackChangeOrigin.User)
    }

    // -------------------------------------------------------------- features

    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        val feature = mediamp.features[MediampPlaybackSpeed.Key]
            ?: return@withLock fail(
                PlayerError.UnsupportedOperation("Playback speed is not supported by this MediaMP runtime."),
            )
        feature.set(speed.rate)
        PlayerResult.Success(Unit)
    }

    override suspend fun toggleStatsOverlay(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        if (session == null) {
            return@withLock fail(PlayerError.InvalidState("Cannot toggle the stats overlay before media is loaded."))
        }
        val nextVisible = !statsOverlayVisible
        val fontApplied = handle.setPropertyString(
            MEDIAMP_OSD_FONT_SIZE_PROPERTY,
            (if (nextVisible) mediampStatsOverlayOsdFontSize() else MEDIAMP_OSD_FONT_SIZE_DEFAULT).toString(),
        )
        val bodyApplied = handle.setPropertyString(
            MEDIAMP_STATS_OVERLAY_OSD_PROPERTY,
            if (nextVisible) MEDIAMP_STATS_OVERLAY_OSD_TEMPLATE else MEDIAMP_STATS_OVERLAY_OSD_CLEARED,
        )
        if (!fontApplied || !bodyApplied) {
            return@withLock fail(PlayerError.BackendFailure("mpv rejected the stats overlay OSD update."))
        }
        statsOverlayVisible = nextVisible
        PlayerResult.Success(Unit)
    }

    // --------------------------------------------------------------- surface

    override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> =
        commandMutex.withLock {
            if (isReleased()) return@withLock invalidReleased()
            val descriptor = request.surface.descriptor
            if (
                descriptor.platform != PlayerSurfacePlatform.Desktop ||
                descriptor.host != PlayerSurfaceHost.DesktopComposeCanvas
            ) {
                return@withLock fail(
                    PlayerError.SurfaceBindingFailed(
                        "MediaMP compose-canvas backend requires DesktopComposeCanvasPlayerSurface " +
                            "(got platform=${descriptor.platform}, host=${descriptor.host}).",
                    ),
                )
            }
            // 真正的渲染绑定由视频 Composable（MpvMediampPlayerSurface）在组合生命周期内完成；
            // 这里仅履行 Yanamix 的 surface 协议（SurfaceChanged → 宿主 autoplay 链）。
            val newHandle = PlayerSurfaceHandle("mediamp-compose-canvas")
            activeSurfaceHandle = newHandle
            emit(PlayerEvent.SurfaceChanged(newHandle))
            PlayerResult.Success(newHandle)
        }

    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        if (activeSurfaceHandle == handle) {
            activeSurfaceHandle = null
        }
        emit(PlayerEvent.SurfaceChanged(null))
        PlayerResult.Success(Unit)
    }

    // --------------------------------------------------------------- release

    override suspend fun release(): PlayerResult<Unit> {
        commandMutex.withLock {
            if (isReleased()) return@withLock
            seekMonitorToken.incrementAndGet()
            seekInProgress = false
            // close() 内部执行 stop + mpv terminate_destroy（阻塞式 native 拆除），切到 IO 线程，
            // 不卡宿主主线程；MediaMP mpv 桌面后端对 close 无 UI 线程要求。
            withContext(Dispatchers.IO) {
                mediamp.close()
            }
            activeSurfaceHandle = null
            currentMedia = null
            session = null
            transitionTo(PlayerState.Released)
        }
        scope.cancel()
        return PlayerResult.Success(Unit)
    }

    // ------------------------------------------------------------- observers

    private fun observePlaybackState() {
        scope.launch {
            mediamp.playbackState.collect { mediampState ->
                when (mediampState) {
                    PlaybackState.CREATED -> Unit // 初始态；Yanamix 侧以 Idle 起始，无需事件。
                    PlaybackState.READY -> Unit // load() 命令路径已发 Ready；resume 前的 READY 无需重复。
                    PlaybackState.PLAYING -> transitionTo(PlayerState.Playing)
                    PlaybackState.PAUSED -> transitionTo(PlayerState.Paused)
                    PlaybackState.PAUSED_BUFFERING -> transitionTo(PlayerState.Buffering)
                    PlaybackState.FINISHED -> {
                        when {
                            stopRequested -> {
                                stopRequested = false
                                transitionTo(PlayerState.Stopped)
                            }
                            _state.value == PlayerState.Loading -> {
                                // setMediaData 换源过程中对旧媒体的内部 FINISHED，不外发。
                            }
                            else -> {
                                transitionTo(PlayerState.Completed)
                                emit(PlayerEvent.PlaybackCompleted)
                            }
                        }
                    }
                    PlaybackState.ERROR -> {
                        transitionTo(PlayerState.Error)
                        emit(
                            PlayerEvent.ErrorOccurred(
                                PlayerError.PlaybackFailed(
                                    message = "MediaMP playback ended with an error.",
                                    cause = "mpv end-file error (see [Yanamix mediamp] log for detail)",
                                ),
                            ),
                        )
                    }
                    PlaybackState.DESTROYED -> transitionTo(PlayerState.Released)
                }
            }
        }
    }

    private fun observePosition() {
        scope.launch {
            // drop(1)：跳过 StateFlow 的当前值重放（构造时恒 0）。
            mediamp.currentPositionMillis.drop(1).collect { positionMillis ->
                val epoch = loadEpoch.get()
                // loadfile 交给 mpv 之前的位置更新是 setMediaData 的复位产物（归 0），不外发。
                if (loadfileIssuedEpoch != epoch) return@collect
                val duration = mediamp.getCurrentMediaProperties()?.durationMillis
                    ?.takeIf { it > 0 }?.milliseconds
                    ?: currentMedia?.duration
                emit(PlayerEvent.PositionChanged(PlayerPosition(positionMillis.milliseconds, duration)))
                // mpv 在文件加载、真正开始解码后才推送 time-pos：本 epoch 的首个位置事件即
                // 「文件已加载 + 首帧已呈现」的最接近可观测信号（MediaMP 占用了 native 事件监听与
                // 渲染回调两个单槽，无法直接订阅 playback-restart；此信号最多晚一帧）。
                // 弹幕时钟与首帧门控依赖 FirstFrameRendered；外挂字幕注入也锚定此刻
                // （sub-add 是 per-file 命令，必须在 file-loaded 之后执行，与 backend-mpv 同序）。
                if (!firstFrameEmitted) {
                    firstFrameEmitted = true
                    applyExternalSubtitlesForCurrentSession()
                    emit(PlayerEvent.FirstFrameRendered)
                }
            }
        }
    }

    private fun observeSpeed() {
        scope.launch {
            val feature = mediamp.features[MediampPlaybackSpeed.Key] ?: return@launch
            feature.valueFlow.collect { rate ->
                if (rate > 0f) {
                    emit(PlayerEvent.SpeedChanged(PlaybackSpeed(rate)))
                }
            }
        }
    }

    @OptIn(ExperimentalMediampApi::class)
    private fun observeBuffering() {
        scope.launch {
            val feature = mediamp.features[Buffering.Key] ?: return@launch
            val latestBuffering = MutableStateFlow(false)
            // MediaMP exposes buffering as a state Flow but has no cache-speed observer. Keep the state
            // collector independent from the rate sampler so a true emission cannot block the false edge,
            // and keep the rate visible outside buffering whenever the setting is enabled in the overlay.
            launch {
                feature.isBuffering.collect { buffering ->
                    latestBuffering.value = buffering
                    emitBufferingSnapshot(isBuffering = buffering)
                }
            }
            // The 1s cadence is MediaMP's existing cache-speed sampling granularity. It is a UI refresh
            // cadence, not a timeout or retry limit; the loop ends only with the player scope.
            while (currentCoroutineContext().isActive) {
                delay(1_000)
                if (session != null && !isReleased()) {
                    emitBufferingSnapshot(isBuffering = latestBuffering.value)
                }
            }
        }
    }

    private suspend fun emitBufferingSnapshot(isBuffering: Boolean) {
        emit(
            PlayerEvent.BufferingChanged(
                PlayerBufferingState(
                    isBuffering = isBuffering || seekInProgress,
                    downloadRateBytesPerSec = readCacheSpeed(),
                ),
            ),
        )
    }

    // MediaMP's Windows runtime exposes mpv's cache-speed property. Zero is a real idle rate, while a
    // missing/invalid native value remains null so the shared API does not invent a metric for other backends.
    private fun readCacheSpeed(): Long? =
        handle.getPropertyDouble("cache-speed")
            .takeIf { it.isFinite() && it >= 0.0 }
            ?.toLong()

    private suspend fun monitorSeekCompletion(epoch: Long, token: Long, position: PlayerPosition) {
        // Let mpv process the queued seek before the first property read. One display-frame cadence is
        // enough to distinguish an active seek; a faster seek is already complete by the first read.
        delay(16)
        while (
            currentCoroutineContext().isActive &&
            loadEpoch.get() == epoch &&
            seekMonitorToken.get() == token &&
            !isReleased()
        ) {
            val seeking = handle.getPropertyBoolean("seeking")
            // There is no fixed failure timeout: an active seek is observed until MediaMP reports it
            // finished or a newer seek/load/release invalidates this monitor token.
            if (!seeking) {
                seekInProgress = false
                emitBufferingSnapshot(
                    isBuffering = mediamp.getCurrentPlaybackState() == PlaybackState.PAUSED_BUFFERING,
                )
                emit(PlayerEvent.SeekCompleted(position))
                return
            }
            delay(16)
        }
    }

    private fun applyExternalSubtitlesForCurrentSession() {
        val activeSession = session ?: return
        val selectedId = activeSession.selectedTracks.subtitleTrackId
        activeSession.externalSubtitles.forEach { subtitle ->
            val url = subtitle.url ?: return@forEach
            addExternalSubtitle(
                url = url,
                title = subtitle.displayName ?: subtitle.id,
                language = subtitle.language,
                select = subtitle.id == selectedId,
            )
        }
    }

    private fun addExternalSubtitle(url: String, title: String, language: String?, select: Boolean): Boolean {
        val args = buildList {
            add("sub-add")
            add(url)
            add(if (select) "select" else "auto")
            add(title)
            language?.let(::add)
        }
        return handle.command(*args.toTypedArray())
    }

    /** 装载前的轨道预选属性写入；失败仅记录（mpv 默认自动选轨仍可播放），不阻断装载。 */
    private fun applyPreloadTrackProperty(name: String, value: String) {
        if (!handle.setPropertyString(name, value)) {
            System.err.println("[Yanamix mediamp][warn] preload track property $name=$value was rejected by mpv")
        }
    }

    // ------------------------------------------------------------------ util

    private suspend fun emitTracksChanged(
        tracks: PlayerTracks,
        selected: SelectedTrackState,
        origin: TrackChangeOrigin,
    ) {
        emit(PlayerEvent.TracksChanged(tracks = tracks, selected = selected, origin = origin))
    }

    private suspend fun fail(error: PlayerError): PlayerResult.Failure {
        transitionTo(PlayerState.Error)
        emit(PlayerEvent.ErrorOccurred(error))
        return PlayerResult.Failure(error)
    }

    private suspend fun transitionTo(next: PlayerState) {
        val previous = _state.value
        if (previous == next) return
        _state.value = next
        emit(PlayerEvent.StateChanged(previous, next))
    }

    private suspend fun emit(event: PlayerEvent) {
        eventSink.emit(event)
    }

    private fun isReleased(): Boolean = _state.value == PlayerState.Released

    private fun <T> invalidReleased(): PlayerResult<T> = PlayerResult.Failure(
        PlayerError.InvalidState("Cannot use MediaMP player after release."),
    )
}

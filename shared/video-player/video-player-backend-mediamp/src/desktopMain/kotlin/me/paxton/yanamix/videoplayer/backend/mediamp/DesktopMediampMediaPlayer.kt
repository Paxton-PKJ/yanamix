package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.videoplayer.api.CachedRange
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
import me.paxton.yanamix.videoplayer.api.VideoEnhancementSupport
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogLevels
import me.paxton.yanamix.videoplayer.api.mpv.DemuxerCacheStateParser
import me.paxton.yanamix.videoplayer.api.mpv.DiskCacheCutoff
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.PlaybackEvent
import org.openani.mediamp.PlaybackException
import org.openani.mediamp.features.PlaybackSpeed as MediampPlaybackSpeed
import org.openani.mediamp.mpv.MPVHandle
import org.openani.mediamp.mpv.MpvMediampPlayer
import org.openani.mediamp.source.MediaExtraFiles
import org.openani.mediamp.source.UriMediaData

/**
 * Yanamix [MediaPlayer] 到 MediaMP [MpvMediampPlayer] 的适配器（Windows，libmpv Render API）。
 *
 * ## 职责划分
 * - 播放控制走 MediaMP 公开 API（setMediaData/play/pause/stopPlayback/seekTo/close 与 features）。
 * - MediaMP 未建模的功能（轨道预选、外挂字幕 sub-add、统计层 OSD、HTTP 头以外的 mpv 属性）走
 *   `impl` 暴露的公开 [MPVHandle]（option/setPropertyString/command）。这些调用不触碰播放状态机
 *   （MediaMP `impl` 文档允许的用法边界），loadfile/stop 一律经 MediaMP 方法执行。
 *
 * ## 状态映射（MediaMP state-v2，见 mediamp docs/playback-state-v2.md）
 * MediaMP 的 [org.openani.mediamp.PlayerState] 是 mediaStatus × playWhenReady × isBuffering 三正交
 * 轴的原子快照；Yanamix 的 [PlayerState] 是单枚举，因此按下述规则折叠：
 * Idle→Idle（装载中保持 Loading，见 [loadInProgress]）、Opening→Loading、Ready 按 buffering/intent
 * 分 Buffering/Playing/Paused、Ended→Completed(+PlaybackCompleted)、Error→Error、Released→Released。
 * `stopPlayback()` 在 v2 中回到 Idle（v1 是 FINISHED），因此 Stopped 由命令路径直接给出，不再需要
 * v1 时代的 stopRequested 标志来区分「停止」与「自然播完」——EOF 现在只经 [PlaybackEvent.MediaEnded]
 * 与 [MediaStatus.Ended] 到达。
 *
 * ## 装载/续播语义（对齐 backend-mpv 与 ADR-0029）
 * v2 的 setMediaData 是 eager open：内部完成 loadfile 并挂起到 file-loaded，起播位置与播放意图都作为
 * open 的一部分原生下发（无帧 0 闪现，也无需再手写 mpv `start` 选项）。打开失败直接抛
 * [PlaybackException]，被新装载取代/被 stop 中止抛 MediaLoadCancellationException（CancellationException
 * 子类，捕获后必须 ensureActive）。适配器维护 [desiredPlaying]（play→true / pause→false；stop 不改变
 * ——换集流程 stop 后紧跟下一集 load，播放意图延续）并作为 `playWhenReady` 传入，实现「原地 load 后
 * 自动续播」；首次进入时 autoplay 仍由宿主的 SurfaceChanged→play() 链驱动。
 *
 * ## 线程模型
 * MediaMP v2 强制命令线程约束：play/pause/stopPlayback/seekTo 与 PlaybackSpeed.set 必须在
 * [MpvMediampPlayer.mainDispatcher] 的线程上调用，否则抛 IllegalStateException。宿主的调用点分布在
 * 多个协程域（PlayerRoute 主线程、退出路径的 IO 域等），因此适配器在 [onMachineThread] 中统一切到
 * 该调度器，宿主无需感知。setMediaData 与 close 本身允许任意线程，仍保持原有调用方式。
 * MediaMP 流的观察在 [scope]（Default 调度器）中进行，事件经 [SharedFlow][events] 分发给宿主的多个
 * 收集器（PlayerRoute 桥 / VideoPlayerUi / 弹幕），replay=32 与 backend-mpv 对齐，保证 load 早期事件
 * 不因收集器晚挂而丢失。
 */
internal class DesktopMediampMediaPlayer(
    internal val mediamp: MpvMediampPlayer,
    override val capabilities: PlayerCapabilities,
    private val enhancementMode: VideoEnhancementMode = VideoEnhancementMode.Off,
    private val enhancementSettings: Flow<me.paxton.yanamix.videoplayer.api.PlayerEngineSettings> = kotlinx.coroutines.flow.emptyFlow(),
    /** 临时文件缓存上限（字节）；null＝未启用磁盘缓存，无需判定。见 [DiskCacheCutoff]。 */
    private val diskCacheFileSizeLimitBytes: Long? = null,
    /** 缓存目录，用于查询该文件系统的剩余空间；null＝未指定（mpv 自选），不做剩余空间判定。 */
    private val diskCacheDir: String? = null,
    /**
     * mpv 日志采集去向。这里只用于在每次 load 时打出会话边界——日志行本身由全局 handler
     * （见 `installMediampLogBridge`）直接送达，不经本类。
     *
     * 为什么会话边界必须由适配器给出：mpv 的日志流首尾相连，换集是在**同一个** mpv 实例上重新
     * loadfile（见类注释的实例复用说明），日志里没有任何「第几次播放」的标记；而 `instanceHandle`
     * 只区分播放器实例、跨集不变。故只有这里知道「一次新的播放开始了」。
     */
    private val logSink: MpvLogSink = MpvLogSink.Noop,
) : MediaPlayer, VideoEnhancementSupport {
    private val handle: MPVHandle = mediamp.impl as MPVHandle
    private val enhancementController = MpvVideoEnhancementController(handle) { line ->
        logSink.write(
            rawLevel = MpvLogLevels.INFO,
            prefix = "yanamix/anime4k",
            line = line,
            instanceHandle = 0L,
        )
    }
    private val enhancementCommandScope = CoroutineScope(SupervisorJob() + mediamp.mainDispatcher)

    override val videoEnhancementMode: VideoEnhancementMode
        get() = enhancementController.mode
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val commandMutex = Mutex()

    /**
     * 本次会话是否已因触达上限 / 剩余空间下限而停止落盘。
     *
     * **一旦置位就不再自动恢复**（见 [DiskCacheCutoff] 的「恢复时机」）：文件只增不减，按
     * "降到阈值以下就恢复"会立刻反复横跳。每次 load 新媒体时重置——mpv 关闭媒体即删除缓存文件，
     * 每次播放是全新预算。
     */
    private var diskCacheCutOff = false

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

    /**
     * 装载窗口标志：setMediaData 挂起期间，MediaMP 会先经 Idle 再进 Opening。若把那一瞬的 Idle
     * 直译为 Yanamix 的 Idle，UI 会在换集时闪一次「未装载」。装载由命令路径主导，因此窗口内
     * 屏蔽状态收集器的 Idle/Opening 直译，统一由命令路径给出 Loading→Ready。
     */
    @Volatile
    private var loadInProgress = false

    /** 本次装载是否已发出 FirstFrameRendered。 */
    @Volatile
    private var firstFrameEmitted = false

    private var statsOverlayVisible = false

    override fun setVideoEnhancementViewport(width: Int, height: Int) {
        enhancementCommandScope.launch { enhancementController.setViewport(width, height) }
    }

    override fun setVideoEnhancementVideoSize(width: Int?, height: Int?) {
        enhancementCommandScope.launch { enhancementController.setVideoSize(width, height) }
    }

    override fun setVideoEnhancementMode(mode: VideoEnhancementMode) {
        enhancementCommandScope.launch { enhancementController.setMode(mode) }
    }

    init {
        enhancementCommandScope.launch { enhancementController.setMode(enhancementMode) }
        scope.launch {
            enhancementSettings.collectLatest { settings ->
                setVideoEnhancementMode(settings.videoEnhancementMode)
            }
        }
        scope.launch {
            mediamp.mediaProperties.collectLatest { properties ->
                val width = handle.getPropertyString("video-params/w")?.toIntOrNull()
                val height = handle.getPropertyString("video-params/h")?.toIntOrNull()
                setVideoEnhancementVideoSize(width, height)
                System.err.println(
                    "[Yanamix anime4k] mediamp-properties=${properties != null} video=${width}x${height}",
                )
            }
        }
        observePlayerState()
        observePlaybackEvents()
        observePosition()
        observeSpeed()
        observeBuffering()
    }

    /**
     * 在 MediaMP 状态机线程上执行命令。v2 对 play/pause/stopPlayback/seekTo/PlaybackSpeed.set
     * 强制线程约束（违反即抛 IllegalStateException），而宿主的调用点并不都在该线程上。
     */
    private suspend fun <T> onMachineThread(block: () -> T): T =
        withContext(mediamp.mainDispatcher) { block() }


    // ---------------------------------------------------------------- load

    override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> =
        commandMutex.withLock {
            if (isReleased()) return@withLock invalidReleased()
            val source = media.sources.firstOrNull()
                ?: return@withLock fail(PlayerError.MediaLoadFailed("Media ${media.id} has no playable sources."))
            setVideoEnhancementVideoSize(
                media.tracks.video.firstOrNull()?.width,
                media.tracks.video.firstOrNull()?.height,
            )
            executeLoadLocked(media, buildMediampLoadSession(media, source, startPosition))
        }

    /**
     * 共享的装载路径（首载 / 换集 / 换清晰度）。调用方须持有 [commandMutex]。
     */
    private suspend fun executeLoadLocked(
        media: PlayerMedia,
        newSession: MediampLoadSession,
    ): PlayerResult<Unit> {
        // 会话边界：首载 / 换集 / 换清晰度都经本路径，故这一处即覆盖全部「新一次播放」。
        // 放在最前面（transitionTo(Loading) 之前）：mpv 在 loadfile 早期就会发解析类日志，晚打点会把
        // 它们记到上一次会话里。
        logSink.beginSession(media.title ?: media.id)
        currentMedia = null
        session = null
        firstFrameEmitted = false
        loadInProgress = true
        // 新媒体＝全新的临时文件预算：mpv 在媒体关闭时删除缓存文件，上一集的用量不该拖累下一集。
        // 若上一集触达上限关闭过落盘，这里需重新开启，否则整个会话只有第一集能用磁盘缓存。
        if (diskCacheCutOff) {
            diskCacheCutOff = false
            if (diskCacheFileSizeLimitBytes != null && !handle.setPropertyString("cache-on-disk", "yes")) {
                System.err.println("[Yanamix mediamp][warn] failed to re-enable cache-on-disk for the new media")
            }
        }
        transitionTo(PlayerState.Loading)

        // 轨道预选以 mpv 属性形式先行写入（idle 态下 aid/vid/sid 属性对下一次 loadfile 生效）：
        // 显式选择写序数；未选择写回 "auto" 恢复 mpv 默认自动选择，防止上一集的显式选择残留。
        // 外挂字幕无序数，待首帧后经 sub-add 注入（见 observePosition）。
        // 预选失败不阻断装载（文件仍可按 mpv 默认轨道播放），但显式记录，不静默吞掉。
        val selected = newSession.selectedTracks
        applyPreloadTrackProperty("vid", selected.videoTrackId?.let(newSession::mpvVideoId) ?: "auto")
        applyPreloadTrackProperty("aid", selected.audioTrackId?.let(newSession::mpvAudioId) ?: "auto")
        applyPreloadTrackProperty("sid", selected.subtitleTrackId?.let(newSession::mpvSubtitleId) ?: "auto")

        try {
            // v2 eager open：loadfile 在本调用内完成并挂起到 file-loaded，起播位置与播放意图
            // 作为 open 的一部分原生下发（无帧 0 闪现，无需再写 mpv `start` 选项）。
            mediamp.setMediaData(
                UriMediaData(
                    uri = newSession.uri,
                    headers = newSession.httpHeaders,
                    extraFiles = MediaExtraFiles.EMPTY,
                ),
                playWhenReady = desiredPlaying,
                startPositionMillis = newSession.startPosition?.position?.inWholeMilliseconds ?: 0L,
            )
        } catch (error: kotlinx.coroutines.CancellationException) {
            // MediaLoadCancellationException（被新装载取代 / 被 stop 中止）也是 CancellationException：
            // 若本协程仍活跃，说明是 MediaMP 侧的装载取消而非调用方取消，按装载失败处理。
            currentCoroutineContext().ensureActive()
            loadInProgress = false
            return fail(
                PlayerError.MediaLoadFailed(
                    message = "MediaMP load of ${newSession.mediaId} was superseded or aborted.",
                    cause = error.message ?: error::class.qualifiedName,
                ),
            )
        } catch (error: PlaybackException) {
            loadInProgress = false
            return fail(
                PlayerError.MediaLoadFailed(
                    message = "MediaMP failed to open media ${newSession.mediaId}.",
                    cause = "${error.code}: ${error.message}",
                ),
            )
        } catch (error: Exception) {
            loadInProgress = false
            return fail(
                PlayerError.MediaLoadFailed(
                    message = "MediaMP failed to open media ${newSession.mediaId}.",
                    cause = error.message ?: error::class.qualifiedName,
                ),
            )
        }

        currentMedia = media
        session = newSession
        loadInProgress = false
        // setMediaData 返回即 Ready 已提交（媒体已打开、元数据可读）。播放意图已随 open 下发，
        // 因此这里按意图直接给出终态，无需再补一次 resume（v1 的 loadfile-on-resume 已废除）。
        transitionTo(if (desiredPlaying) PlayerState.Playing else PlayerState.Ready)
        emit(PlayerEvent.SourceChanged(newSession.sourceId))
        emitTracksChanged(newSession.tracks, newSession.selectedTracks, TrackChangeOrigin.System)
        return PlayerResult.Success(Unit)
    }

    // ------------------------------------------------------- playback control

    override suspend fun play(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        desiredPlaying = true
        // v2: 无媒体时 play() 是 no-op，意图仍被记住，下一次 load 以 playWhenReady=true 打开。
        onMachineThread { mediamp.play() }
        if (session != null) {
            transitionTo(PlayerState.Playing)
        }
        PlayerResult.Success(Unit)
    }

    override suspend fun pause(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        desiredPlaying = false
        onMachineThread { mediamp.pause() }
        transitionTo(PlayerState.Paused)
        PlayerResult.Success(Unit)
    }

    override suspend fun stop(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        // stop 不清 desiredPlaying：唯一的调用方是换集流程（stop→load 下一集，播放意图延续）
        // 与保留的命令链（overlay 已移除 stop 按钮）。
        onMachineThread { mediamp.stopPlayback() }
        session = null
        currentMedia = null
        transitionTo(PlayerState.Stopped)
        PlayerResult.Success(Unit)
    }

    override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        session ?: return@withLock fail(
            PlayerError.InvalidState("Cannot seek before media is loaded."),
        )
        onMachineThread { mediamp.seekTo(position.position.inWholeMilliseconds) }
        emit(PlayerEvent.PositionChanged(position))
        // SeekCompleted 由 MediaMP 的 PlaybackEvent.SeekCompleted 转发（见 observePlaybackEvents），
        // 不再轮询 mpv `seeking` 属性；缓冲态由 state 的 isBuffering 轴统一驱动。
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
        // v2: PlaybackSpeed.set 与其他命令同样受主调度器线程约束。
        onMachineThread { feature.set(speed.rate) }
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
            // close() 内部提交 Released 后把 native 拆除交给自己的后台线程（v2 spec §4），
            // 本身可在任意线程调用且幂等；仍切 IO 线程，避免宿主主线程承担任何同步部分。
            withContext(Dispatchers.IO) {
                mediamp.close()
            }
            activeSurfaceHandle = null
            currentMedia = null
            session = null
            withContext(mediamp.mainDispatcher) { enhancementController.restore() }
            transitionTo(PlayerState.Released)
        }
        scope.cancel()
        enhancementCommandScope.cancel()
        return PlayerResult.Success(Unit)
    }

    // ------------------------------------------------------------- observers

    /**
     * MediaMP state-v2 → Yanamix 单枚举状态。三正交轴按类注释的规则折叠；命令路径已给出的终态
     * （Loading/Stopped）在装载窗口内不被后台快照覆盖。
     */
    private fun observePlayerState() {
        scope.launch {
            mediamp.state.collect { snapshot ->
                when (val status = snapshot.mediaStatus) {
                    // 装载窗口内的 Idle/Opening 是换源过程量，由命令路径统一给出 Loading。
                    MediaStatus.Idle -> if (!loadInProgress && session != null) transitionTo(PlayerState.Idle)
                    MediaStatus.Opening -> if (!loadInProgress) transitionTo(PlayerState.Loading)
                    MediaStatus.Ready -> when {
                        snapshot.isBuffering -> transitionTo(PlayerState.Buffering)
                        snapshot.playWhenReady -> transitionTo(PlayerState.Playing)
                        else -> transitionTo(PlayerState.Paused)
                    }
                    // Ended 只表示自然播完（stopPlayback 在 v2 回到 Idle，不再经此），
                    // PlaybackCompleted 事件由 PlaybackEvent.MediaEnded 发出，此处只落状态。
                    MediaStatus.Ended -> transitionTo(PlayerState.Completed)
                    is MediaStatus.Error -> transitionTo(PlayerState.Error)
                    MediaStatus.Released -> transitionTo(PlayerState.Released)
                }
            }
        }
    }

    /**
     * MediaMP 的边沿事实（events）。state 是 conflated 快照，会丢边沿；推进会话的信号（播完、
     * seek 完成、外部意图变化）必须走 events（mediamp spec §5）。
     */
    private fun observePlaybackEvents() {
        scope.launch {
            mediamp.events.collect { event ->
                when (event) {
                    is PlaybackEvent.MediaEnded -> emit(PlayerEvent.PlaybackCompleted)
                    is PlaybackEvent.SeekCompleted -> {
                        val duration = mediamp.mediaProperties.value?.durationMillis
                            ?.takeIf { it > 0 }?.milliseconds
                            ?: currentMedia?.duration
                        emit(
                            PlayerEvent.SeekCompleted(
                                PlayerPosition(event.positionMillis.milliseconds, duration),
                            ),
                        )
                    }
                    is PlaybackEvent.ErrorOccurred -> emit(
                        PlayerEvent.ErrorOccurred(
                            PlayerError.PlaybackFailed(
                                message = "MediaMP playback ended with an error.",
                                cause = "${event.error.code}: ${event.error.message}",
                            ),
                        ),
                    )
                    // 平台侧（媒体键、音频焦点等）改变了播放意图：同步适配器意图，避免下一次
                    // 原地换集按陈旧意图续播。
                    is PlaybackEvent.ExternalPlayWhenReadyChanged -> desiredPlaying = event.value
                }
            }
        }
    }

    private fun observePosition() {
        scope.launch {
            // drop(1)：跳过 StateFlow 的当前值重放（构造时恒 0）。
            mediamp.currentPositionMillis.drop(1).collect { positionMillis ->
                // 装载期间的位置更新是换源复位产物（归 0），不外发。
                if (loadInProgress || session == null) return@collect
                val duration = mediamp.mediaProperties.value?.durationMillis
                    ?.takeIf { it > 0 }?.milliseconds
                    ?: currentMedia?.duration
                emit(PlayerEvent.PositionChanged(PlayerPosition(positionMillis.milliseconds, duration)))
                // mpv 在文件加载、真正开始解码后才推送 time-pos：本 epoch 的首个位置事件即
                // 「文件已加载 + 首帧已呈现」的最接近可观测信号（MediaMP 占用了 native 事件监听与
                // 渲染回调两个单槽，无法直接订阅 playback-restart；此信号最多晚一帧）。
                // 先发 FirstFrameRendered，让 UI 在视频帧已呈现时立即解除遮罩；外挂字幕的 sub-add
                // 可能触发远程 URL 请求，不能阻塞首帧门控。它仍在 file-loaded 后执行，与 backend-mpv 同序。
                if (!firstFrameEmitted) {
                    firstFrameEmitted = true
                    emit(PlayerEvent.FirstFrameRendered)
                    applyExternalSubtitlesForCurrentSession()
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

    /**
     * 缓冲态与缓冲速率。v2 起缓冲是 state 的正交轴（Buffering feature 的 isBuffering 已废弃并转发
     * 到该轴），因此这里直接取 state.isBuffering，不再订阅该 feature。
     */
    private fun observeBuffering() {
        scope.launch {
            launch {
                mediamp.state.collect { snapshot ->
                    emitBufferingSnapshot(isBuffering = snapshot.isBuffering)
                }
            }
            // The 1s cadence is the cache-speed sampling granularity: mpv publishes no property-change
            // event the adapter can subscribe to (MediaMP owns the single native listener slot), so the
            // rate is polled. It is a UI refresh cadence, not a timeout or retry limit; the loop ends
            // only with the player scope.
            while (currentCoroutineContext().isActive) {
                delay(1_000)
                if (session != null && !isReleased()) {
                    emitBufferingSnapshot(isBuffering = mediamp.state.value.isBuffering)
                }
            }
        }
    }

    private suspend fun emitBufferingSnapshot(isBuffering: Boolean) {
        // 一次属性读同时供「缓存区间」与「临时文件上限判定」使用：两者都出自 demuxer-cache-state，
        // 分开读会多一次 JNI 调用且两值可能来自不同时刻。**两个字段用途严格分离**——
        // seekable-ranges 决定显示什么，file-cache-bytes 只用于限制磁盘占用。
        val cacheState = handle.getPropertyString("demuxer-cache-state")
        enforceDiskCacheCutoff(cacheState)
        emit(
            PlayerEvent.BufferingChanged(
                PlayerBufferingState(
                    isBuffering = isBuffering,
                    cachedRanges = DemuxerCacheStateParser.parseSeekableRanges(cacheState),
                    downloadRateBytesPerSec = readCacheSpeed(),
                ),
            ),
        )
    }

    /**
     * 临时文件缓存上限与最低剩余磁盘空间保护。判定依据与完整理由见 [DiskCacheCutoff]。
     *
     * 只把 `cache-on-disk` 置 `no`，不删除 / 不 truncate / 不移动 mpv 正在使用的缓存文件。
     * 经真实 libmpv 验证：播放不中断、file-cache-bytes 立即停止增长、已落盘部分仍可 seek 且
     * 回跳零重新下载、后续缓存转入内存、seekable-ranges 正常。仅日志留痕，不打扰用户。
     */
    private fun enforceDiskCacheCutoff(cacheState: String?) {
        val limit = diskCacheFileSizeLimitBytes ?: return
        val used = DemuxerCacheStateParser.parseFileCacheBytes(cacheState)
        val usable = usableSpaceBytes()
        if (!DiskCacheCutoff.shouldStopWritingToDisk(limit, used, usable, diskCacheCutOff)) return
        diskCacheCutOff = true
        if (handle.setPropertyString("cache-on-disk", "no")) {
            System.err.println(
                "[Yanamix mediamp][info] stopped writing new data to the temporary cache file " +
                    "(file=${used} B, limit=${limit} B, usable disk space=${usable} B, " +
                    "floor=${DiskCacheCutoff.MIN_FREE_SPACE_BYTES} B). Playback continues, " +
                    "already-cached content stays seekable, further caching goes to memory.",
            )
        } else {
            System.err.println(
                "[Yanamix mediamp][warn] temporary cache limit reached but mpv rejected " +
                    "cache-on-disk=no; the cache file will keep growing",
            )
        }
    }

    /**
     * 缓存目录所在文件系统的可用空间；取不到时返回 null（**不因此触发关闭**：取不到不等于
     * 空间不足）。目录为 null 时同样返回 null——mpv 自选临时目录，应用侧无从确定查哪个卷。
     */
    private fun usableSpaceBytes(): Long? {
        val dir = diskCacheDir ?: return null
        return try {
            java.io.File(dir).usableSpace.takeIf { it > 0L }
        } catch (error: SecurityException) {
            // 安全管理器拒绝访问：如实返回"未知"，不猜测。
            System.err.println("[Yanamix mediamp][warn] cannot read free space of $dir: ${error.message}")
            null
        }
    }

    // MediaMP's Windows runtime exposes mpv's cache-speed property. Zero is a real idle rate, while a
    // missing/invalid native value remains null so the shared API does not invent a metric for other backends.
    private fun readCacheSpeed(): Long? =
        handle.getPropertyDouble("cache-speed")
            .takeIf { it.isFinite() && it >= 0.0 }
            ?.toLong()

    /**
     * 缓存区间的语义与取值依据（emitBufferingSnapshot 直接读属性后调用解析器，这里集中说明）：
     *
     * 取 mpv `demuxer-cache-state` 的 `seekable-ranges`——mpv 文档明确它是「the buffered data
     * that can actually be used for cached seeking」，即拖到区间内不会重新下载；可有多段且不连续。
     *
     * 不用 `demuxer-cache-time`：mpv 文档称其为 "guessed buffering amount"（猜测值），且明说
     * seek range 的末端**通常小于**它——拿它画缓存段会承诺一段实际拖过去仍要重新拉流的区间。
     *
     * 只能整体读为字符串再解析：该属性是 NODE 类型，实测其所有子路径
     * （`demuxer-cache-state/seekable-ranges` 等）经字符串接口读取一律返回 null。
     *
     * 属性不可用时解析结果为 null → 共享 API 侧表示「该指标不可用」，UI 不画缓存段，不臆造空
     * 列表（与 downloadRateBytesPerSec 同一「能力缺席即隐藏」口径）。
     */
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

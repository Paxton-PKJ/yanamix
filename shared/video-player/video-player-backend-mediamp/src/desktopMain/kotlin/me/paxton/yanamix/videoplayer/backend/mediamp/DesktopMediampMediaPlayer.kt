package me.paxton.yanamix.videoplayer.backend.mediamp

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerScreenshot
import me.paxton.yanamix.videoplayer.api.PlayerScreenshotSupport
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshotSupport
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerStatsOverlayVisibilitySupport
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerSurfacePlatform
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVolumeDefaultPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMaxPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMinPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeState
import me.paxton.yanamix.videoplayer.api.PlayerVolumeSupport
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin
import me.paxton.yanamix.videoplayer.api.VideoEnhancementSupport
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogLevels
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger
import me.paxton.yanamix.videoplayer.api.diagnostics.debug
import me.paxton.yanamix.videoplayer.api.diagnostics.error
import me.paxton.yanamix.videoplayer.api.diagnostics.info
import me.paxton.yanamix.videoplayer.api.diagnostics.warn
import me.paxton.yanamix.videoplayer.api.mpv.DemuxerCacheStateParser
import me.paxton.yanamix.videoplayer.api.mpv.DiskCacheCutoff
import org.openani.mediamp.ExperimentalMediampApi
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.MediampPlayer
import org.openani.mediamp.PlaybackEvent
import org.openani.mediamp.PlaybackException
import org.openani.mediamp.features.NetworkStats
import org.openani.mediamp.features.Screenshots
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
 *
 * ## 缓冲速率（NetworkStats）
 * 公共 `PlayerBufferingState.downloadRateBytesPerSec` 的值只来自上游实验接口 `NetworkStats`（见
 * [mediampNetworkRateOrNull]），不再自行轮询 mpv `cache-speed`：上游内部就是同一个属性，并且它额外
 * 知道「本媒体是不是网络源」——本地文件保持 [NetworkStats.UNKNOWN_SPEED]，映射为公共 null。
 *
 * 订阅按**每次 load 的生命周期**管理，而不是常驻：
 * - 进入新的 Loading 边界前先取消并等待上一媒体的订阅（[cancelNetworkStatsCollector]），清空速率与启用位；
 * - 只有 `setMediaData` 成功返回（上游已在 open 内 reset 过 NetworkStats）之后才启动新订阅，
 *   失败/取消的装载不启动，速率保持 null；
 * - stop / release 同样在各自的终态事件之前停止并清空。
 *
 * 数据竞争的口径：`downloadRateBytesPerSec` / `networkRateActive` 与「读值 + 发射
 * [PlayerEvent.BufferingChanged]」都在 [bufferingMutex] 下；边界清空与边界状态事件在同一把锁内完成，
 * 所以旧媒体的速率要么在边界事件之前完整发出，要么只能读到已清空的 null，不会跨过边界。
 * 锁顺序只有 `commandMutex → bufferingMutex` 与 `commandMutex → statsOverlayMutex`：速率订阅协程只写字段，
 * 永不取 commandMutex；也不在 bufferingMutex 内等待 setMediaData、切状态机线程或 join 订阅任务。
 * 统计 OSD 的抑制/恢复只取 [statsOverlayMutex]（不取 commandMutex），见该字段的说明。
 */
internal class DesktopMediampMediaPlayer(
    internal val mediamp: MediampPlayer,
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
    initialVolumeState: PlayerVolumeState = PlayerVolumeState(),
    private val diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
    private val onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)? = null,
) : MediaPlayer, VideoEnhancementSupport, PlayerScreenshotSupport, PlayerStatsOverlayVisibilitySupport, PlayerSessionSnapshotSupport, PlayerVolumeSupport {
    private val handle: DesktopMpvHandle =
        (mediamp.impl as? DesktopMpvHandle) ?: MpvHandleAdapter(mediamp.impl as MPVHandle)
    private val enhancementController = MpvVideoEnhancementController(handle) { line ->
        diagnosticLogger.debug("Anime4K", line)
        logSink.write(
            rawLevel = MpvLogLevels.INFO,
            prefix = "yanamix/anime4k",
            line = line,
            instanceHandle = 0L,
        )
    }
    private val enhancementExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        reportEnhancementFailure("background", throwable)
    }
    private val enhancementCommandScope = CoroutineScope(
        SupervisorJob() + mediamp.mainDispatcher + enhancementExceptionHandler,
    )

    override val videoEnhancementMode: VideoEnhancementMode
        get() = enhancementController.mode
    private val scopeExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        reportBackgroundScopeFailure(throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + scopeExceptionHandler)
    private val commandMutex = Mutex()

    /**
     * 保护 [transitionTo] 的「读旧值 → 写新值 → 发 StateChanged」：命令路径（持 [commandMutex]）与
     * [observePlayerState]（Default 调度器，不持命令锁）都会调用它，无锁时两者并发读改写会发出 from 与实际
     * 不符、或顺序与写入不符的 StateChanged。锁序：`commandMutex → bufferingMutex → stateMutex`，本锁内只写字段
     * 与发事件，不取其它锁。必须声明在 `init` 之前：`init` 启动的观察协程会立即调用 [transitionTo]。
     */
    private val stateMutex = Mutex()

    /**
     * 保护 [downloadRateBytesPerSec]、[networkRateActive]，以及 [emitBufferingSnapshot] 的
     * 「读值 + 发射 BufferingChanged」。
     *
     * 见类注释「缓冲速率」：边界清空必须与边界状态事件同锁，旧快照才不可能跨过媒体边界。
     * 本锁只做字段读写与事件发射，**不得**包住 setMediaData、状态机线程切换或订阅 join。
     */
    private val bufferingMutex = Mutex()

    /**
     * 当前媒体的下载速率（字节/秒）；null＝该指标不可用（本地文件、上游缺 NetworkStats、尚未启用）。
     * 只在持有 [bufferingMutex] 时读写。
     */
    private var downloadRateBytesPerSec: Long? = null

    /** [networkStatsJob] 是否属于当前媒体：装载成功才置位，装载/停止/释放边界清位。 */
    private var networkRateActive = false

    /** 当前媒体的速率订阅；由 [commandMutex] 下的装载/停止/释放路径管理。 */
    private var networkStatsJob: Job? = null

    /** 当前已提交会话的观察协程组（状态/事件/位置/缓冲/媒体属性/诊断）；会话边界处 cancelAndJoin。 */
    private var sessionObserversJob: Job? = null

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

    // 统一事件可靠性契约：非挂起发射、相邻 PositionChanged/BufferingChanged 原地合并、
    // 关键事件无损按因果序送达，避免在 commandMutex / bufferingMutex / stateMutex 下挂起死锁。
    private val eventHub = MediampEventHub()
    override val events: Flow<PlayerEvent> = eventHub.events

    override fun currentSessionSnapshot(): PlayerSessionSnapshot = eventHub.currentSessionSnapshot()

    @Volatile
    private var currentMedia: PlayerMedia? = null
    @Volatile
    private var session: MediampLoadSession? = null
    @Volatile
    private var activeExternalSubtitleSids: ConcurrentHashMap<String, String> = ConcurrentHashMap()
    private var activeSurfaceHandle: PlayerSurfaceHandle? = null

    /** 上一次装载源的归一化 origin，用于在跨 origin 或无头请求前清空全局 http-header-fields。 */
    private var lastLoadedOrigin: MediampHttpOrigin? = null

    /** 播放意图：play→true，pause→false；stop 不改（见类注释）。 */
    @Volatile
    private var desiredPlaying = false

    /**
     * 单调装载代际门：setMediaData 挂起期间不持有 [commandMutex]，由代际号与关联 `openJob` 区分当前有效
     * 会话/装载与已被取代/中止的旧装载；所有会话级观察协程均绑定到具体代际，旧会话的状态、事件、位置、
     * 缓冲与外挂字幕回调无法跨越会话边界或 `stop()` / `release()`。
     */
    private val loadEpoch = DesktopMediampLoadEpoch()
    override val currentSessionEpoch: Long?
        get() = loadEpoch.current

    /** 测试钩子：在释放 [commandMutex] 之后、进入 `mediamp.setMediaData(...)` 之前注入确定性交错点。 */
    internal var beforeOpenForTest: (suspend (epochId: Long, uri: String) -> Unit)? = null

    /**
     * 保护统计 OSD 的可变位（[statsOverlayVisible] / [statsOverlaySuppressed] / [statsOverlayClosed]）
     * 与两个 native 写入（`osd-font-size` / `osd-msg1`）。
     *
     * ## 为什么与 [commandMutex] 分开
     *
     * 全页锁定的前置 `setStatsOverlaySuppressed` 曾在 [commandMutex] 下，与 [load] 争同一把锁。而 MediaMP 0.5
     * 的 Windows 首次 open 是 surface-dependent：没有渲染环境时 `setMediaData` 一直挂到 redrawer 就绪
     * （≈首帧），期间 `load` 一直持锁。于是「缓冲中点锁定」的抑制只能排在整段 load 之后，锁态要等首帧才发布
     * （用户症状；复现见 `MediampLockDuringLoadSuppressionTest`）。抑制只是两次独立的 mpv 属性写，不改变播放
     * 状态机，也不需要与命令路径串行，故单独用本锁。
     *
     * ## 锁序（唯一方向，绝不反向）
     *
     * `commandMutex → statsOverlayMutex`：[toggleStatsOverlay] 与 [release] 在持 [commandMutex] 时取本锁；
     * [setStatsOverlaySuppressed] **只**取本锁，绝不取 [commandMutex]。因此不会死锁。
     */
    private val statsOverlayMutex = Mutex()

    /** 用户请求的统计 OSD 可见性（设置意图）。只在 [statsOverlayMutex] 下读写。 */
    private var statsOverlayVisible = false

    /** 全页锁定期间的统计 OSD 抑制位；不改变 [statsOverlayVisible]（用户请求）。只在 [statsOverlayMutex] 下读写。 */
    private var statsOverlaySuppressed = false

    /**
     * 关闭门：release 在调用 `mediamp.close()` **之前**、经 [statsOverlayMutex] 置真。此后任何抑制/恢复写一律
     * 拒绝，不再触碰 [handle]。
     *
     * 为什么必须有显式标志而不是复用 `state == Released`：`close()` 提交 Released 后把 native 拆除交给自己的
     * 后台线程，状态观察器与 [release] 的末尾置位都是**异步**的；只看 `state` 会让「close 已开始但状态尚未更新」
     * 的窗口里仍有 writer 写已拆除的 handle。见 [release]。
     */
    private var statsOverlayClosed = false

    /**
     * 保护桌面音量/静音属性读写与释放门 [volumeClosed]。
     *
     * 与 [statsOverlayMutex] 同口径：绝不与 [commandMutex] 合并，保证 [load] 在途期间音量与静音调节
     * 不被慢网 open 阻塞；锁序唯一为 `commandMutex → volumeMutex`（仅 [release] 在持命令锁时立起
     * [volumeClosed]），[setVolumePercent] / [setMuted] 只取本锁，绝不取 [commandMutex]。
     */
    private val volumeMutex = Mutex()
    private var volumeClosed = false
    private val _volumeState = MutableStateFlow(
        PlayerVolumeState(
            volumePercent = initialVolumeState.volumePercent.coerceIn(
                PlayerVolumeMinPercent,
                PlayerVolumeMaxPercent,
            ),
            isMuted = initialVolumeState.isMuted,
        ),
    )
    override val volumeState: StateFlow<PlayerVolumeState> = _volumeState.asStateFlow()

    private fun launchEnhancementCommand(
        operation: String,
        block: () -> Unit,
    ) {
        enhancementCommandScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: IllegalArgumentException) {
                reportEnhancementFailure(operation, error)
            } catch (error: IllegalStateException) {
                reportEnhancementFailure(operation, error)
            } catch (error: IOException) {
                reportEnhancementFailure(operation, error)
            }
        }
    }

    private fun reportEnhancementFailure(operation: String, error: Throwable) {
        val detail = error.message ?: error::class.qualifiedName
        diagnosticLogger.error("Anime4K", "$operation failed: $detail", error)
        logSink.write(
            rawLevel = MpvLogLevels.ERROR,
            prefix = "yanamix/anime4k",
            line = "$operation failed: $detail",
            instanceHandle = 0L,
        )
        if (!isReleased()) {
            val failure = PlayerError.BackendFailure(
                message = "Desktop video enhancement $operation failed.",
                cause = detail,
            )
            val activeEpoch = loadEpoch.current
            if (activeEpoch != null) {
                emitForSession(activeEpoch, MediampSessionEventMapper.actionFailed(activeEpoch, failure))
            } else {
                emitLifecycle(PlayerEvent.ActionFailed(failure))
            }
        }
    }

    internal fun reportBackgroundScopeFailure(error: Throwable) {
        val detail = error.message ?: error::class.qualifiedName
        val message = "uncaught background coroutine failure: $detail"
        val handler = onBackgroundFailure
        if (handler != null) {
            try {
                handler(message, error)
            } catch (_: Throwable) {
                diagnosticLogger.error("DesktopMediamp", message, error)
            }
        } else {
            diagnosticLogger.error("DesktopMediamp", message, error)
        }
        logSink.write(
            rawLevel = MpvLogLevels.ERROR,
            prefix = "yanamix/mediamp",
            line = message,
            instanceHandle = 0L,
        )
        if (!isReleased()) {
            val failure = PlayerError.BackendFailure(
                message = "Desktop MediaMP background coroutine failed.",
                cause = detail,
            )
            val activeEpoch = loadEpoch.current
            if (activeEpoch != null) {
                val taggedError = MediampSessionEventMapper.errorOccurred(activeEpoch, failure)
                if (!emitForSession(activeEpoch, taggedError)) {
                    emitTerminalForSession(activeEpoch, taggedError)
                }
            } else {
                emitLifecycle(PlayerEvent.ErrorOccurred(failure))
            }
        }
    }

    override fun setVideoEnhancementViewport(width: Int, height: Int) {
        launchEnhancementCommand("setViewport") {
            if (!isReleased()) enhancementController.setViewport(width, height)
        }
    }

    override fun setVideoEnhancementVideoSize(width: Int?, height: Int?) {
        launchEnhancementCommand("setVideoSize") {
            if (!isReleased()) enhancementController.setVideoSize(width, height)
        }
    }

    private fun setVideoEnhancementVideoSizeForEpoch(epochId: Long, width: Int?, height: Int?) {
        launchEnhancementCommand("setVideoSize") {
            if (loadEpoch.ownsActive(epochId)) enhancementController.setVideoSize(width, height)
        }
    }

    override fun setVideoEnhancementMode(mode: VideoEnhancementMode) {
        launchEnhancementCommand("setMode") {
            if (!isReleased()) enhancementController.setMode(mode)
        }
    }

    init {
        launchEnhancementCommand("setMode") {
            if (!isReleased()) enhancementController.setMode(enhancementMode)
        }
        launchEnhancementCommand("setVideoSize") {
            if (!isReleased() && loadEpoch.current == null && !loadEpoch.loading) {
                enhancementController.setVideoSize(null, null)
            }
        }
        scope.launch {
            enhancementSettings.collectLatest { settings ->
                if (!isReleased()) {
                    setVideoEnhancementMode(settings.videoEnhancementMode)
                }
            }
        }
        observeExternalIntent()
        observeSpeed()
    }

    /**
     * 在 MediaMP 状态机线程上执行命令。v2 对 play/pause/stopPlayback/seekTo/PlaybackSpeed.set
     * 强制线程约束（违反即抛 IllegalStateException），而宿主的调用点并不都在该线程上。
     */
    private suspend fun <T> onMachineThread(block: () -> T): T =
        withContext(mediamp.mainDispatcher) { block() }


    // ---------------------------------------------------------------- load

    private sealed interface PreparedLoad {
        data class Ready(
            val epochId: Long,
            val media: PlayerMedia,
            val session: MediampLoadSession,
            val mediaData: UriMediaData,
            val openJob: CompletableJob,
        ) : PreparedLoad

        data class Failed(val result: PlayerResult.Failure) : PreparedLoad
    }

    private sealed interface SessionValidation {
        data class Valid(
            val media: PlayerMedia,
            val session: MediampLoadSession,
        ) : SessionValidation

        data class Rejected(val result: PlayerResult.Failure) : SessionValidation
    }

    override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> =
        executeLoad {
            val source = media.sources.firstOrNull()
                ?: run {
                    val endingEpoch = loadEpoch.current
                    currentMedia = null
                    session = null
                    loadEpoch.invalidate()
                    eventHub.endSession()
                    cancelSessionObservers()
                    cancelNetworkStatsCollector()
                    return@executeLoad SessionValidation.Rejected(
                        fail(
                            error = PlayerError.MediaLoadFailed("Media ${media.id} has no playable sources."),
                            sessionEpoch = endingEpoch,
                            allowEndedSession = true,
                        ),
                    )
                }
            val validatedSession = try {
                buildMediampLoadSession(media, source, startPosition)
            } catch (error: IllegalArgumentException) {
                val endingEpoch = loadEpoch.current
                currentMedia = null
                session = null
                lastLoadedOrigin = null
                loadEpoch.invalidate()
                eventHub.endSession()
                cancelSessionObservers()
                cancelNetworkStatsCollector()
                clearMpvHttpHeaderFields()
                return@executeLoad SessionValidation.Rejected(
                    fail(
                        error = PlayerError.MediaLoadFailed("Media ${media.id} failed playback security validation.", error.message),
                        sessionEpoch = endingEpoch,
                        allowEndedSession = true,
                    ),
                )
            }
            setVideoEnhancementVideoSize(
                validatedSession.tracks.video.firstOrNull()?.width,
                validatedSession.tracks.video.firstOrNull()?.height,
            )
            SessionValidation.Valid(media, validatedSession)
        }

    /**
     * 共享的装载路径（首载 / 换集 / 换清晰度）。
     *
     * 分为三阶段：持 [commandMutex] 准备并分配新代际 → 释放锁在代际绑定的 `openJob` 下执行网络阻塞的
     * `mediamp.setMediaData(...)` → 重新持锁并校验代际归属后提交会话、启动本代际观察器与发布终态。
     * 这样并发的 `pause()` / `stop()` / `release()` 或新装载可立即获取 [commandMutex] 并取消旧 `openJob`，
     * 无需等待旧网络打开结束；被取代或取消的旧装载既无法延迟触发 `setMediaData(...)` 覆盖新会话，
     * 也无法通过陈旧观察协程向新会话或停播/释放后注入状态与事件。
     */
    private suspend fun executeLoad(
        prepareSession: suspend () -> SessionValidation,
    ): PlayerResult<Unit> {
        val callerJob = currentCoroutineContext()[Job]
        val prepared = commandMutex.withLock {
            if (isReleased()) return@withLock PreparedLoad.Failed(invalidReleased())
            val validated = when (val validation = prepareSession()) {
                is SessionValidation.Rejected -> return@withLock PreparedLoad.Failed(validation.result)
                is SessionValidation.Valid -> validation
            }
            val media = validated.media
            val newSession = validated.session
            val openJob = Job(callerJob)
            val epochId = loadEpoch.begin(openJob)
            try {
                currentMedia = null
                session = null
                activeExternalSubtitleSids = ConcurrentHashMap()
                // 旧观察协程可能已经通过代际检查，正在发布 StateChanged。等它退出后再切换
                // 总线，避免把旧集的 Playing 计入新集快照。日志边界仍早于 Loading 和 loadfile。
                cancelSessionObservers()
                logSink.beginSession(media.title ?: media.id)
                eventHub.beginSession(epochId)
                // 新媒体＝全新的临时文件预算：mpv 在媒体关闭时删除缓存文件，上一集的用量不该拖累下一集。
                // 若上一集触达上限关闭过落盘，这里需重新开启，否则整个会话只有第一集能用磁盘缓存。
                if (diskCacheCutOff) {
                    diskCacheCutOff = false
                    if (diskCacheFileSizeLimitBytes != null && !handle.setPropertyString("cache-on-disk", "yes")) {
                        diagnosticLogger.warn("DesktopMediamp", "Failed to re-enable cache-on-disk for the new media")
                    }
                }
                cancelNetworkStatsCollector()
                clearNetworkRateAndTransition(PlayerState.Loading, sessionEpoch = epochId)

                // 轨道预选以 mpv 属性形式先行写入（idle 态下 aid/vid/sid 属性对下一次 loadfile 生效）：
                // 显式选择写序数；未选择写回 "auto" 恢复 mpv 默认自动选择，防止上一集的显式选择残留。
                // 外挂字幕无序数，待首帧后经 sub-add 注入（见 observePosition）。
                // 预选失败不阻断装载（文件仍可按 mpv 默认轨道播放），但显式记录，不静默吞掉。
                val selected = newSession.selectedTracks
                applyPreloadTrackProperty("vid", selected.videoTrackId?.let(newSession::mpvVideoId) ?: "auto")
                applyPreloadTrackProperty("aid", selected.audioTrackId?.let(newSession::mpvAudioId) ?: "auto")
                applyPreloadTrackProperty("sid", selected.subtitleTrackId?.let(newSession::mpvSubtitleId) ?: "auto")

                val newOrigin = parseMediampHttpOrigin(newSession.uri)
                if (newSession.httpHeaders.isEmpty() || (lastLoadedOrigin != null && lastLoadedOrigin != newOrigin)) {
                    clearMpvHttpHeaderFields()
                }
                lastLoadedOrigin = newOrigin

                val validatedHeaders = validateDesktopMediampHttpHeaders(newSession.httpHeaders)
                val mediaData = UriMediaData(
                    uri = newSession.uri,
                    headers = validatedHeaders,
                    extraFiles = MediaExtraFiles.EMPTY,
                )
                PreparedLoad.Ready(
                    epochId = epochId,
                    media = media,
                    session = newSession,
                    mediaData = mediaData,
                    openJob = openJob,
                )
            } catch (error: Throwable) {
                if (loadEpoch.invalidateIfCurrent(epochId)) {
                    eventHub.endSession()
                }
                openJob.cancel()
                throw error
            }
        }
        val ready = when (prepared) {
            is PreparedLoad.Failed -> return prepared.result
            is PreparedLoad.Ready -> prepared
        }
        val epochId = ready.epochId
        val media = ready.media
        val newSession = ready.session
        val mediaData = ready.mediaData
        val openJob = ready.openJob

        var setMediaDataReturned = false
        var supersededStopAttempted = false
        try {
            beforeOpenForTest?.invoke(epochId, newSession.uri)
            if (!loadEpoch.owns(epochId)) {
                return supersededLoadFailure(newSession.mediaId)
            }
            // v2 eager open：loadfile 在本调用内完成并挂起到 file-loaded，起播位置与播放意图
            // 作为 open 的一部分原生下发（无帧 0 闪现，无需再写 mpv `start` 选项）。
            // 不持有 commandMutex，但在代际绑定的 openJob 内执行：一旦被新装载 / stop / release 取代，
            // openJob 会被立即取消，阻止陈旧装载再触发或滞留底层 setMediaData。
            withContext(openJob) {
                if (!loadEpoch.owns(epochId)) {
                    throw CancellationException("MediaMP load epoch $epochId was superseded before open.")
                }
                mediamp.setMediaData(
                    mediaData,
                    playWhenReady = desiredPlaying,
                    startPositionMillis = newSession.startPosition?.position?.inWholeMilliseconds ?: 0L,
                )
                setMediaDataReturned = true
            }
            return commandMutex.withLock {
                if (isReleased() || !loadEpoch.owns(epochId)) {
                    // 若底层 setMediaData 忽略取消并在 stop() 之后（无新代际）正常返回，补一次停播避免后台泄漏播放。
                    if (!isReleased() && loadEpoch.current == null) {
                        supersededStopAttempted = true
                        withContext(NonCancellable) {
                            stopSupersededPlaybackLogged()
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    return@withLock supersededLoadFailure(newSession.mediaId)
                }
                currentMedia = media
                session = newSession
                val sessionExternalSids = ConcurrentHashMap<String, String>()
                activeExternalSubtitleSids = sessionExternalSids
                loadEpoch.complete(epochId)
                // setMediaData 已成功返回：上游在 open 内完成过 NetworkStats reset 并按 URI 判定了网络源，
                // 此刻开始订阅才读得到**本媒体**的速率。失败/取消的装载不会走到这里，速率保持边界清空值。
                startNetworkStatsCollector(epochId)
                startSessionObservers(epochId, media, newSession, mediaData, sessionExternalSids)
                // setMediaData 返回即 Ready 已提交（媒体已打开、元数据可读）。播放意图已随 open 下发，
                // 因此这里按意图直接给出终态，无需再补一次 resume（v1 的 loadfile-on-resume 已废除）。
                transitionTo(if (desiredPlaying) PlayerState.Playing else PlayerState.Ready, sessionEpoch = epochId)
                emitForSession(epochId, MediampSessionEventMapper.sourceChanged(epochId, newSession.sourceId))
                emitTracksChanged(epochId, newSession.tracks, newSession.selectedTracks, TrackChangeOrigin.System)
                PlayerResult.Success(Unit)
            }
        } catch (error: CancellationException) {
            // MediaLoadCancellationException（被新装载取代 / 被 stop 中止）或 openJob 被代际门取消也是
            // CancellationException。清理必须在 NonCancellable + commandMutex 下先于 ensureActive() 执行，
            // 且仅当本装载仍持有当前代际时才清装载标志、停止 libmpv 并切 Stopped，避免误伤新代际或已释放实例。
            withContext(NonCancellable) {
                commandMutex.withLock {
                    if (loadEpoch.invalidateIfCurrent(epochId)) {
                        eventHub.endSession()
                        currentMedia = null
                        session = null
                        lastLoadedOrigin = null
                        cancelSessionObservers()
                        cancelNetworkStatsCollector()
                        try {
                            clearMpvHttpHeaderFields()
                            onMachineThread { mediamp.stopPlayback() }
                            clearNetworkRateAndTransition(
                                next = PlayerState.Stopped,
                                sessionEpoch = epochId,
                                allowEndedSession = true,
                            )
                        } catch (cleanupError: Exception) {
                            clearNetworkRateAndTransition(
                                next = PlayerState.Error,
                                sessionEpoch = epochId,
                                allowEndedSession = true,
                            )
                            emitTerminalForSession(
                                epochId,
                                MediampSessionEventMapper.errorOccurred(
                                    epochId,
                                    PlayerError.BackendFailure(
                                        message = "MediaMP could not abort the cancelled load.",
                                        cause = cleanupError.message ?: cleanupError::class.qualifiedName,
                                    ),
                                ),
                            )
                        }
                    } else if (setMediaDataReturned && !supersededStopAttempted && !isReleased() && loadEpoch.current == null) {
                        // 底层 setMediaData 忽略取消并正常返回，但退出 withContext(openJob) 时因 stop() 已取消
                        // openJob 而抛 CancellationException：此时无新代际接管，补一次停播避免后台泄漏播放。
                        supersededStopAttempted = true
                        stopSupersededPlaybackLogged()
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            return supersededLoadFailure(newSession.mediaId, error)
        } catch (error: PlaybackException) {
            return commandMutex.withLock {
                if (!loadEpoch.invalidateIfCurrent(epochId)) {
                    return@withLock supersededLoadFailure(newSession.mediaId, error)
                }
                eventHub.endSession()
                lastLoadedOrigin = null
                clearMpvHttpHeaderFields()
                cancelSessionObservers()
                cancelNetworkStatsCollector()
                fail(
                    error = PlayerError.MediaLoadFailed(
                        message = "MediaMP failed to open media ${newSession.mediaId}.",
                        cause = "${error.code}: ${error.message}",
                    ),
                    sessionEpoch = epochId,
                    allowEndedSession = true,
                )
            }
        } catch (error: Exception) {
            return commandMutex.withLock {
                if (!loadEpoch.invalidateIfCurrent(epochId)) {
                    return@withLock supersededLoadFailure(newSession.mediaId, error)
                }
                eventHub.endSession()
                lastLoadedOrigin = null
                clearMpvHttpHeaderFields()
                cancelSessionObservers()
                cancelNetworkStatsCollector()
                fail(
                    error = PlayerError.MediaLoadFailed(
                        message = "MediaMP failed to open media ${newSession.mediaId}.",
                        cause = error.message ?: error::class.qualifiedName,
                    ),
                    sessionEpoch = epochId,
                    allowEndedSession = true,
                )
            }
        } finally {
            openJob.complete()
        }
    }

    private fun supersededLoadFailure(mediaId: String, cause: Throwable? = null): PlayerResult.Failure =
        actionFailure(
            PlayerError.MediaLoadFailed(
                message = "MediaMP load of $mediaId was superseded or aborted.",
                cause = cause?.let { it.message ?: it::class.qualifiedName },
            ),
        )

    private suspend fun stopSupersededPlaybackLogged() {
        try {
            onMachineThread { mediamp.stopPlayback() }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val detail = error.message ?: error::class.qualifiedName
            diagnosticLogger.warn(
                tag = "DesktopMediamp",
                message = "Failed to stop superseded playback after setMediaData returned: $detail",
                cause = error,
            )
            logSink.write(
                rawLevel = MpvLogLevels.WARN,
                prefix = "yanamix/mediamp",
                line = "failed to stop superseded playback after setMediaData returned: $detail",
                instanceHandle = 0L,
            )
        }
    }

    // ------------------------------------------------------- playback control

    override suspend fun play(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        desiredPlaying = true
        // v2: 无媒体时 play() 是 no-op，意图仍被记住，下一次 load 以 playWhenReady=true 打开。
        onMachineThread { mediamp.play() }
        if (session != null) {
            transitionTo(PlayerState.Playing, sessionEpoch = loadEpoch.current)
        }
        PlayerResult.Success(Unit)
    }

    override suspend fun pause(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        desiredPlaying = false
        onMachineThread { mediamp.pause() }
        transitionTo(PlayerState.Paused, sessionEpoch = loadEpoch.current)
        PlayerResult.Success(Unit)
    }

    override suspend fun stop(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        // 停止前在作废代际前捕获 originEpoch 并同步补发当前有效播放位置，
        // 使事件总线会话快照与订阅者在 Stopped 之前拿到最新位置。
        val endingEpoch = loadEpoch.current
        emitFinalPositionIfActiveLocked()
        // 先清空会话、作废装载代际并停掉旧会话观察协程，再停播：
        // 既取消任何在途 openJob，又避免 stopPlayback 切回 Idle 或延迟回调向 Stopped 之后注入状态/事件。
        session = null
        currentMedia = null
        activeExternalSubtitleSids = ConcurrentHashMap()
        lastLoadedOrigin = null
        loadEpoch.invalidate()
        eventHub.endSession()
        cancelSessionObservers()
        clearMpvHttpHeaderFields()
        // stop 不清 desiredPlaying：唯一的调用方是换集流程（stop→load 下一集，播放意图延续）
        // 与保留的命令链（overlay 已移除 stop 按钮）。
        onMachineThread { mediamp.stopPlayback() }
        // 会话边界：清空速率并停用，且先于 Stopped 事件（见类注释「缓冲速率」）。
        cancelNetworkStatsCollector()
        clearNetworkRateAndTransition(
            next = PlayerState.Stopped,
            sessionEpoch = endingEpoch,
            allowEndedSession = true,
        )
        PlayerResult.Success(Unit)
    }

    override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        session ?: return@withLock actionFailure(
            PlayerError.InvalidState("Cannot seek before media is loaded."),
        )
        onMachineThread { mediamp.seekTo(position.position.inWholeMilliseconds) }
        val activeEpoch = loadEpoch.current
        if (activeEpoch != null) {
            emitForSession(activeEpoch, MediampSessionEventMapper.positionChanged(activeEpoch, position))
        }
        // SeekCompleted 由 MediaMP 的 PlaybackEvent.SeekCompleted 转发（见 observePlaybackEvents），
        // 不再轮询 mpv `seeking` 属性；缓冲态由 state 的 isBuffering 轴统一驱动。
        PlayerResult.Success(Unit)
    }


    // ---------------------------------------------------------- track select

    override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        val activeSession = session ?: return@withLock actionFailure(
            PlayerError.InvalidState("Cannot select an audio track before media is loaded."),
        )
        if (activeSession.tracks.audio.none { it.id == trackId }) {
            return@withLock actionFailure(
                PlayerError.InvalidState("Audio track $trackId is not available in the current source."),
            )
        }
        val nativeAudioCount = mpvNativeTrackCount("audio")
        if (shouldRejectTranscodedTrackSwitch(
                delivery = activeSession.delivery,
                requestedTrackId = trackId,
                negotiatedTrackId = activeSession.negotiatedTracks.audioTrackId,
                availableTrackCount = activeSession.tracks.audio.size,
                nativeTrackCount = nativeAudioCount,
            )
        ) {
            return@withLock actionFailure(
                PlayerError.UnsupportedOperation(
                    "Cannot switch audio track to $trackId on a single-group transcoded stream without renegotiation.",
                ),
            )
        }
        val mpvAudioId = if (activeSession.delivery == PlayerMediaDelivery.Transcoded && nativeAudioCount == 1) {
            "1"
        } else {
            activeSession.mpvAudioId(trackId)
        }
        if (!handle.setPropertyString("aid", mpvAudioId)) {
            return@withLock actionFailure(PlayerError.BackendFailure("mpv rejected audio track selection $trackId."))
        }
        updateSelectedTracksLocked(activeSession, activeSession.selectedTracks.copy(audioTrackId = trackId))
        PlayerResult.Success(Unit)
    }

    override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        val activeSession = session ?: return@withLock actionFailure(
            PlayerError.InvalidState("Cannot select a subtitle track before media is loaded."),
        )
        if (trackId == null) {
            if (!handle.setPropertyString("sid", "no")) {
                return@withLock actionFailure(PlayerError.BackendFailure("mpv rejected disabling subtitles."))
            }
        } else {
            if (activeSession.tracks.subtitles.none { it.id == trackId }) {
                return@withLock actionFailure(
                    PlayerError.InvalidState("Subtitle track $trackId is not available in the current source."),
                )
            }
            val external = activeSession.externalSubtitles.firstOrNull { it.id == trackId }
            val applied = if (external != null) {
                val loadedSid = activeExternalSubtitleSids[trackId]
                if (loadedSid != null) {
                    handle.setPropertyString("sid", loadedSid)
                } else {
                    val externalUrl = external.url?.takeIf { it.isNotBlank() }
                        ?: return@withLock actionFailure(
                            PlayerError.InvalidState("External subtitle track $trackId has no valid URL."),
                        )
                    val beforeTrackIds = readMpvSubtitleTrackIds()
                    addExternalSubtitle(
                        url = externalUrl,
                        sourceUri = activeSession.uri,
                        title = external.displayName ?: trackId,
                        language = external.language,
                        select = true,
                    ).also { added ->
                        if (added) {
                            activeExternalSubtitleSids[trackId] = resolveAssignedExternalSubtitleSid(
                                beforeTrackIds = beforeTrackIds,
                                select = true,
                                activeSession = activeSession,
                                loadedSids = activeExternalSubtitleSids,
                            )
                        }
                    }
                }
            } else {
                handle.setPropertyString("sid", activeSession.mpvSubtitleId(trackId) ?: trackId)
            }
            if (!applied) {
                return@withLock actionFailure(PlayerError.BackendFailure("mpv rejected subtitle selection $trackId."))
            }
        }
        updateSelectedTracksLocked(activeSession, activeSession.selectedTracks.copy(subtitleTrackId = trackId))
        PlayerResult.Success(Unit)
    }

    override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        val activeSession = session ?: return@withLock actionFailure(
            PlayerError.InvalidState("Cannot select a video track before media is loaded."),
        )
        if (activeSession.tracks.video.none { it.id == trackId }) {
            return@withLock actionFailure(
                PlayerError.InvalidState("Video track $trackId is not available in the current source."),
            )
        }
        val nativeVideoCount = mpvNativeTrackCount("video")
        if (shouldRejectTranscodedTrackSwitch(
                delivery = activeSession.delivery,
                requestedTrackId = trackId,
                negotiatedTrackId = activeSession.negotiatedTracks.videoTrackId,
                availableTrackCount = activeSession.tracks.video.size,
                nativeTrackCount = nativeVideoCount,
            )
        ) {
            return@withLock actionFailure(
                PlayerError.UnsupportedOperation(
                    "Cannot switch video track to $trackId on a single-group transcoded stream without renegotiation.",
                ),
            )
        }
        val mpvVideoId = if (activeSession.delivery == PlayerMediaDelivery.Transcoded && nativeVideoCount == 1) {
            "1"
        } else {
            activeSession.mpvVideoId(trackId)
        }
        if (!handle.setPropertyString("vid", mpvVideoId)) {
            return@withLock actionFailure(PlayerError.BackendFailure("mpv rejected video track selection $trackId."))
        }
        updateSelectedTracksLocked(activeSession, activeSession.selectedTracks.copy(videoTrackId = trackId))
        PlayerResult.Success(Unit)
    }

    override suspend fun selectSource(sourceId: String): PlayerResult<Unit> = executeLoad {
        // 前置校验失败时尚未触碰当前媒体，属动作级失败；进入重载后的失败仍由 executeLoad 按装载失败处理。
        val media = currentMedia ?: return@executeLoad SessionValidation.Rejected(
            actionFailure(PlayerError.InvalidState("Cannot select a source before media is loaded.")),
        )
        val source = media.sources.firstOrNull { it.id == sourceId }
            ?: return@executeLoad SessionValidation.Rejected(
                actionFailure(PlayerError.InvalidState("Source $sourceId is not available in the current media.")),
            )
        // 与 backend-mpv 语义一致：换清晰度为整体重载（startPosition=null，从头解码）。
        val validatedSession = try {
            buildMediampLoadSession(media, source, startPosition = null)
        } catch (error: IllegalArgumentException) {
            return@executeLoad SessionValidation.Rejected(
                actionFailure(PlayerError.MediaLoadFailed("Source $sourceId failed playback security validation.", error.message)),
            )
        }
        SessionValidation.Valid(media, validatedSession)
    }

    private suspend fun updateSelectedTracksLocked(
        activeSession: MediampLoadSession,
        selected: SelectedTrackState,
    ) {
        session = activeSession.copy(selectedTracks = selected)
        val activeEpoch = loadEpoch.current ?: return
        emitTracksChanged(activeEpoch, activeSession.tracks, selected, TrackChangeOrigin.User)
    }

    // -------------------------------------------------------------- features

    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        val feature = mediamp.features[MediampPlaybackSpeed.Key]
            ?: return@withLock actionFailure(
                PlayerError.UnsupportedOperation("Playback speed is not supported by this MediaMP runtime."),
            )
        // v2: PlaybackSpeed.set 与其他命令同样受主调度器线程约束。
        onMachineThread { feature.set(speed.rate) }
        PlayerResult.Success(Unit)
    }

    override suspend fun toggleStatsOverlay(): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        if (session == null) {
            return@withLock actionFailure(
                PlayerError.InvalidState("Cannot toggle the stats overlay before media is loaded."),
            )
        }
        // 与 [setStatsOverlaySuppressed] 串行：两者都写 `osd-font-size` / `osd-msg1`，必须互斥（见
        // [statsOverlayMutex]）。本方法已在 commandMutex 内，取 stats 锁即锁序 command → stats，不反向。
        val rejected = statsOverlayMutex.withLock {
            // 字号跟随用户**请求位**（这是用户设置）；正文额外叠加当前抑制态——抑制生效时即便请求打开，
            // 正文仍保持清空，解锁后按请求位恢复。
            val nextVisible = !statsOverlayVisible
            val fontApplied = writeStatsOverlayFontSize(nextVisible)
            val bodyApplied = writeStatsOverlayBody(nextVisible && !statsOverlaySuppressed)
            if (fontApplied && bodyApplied) {
                statsOverlayVisible = nextVisible
                false
            } else {
                true
            }
        }
        if (rejected) {
            // 动作级失败（2026-11 起替代原「与历史一致走 fail()」）：只返回失败，不切 Error、不发 ErrorOccurred。
            return@withLock actionFailure(PlayerError.BackendFailure("mpv rejected the stats overlay OSD update."))
        }
        PlayerResult.Success(Unit)
    }

    // ------------------------------------------------ stats overlay suppression

    /**
     * 临时抑制 native 统计 OSD 的**呈现**，供「全页锁定」使用。见 [PlayerStatsOverlayVisibilitySupport] 的契约。
     *
     * **只取 [statsOverlayMutex]，不取 [commandMutex]**：这样它在 [load] 在途（缓冲中）时**不等待整段 open
     * 完成**——`load` 在 `mediamp.setMediaData` 挂起期间一直持有 [commandMutex]，若本方法也取该锁，就得等到
     * open 结束（≈首帧）才能抑制。改取 stats 锁后，本方法只与同样写 `osd-font-size`/`osd-msg1` 的
     * [toggleStatsOverlay] 串行，二者不交错（见 [statsOverlayMutex] 的说明与 `MediampLockDuringLoadSuppressionTest`）。
     * 此处只描述实现性质，不作任何时长承诺（未做延迟测量）。
     *
     * 抑制**只改统计正文**（`osd-msg1`）：
     * - **不写** `osd-font-size`——字号是用户设置，锁定/解锁切换不得改动它；
     * - 不写任何字幕属性；
     * - `statsOverlayVisible`（用户请求的可见性）保持不变，解除时按它恢复正文。
     *
     * 失败是**局部**结果：不走 [fail]（那会把公共状态切到 [PlayerState.Error]），而是直接返回 Failure，
     * 调用方据此决定是否放弃锁定。**只有写成功后才更新抑制标志**——失败不留半个抑制态。
     *
     * 释放门：release 在 close 之前经本锁置 [statsOverlayClosed]。本方法持锁后先查该位，关闭后一律拒绝写入，
     * 绝不触碰已拆除的 [handle]。
     */
    override suspend fun setStatsOverlaySuppressed(suppressed: Boolean): PlayerResult<Unit> =
        statsOverlayMutex.withLock {
            if (statsOverlayClosed || isReleased()) {
                return@withLock PlayerResult.Failure(
                    PlayerError.InvalidState("Cannot change the stats overlay after the player was released."),
                )
            }
            if (!writeStatsOverlayBody(visible = statsOverlayVisible && !suppressed)) {
                return@withLock PlayerResult.Failure(
                    PlayerError.BackendFailure("mpv rejected the stats overlay OSD update."),
                )
            }
            statsOverlaySuppressed = suppressed
            PlayerResult.Success(Unit)
        }

    /** 把统计字号写进 native（用户请求可见 → 标定字号；否则回默认）。调用方持有 [statsOverlayMutex]。 */
    private fun writeStatsOverlayFontSize(visible: Boolean): Boolean =
        handle.setPropertyString(
            MEDIAMP_OSD_FONT_SIZE_PROPERTY,
            (if (visible) mediampStatsOverlayOsdFontSize() else MEDIAMP_OSD_FONT_SIZE_DEFAULT).toString(),
        )

    /** 把统计**正文**写进 native（可见 → 模板；否则清空）。调用方持有 [statsOverlayMutex]。 */
    private fun writeStatsOverlayBody(visible: Boolean): Boolean =
        handle.setPropertyString(
            MEDIAMP_STATS_OVERLAY_OSD_PROPERTY,
            if (visible) MEDIAMP_STATS_OVERLAY_OSD_TEMPLATE else MEDIAMP_STATS_OVERLAY_OSD_CLEARED,
        )

    // ---------------------------------------------------------------- volume

    override suspend fun setVolumePercent(percent: Int): PlayerResult<Unit> {
        val clamped = percent.coerceIn(PlayerVolumeMinPercent, PlayerVolumeMaxPercent)
        return volumeMutex.withLock {
            if (volumeClosed || isReleased()) {
                return@withLock PlayerResult.Failure(
                    PlayerError.InvalidState("Cannot change volume after the player was released."),
                )
            }
            val applied = try {
                handle.setPropertyString("volume", clamped.toString())
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                return@withLock PlayerResult.Failure(
                    PlayerError.BackendFailure(
                        message = "mpv failed to update volume to $clamped.",
                        cause = error.message ?: error::class.simpleName,
                    ),
                )
            }
            if (!applied) {
                return@withLock PlayerResult.Failure(
                    PlayerError.BackendFailure("mpv rejected volume update to $clamped."),
                )
            }
            _volumeState.value = _volumeState.value.copy(volumePercent = clamped)
            PlayerResult.Success(Unit)
        }
    }

    override suspend fun setMuted(muted: Boolean): PlayerResult<Unit> =
        volumeMutex.withLock {
            if (volumeClosed || isReleased()) {
                return@withLock PlayerResult.Failure(
                    PlayerError.InvalidState("Cannot change mute state after the player was released."),
                )
            }
            val mpvValue = if (muted) "yes" else "no"
            val applied = try {
                handle.setPropertyString("mute", mpvValue)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                return@withLock PlayerResult.Failure(
                    PlayerError.BackendFailure(
                        message = "mpv failed to update mute state to $mpvValue.",
                        cause = error.message ?: error::class.simpleName,
                    ),
                )
            }
            if (!applied) {
                return@withLock PlayerResult.Failure(
                    PlayerError.BackendFailure("mpv rejected mute update to $mpvValue."),
                )
            }
            _volumeState.value = _volumeState.value.copy(isMuted = muted)
            PlayerResult.Success(Unit)
        }

    // ------------------------------------------------------------ screenshot

    /**
     * 截取当前视频帧（PNG 字节 + 实际像素尺寸）。见 [PlayerScreenshotSupport] 的契约。
     *
     * **与 load / stop / release / 其它命令共用 [commandMutex]**：截图必须在「当前媒体与渲染环境都还稳定」
     * 时取，不能与换集或释放并发——否则可能拿到上一集的帧，或在已拆除的渲染环境上读像素。忙时**不排队**：
     * 重复点击由调用方（PlayerRoute）在动作进行中禁用入口解决，这里的串行只保证与命令路径不交错。
     *
     * 失败一律为**局部**结果，绝不走 [fail]（它会把公共状态切到 [PlayerState.Error] 并发出
     * [PlayerEvent.ErrorOccurred]，打断正在播放的画面），也不用 [invalidReleased]（它属于「释放后仍调用
     * 命令链」的语义，截图失败应带自己的原因）。
     */
    override suspend fun captureScreenshot(): PlayerResult<PlayerScreenshot> = commandMutex.withLock {
        if (isReleased()) {
            return@withLock screenshotFailure(
                PlayerError.InvalidState("Cannot capture a screenshot after the player was released."),
            )
        }
        val media = currentMedia
        if (session == null || media == null) {
            return@withLock screenshotFailure(
                PlayerError.InvalidState("Cannot capture a screenshot before a media is loaded."),
            )
        }
        if (media.tracks.video.isEmpty()) {
            return@withLock screenshotFailure(
                PlayerError.InvalidState("The current media ${media.id} has no video track to capture."),
            )
        }
        val feature = mediamp.features[Screenshots.Key]
            ?: return@withLock screenshotFailure(
                PlayerError.UnsupportedOperation(
                    "This MediaMP runtime does not expose the screenshots feature.",
                ),
            )
        // 上游 takeScreenshot 只写文件（且丢弃底层成功位），因此真正结果由 MediampScreenshot 校验得出。
        MediampScreenshot.capture(diagnosticLogger = diagnosticLogger) { path -> feature.takeScreenshot(path) }
    }

    private fun <T> screenshotFailure(error: PlayerError): PlayerResult<T> = PlayerResult.Failure(error)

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
                    error = PlayerError.SurfaceBindingFailed(
                        "MediaMP compose-canvas backend requires DesktopComposeCanvasPlayerSurface " +
                            "(got platform=${descriptor.platform}, host=${descriptor.host}).",
                    ),
                    sessionEpoch = loadEpoch.current,
                )
            }
            // 真正的渲染绑定由视频 Composable（MpvMediampPlayerSurface）在组合生命周期内完成；
            // 这里仅履行 Yanamix 的 surface 协议（SurfaceChanged → 宿主 autoplay 链）。
            val newHandle = PlayerSurfaceHandle("mediamp-compose-canvas")
            activeSurfaceHandle = newHandle
            emitLifecycle(PlayerEvent.SurfaceChanged(newHandle))
            PlayerResult.Success(newHandle)
        }

    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> = commandMutex.withLock {
        if (isReleased()) return@withLock invalidReleased()
        if (activeSurfaceHandle == handle) {
            activeSurfaceHandle = null
        }
        emitLifecycle(PlayerEvent.SurfaceChanged(null))
        PlayerResult.Success(Unit)
    }

    // --------------------------------------------------------------- release

    override suspend fun release(): PlayerResult<Unit> = withContext(NonCancellable) {
        commandMutex.withLock {
            if (isReleased()) return@withLock PlayerResult.Success(Unit)
            emitFinalPositionIfActiveLocked()
            activeSurfaceHandle = null
            currentMedia = null
            session = null
            activeExternalSubtitleSids = ConcurrentHashMap()
            lastLoadedOrigin = null
            loadEpoch.release()
            eventHub.endSession()
            try {
                // 释放边界前置：先停速率订阅并在 bufferingMutex 下清空/停用速率，再停观察协程与 close
                // （见类注释「缓冲速率」：清空先于边界事件）。这里只清字段、不改变公共状态：Released 的发出留在末尾。
                try {
                    try {
                        cancelSessionObservers()
                    } finally {
                        cancelNetworkStatsCollector()
                    }
                } finally {
                    bufferingMutex.withLock {
                        downloadRateBytesPerSec = null
                        networkRateActive = false
                    }
                }
            } finally {
                try {
                    // 统计 OSD 与音量关闭门：在 close 之前经各自锁立起显式关闭位。任何**已进入**
                    // setStatsOverlaySuppressed / setVolumePercent / setMuted 的 native 写会先完成
                    // （本 withLock 与之串行），此后新来的写入一律被拒，不再触碰即将拆除的 handle。
                    try {
                        statsOverlayMutex.withLock { statsOverlayClosed = true }
                    } finally {
                        volumeMutex.withLock { volumeClosed = true }
                    }
                } finally {
                    try {
                        // close 之后不得再访问 handle（native 拆除交给上游后台线程）。因此 close **之前**：
                        // 1. 停掉并等待全部观察协程——缓冲采样、视频诊断与 mediaProperties 收集都会读 handle；
                        //    它们只取 bufferingMutex/stateMutex，从不取 commandMutex，故在此 join 不会死锁；
                        // 2. 停掉增强命令域并等待在途命令，再在状态机线程上恢复增强属性（restore 写 handle）。
                        // 原顺序（close → restore → scope.cancel）会让 restore 与仍在运行的观察协程触碰已关闭的 handle。
                        try {
                            scope.coroutineContext[Job]?.cancelAndJoin()
                        } finally {
                            enhancementCommandScope.coroutineContext[Job]?.cancelAndJoin()
                        }
                        withContext(mediamp.mainDispatcher) {
                            clearMpvHttpHeaderFields()
                            try {
                                enhancementController.restore()
                            } catch (error: IllegalStateException) {
                                // restore 内部对被拒的 shader 移除 check()。实例即将销毁，不能因此跳过 close 泄漏 native 句柄；
                                // 显式记录，不静默吞掉。
                                diagnosticLogger.warn(
                                    tag = "DesktopMediamp",
                                    message = "Video enhancement restore failed before close: ${error.message}",
                                    cause = error,
                                )
                            }
                        }
                    } finally {
                        try {
                            // 本身可在任意线程调用且幂等；仍切 IO 线程，避免宿主主线程承担任何同步部分。
                            withContext(Dispatchers.IO) {
                                mediamp.close()
                            }
                        } finally {
                            // 释放边界状态事件：观察协程已停止，Released 只由这里发出一次。
                            clearNetworkRateAndTransition(PlayerState.Released)
                        }
                    }
                }
            }
            PlayerResult.Success(Unit)
        }
    }

    /** 测试钩子：release 返回后观察协程与增强命令都已结束（不再访问 handle）。 */
    internal fun backgroundWorkStoppedForTest(): Boolean =
        scope.coroutineContext[Job]?.isCompleted == true &&
            enhancementCommandScope.coroutineContext[Job]?.isCompleted == true

    /** 测试钩子：当前是否处于装载窗口内。 */
    internal fun isLoadInProgressForTest(): Boolean = loadEpoch.loading

    // ------------------------------------------------------------- observers

    /**
     * 为已提交的单个会话代际 [epochId] 启动全部会话级观察协程（状态、事件、位置、缓冲、媒体属性、诊断）。
     *
     * 调用方持有 [commandMutex]，且 [loadEpoch.complete] 已执行完毕。使用 [CoroutineStart.UNDISPATCHED]
     * 确保各流的 `drop(1)` / 订阅在释放 [commandMutex] 前即完成挂接；任何后续会话边界（新装载、`stop()`、
     * `release()`）都会先作废代际再 [cancelSessionObservers]，彻底隔离旧会话回调。
     */
    private fun startSessionObservers(
        epochId: Long,
        media: PlayerMedia,
        activeSession: MediampLoadSession,
        activeMediaData: UriMediaData,
        sessionExternalSids: ConcurrentHashMap<String, String>,
    ) {
        sessionObserversJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            observePlayerState(epochId)
            observePlaybackEvents(epochId, media, activeMediaData)
            observePosition(epochId, media, activeSession, sessionExternalSids)
            observeBuffering(epochId)
            observeMediaProperties(epochId)
            if (me.paxton.yanamix.videoplayer.api.diagnostics.DiagnosticPlayerTrace.isEnabled) {
                observeVideoDiagnostics(epochId)
            }
        }
    }

    /**
     * 取消并等待当前会话的全部观察协程结束。调用方持有 [commandMutex]（且不持有 `bufferingMutex`/`stateMutex`）；
     * 观察协程永不取 [commandMutex]，因此 `cancelAndJoin()` 不会死锁。
     */
    private suspend fun cancelSessionObservers() {
        val job = sessionObserversJob ?: return
        job.cancelAndJoin()
        // 等待被调用方取消时，下一条装载命令仍需等同一组观察协程退出。
        sessionObserversJob = null
    }

    /**
     * MediaMP state-v2 → Yanamix 单枚举状态。三正交轴按类注释的规则折叠；
     * 仅在 [epochId] 仍为当前已提交会话时生效，`drop(1)` 跳过提交瞬间已由命令路径发布的快照。
     */
    private fun CoroutineScope.observePlayerState(epochId: Long) {
        launch(start = CoroutineStart.UNDISPATCHED) {
            mediamp.state.drop(1).collect { snapshot ->
                if (!loadEpoch.ownsActive(epochId)) return@collect
                when (snapshot.mediaStatus) {
                    MediaStatus.Idle -> transitionToForEpoch(epochId, PlayerState.Idle)
                    MediaStatus.Opening -> transitionToForEpoch(epochId, PlayerState.Loading)
                    MediaStatus.Ready -> when {
                        snapshot.isBuffering -> transitionToForEpoch(epochId, PlayerState.Buffering)
                        snapshot.playWhenReady -> transitionToForEpoch(epochId, PlayerState.Playing)
                        else -> transitionToForEpoch(epochId, PlayerState.Paused)
                    }
                    // Ended 只表示自然播完（stopPlayback 在 v2 回到 Idle，不再经此），
                    // PlaybackCompleted 事件由 PlaybackEvent.MediaEnded 发出，此处只落状态。
                    MediaStatus.Ended -> transitionToForEpoch(epochId, PlayerState.Completed)
                    is MediaStatus.Error -> transitionToForEpoch(epochId, PlayerState.Error)
                    // Released 终态由 release() 统一发布一次，避免观察协程并发重复发出。
                    MediaStatus.Released -> Unit
                }
            }
        }
    }

    /**
     * MediaMP 的会话级边沿事实（events）。state 是 conflated 快照，会丢边沿；推进会话的信号（播完、
     * seek 完成、播放错误）必须走 events（mediamp spec §5），并严格按 [epochId] 与 [activeMediaData] 隔离。
     */
    private fun CoroutineScope.observePlaybackEvents(
        epochId: Long,
        media: PlayerMedia,
        activeMediaData: UriMediaData,
    ) {
        launch(start = CoroutineStart.UNDISPATCHED) {
            mediamp.events.collect { event ->
                if (!loadEpoch.ownsActive(epochId)) return@collect
                when (event) {
                    is PlaybackEvent.MediaEnded -> {
                        if (event.mediaData === activeMediaData) {
                            emitForEpoch(epochId, MediampSessionEventMapper.playbackCompleted(epochId))
                        }
                    }
                    is PlaybackEvent.SeekCompleted -> {
                        val duration = mediamp.mediaProperties.value?.durationMillis
                            ?.takeIf { it > 0 }?.milliseconds
                            ?: media.duration
                        emitForEpoch(
                            epochId,
                            MediampSessionEventMapper.seekCompleted(
                                epochId,
                                PlayerPosition(event.positionMillis.milliseconds, duration),
                            ),
                        )
                    }
                    is PlaybackEvent.ErrorOccurred -> emitForEpoch(
                        epochId,
                        MediampSessionEventMapper.errorOccurred(
                            epochId,
                            PlayerError.PlaybackFailed(
                                message = "MediaMP playback ended with an error.",
                                cause = "${event.error.code}: ${event.error.message}",
                            ),
                        ),
                    )
                    is PlaybackEvent.ExternalPlayWhenReadyChanged -> Unit
                }
            }
        }
    }

    /**
     * 平台侧（媒体键、音频焦点等）改变了播放意图：同步适配器意图，避免下一次原地换集按陈旧意图续播。
     * 属播放器实例级意图，不受单集会话边界限制，仅在释放后停止。
     */
    private fun observeExternalIntent() {
        scope.launch {
            mediamp.events.collect { event ->
                if (isReleased()) return@collect
                if (event is PlaybackEvent.ExternalPlayWhenReadyChanged) {
                    desiredPlaying = event.value
                }
            }
        }
    }

    private fun CoroutineScope.observePosition(
        epochId: Long,
        media: PlayerMedia,
        activeSession: MediampLoadSession,
        sessionExternalSids: ConcurrentHashMap<String, String>,
    ) {
        launch(start = CoroutineStart.UNDISPATCHED) {
            var firstFrameEmitted = false
            // drop(1)：跳过 StateFlow 的当前值重放（构造时恒 0，或上一会话残留位置）。
            mediamp.currentPositionMillis.drop(1).collect { positionMillis ->
                if (!loadEpoch.ownsActive(epochId)) return@collect
                val duration = mediamp.mediaProperties.value?.durationMillis
                    ?.takeIf { it > 0 }?.milliseconds
                    ?: media.duration
                emitForEpoch(
                    epochId,
                    MediampSessionEventMapper.positionChanged(
                        epochId,
                        PlayerPosition(positionMillis.milliseconds, duration),
                    ),
                )
                // mpv 在文件加载、真正开始解码后才推送 time-pos：本 epoch 的首个位置事件即
                // 「文件已加载 + 首帧已呈现」的最接近可观测信号（MediaMP 占用了 native 事件监听与
                // 渲染回调两个单槽，无法直接订阅 playback-restart；此信号最多晚一帧）。
                // 先发 FirstFrameRendered，让 UI 在视频帧已呈现时立即解除遮罩；外挂字幕的 sub-add
                // 可能触发远程 URL 请求，不能阻塞首帧门控。它仍在 file-loaded 后执行，与 backend-mpv 同序。
                if (!firstFrameEmitted && loadEpoch.ownsActive(epochId)) {
                    firstFrameEmitted = true
                    emitForEpoch(epochId, MediampSessionEventMapper.firstFrameRendered(epochId))
                    applyExternalSubtitlesForSession(epochId, activeSession, sessionExternalSids)
                }
            }
        }
    }

    private fun CoroutineScope.observeMediaProperties(epochId: Long) {
        launch {
            mediamp.mediaProperties.collectLatest { properties ->
                if (!loadEpoch.ownsActive(epochId)) return@collectLatest
                val width = handle.getPropertyString("video-params/w")?.toIntOrNull()
                val height = handle.getPropertyString("video-params/h")?.toIntOrNull()
                if (!loadEpoch.ownsActive(epochId)) return@collectLatest
                setVideoEnhancementVideoSizeForEpoch(epochId, width, height)
                diagnosticLogger.debug(
                    tag = "Anime4K",
                    message = "mediamp-properties=${properties != null} video=${width}x${height}",
                )
            }
        }
    }

    private fun observeSpeed() {
        scope.launch {
            val feature = mediamp.features[MediampPlaybackSpeed.Key] ?: return@launch
            feature.valueFlow.collect { rate ->
                if (!isReleased() && rate > 0f) {
                    emitLifecycle(PlayerEvent.SpeedChanged(PlaybackSpeed(rate)))
                }
            }
        }
    }

    /**
     * 仅统一采集期间：每 2 秒读一次 mpv 的帧率、硬解、VO 与丢帧计数，写入 JFR EngineLog（source=mediamp.props）。
     * 用于区分视频侧丢帧与弹幕/呈现侧显示保持；2 秒是诊断采样分辨率，不是超时或上限，循环随会话观察组结束。
     * 读取条件与 [observeBuffering] 的属性轮询相同；不可用的属性记为 null，不补默认值。
     */
    private fun CoroutineScope.observeVideoDiagnostics(epochId: Long) {
        launch {
            while (currentCoroutineContext().isActive && loadEpoch.ownsActive(epochId)) {
                delay(2_000)
                if (loadEpoch.ownsActive(epochId)) {
                    val message = VIDEO_DIAGNOSTIC_PROPERTIES.joinToString(";") { name -> name + "=" + handle.getPropertyString(name) }
                    me.paxton.yanamix.videoplayer.api.diagnostics.DiagnosticPlayerTrace.engineLog("mediamp.props", "", "info", message)
                }
            }
        }
    }

    /**
     * 缓冲态与缓冲区间/磁盘用量。v2 起缓冲是 state 的正交轴（Buffering feature 的 isBuffering 已废弃并
     * 转发到该轴），因此这里直接取 state.isBuffering，不再订阅该 feature。
     *
     * 下载速率**不在这里**：它来自上游 NetworkStats 流（见类注释），经 [startNetworkStatsCollector]
     * 按媒体订阅后写入 [downloadRateBytesPerSec]。本函数只负责另外两项。
     *
     * 1 秒节奏是 `demuxer-cache-state`（可 seek 的一段或多段区间、临时文件占用）的采样周期：
     * 该属性是 NODE 类型，MediaMP 占用了唯一的 native 监听槽，适配器无法为它单独挂属性变更回调，
     * 只能按固定节奏主动读。它是 UI 刷新节奏，不是超时或重试上限；循环随本代际会话观察组结束。
     */
    private fun CoroutineScope.observeBuffering(epochId: Long) {
        launch(start = CoroutineStart.UNDISPATCHED) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                mediamp.state.drop(1).collect { snapshot ->
                    if (!loadEpoch.ownsActive(epochId)) return@collect
                    emitBufferingSnapshot(epochId, isBuffering = snapshot.isBuffering)
                }
            }
            while (currentCoroutineContext().isActive && loadEpoch.ownsActive(epochId)) {
                delay(1_000)
                if (loadEpoch.ownsActive(epochId)) {
                    emitBufferingSnapshot(epochId, isBuffering = mediamp.state.value.isBuffering)
                }
            }
        }
    }

    /**
     * 启动当前媒体的 NetworkStats 订阅。
     *
     * 调用方持有 `commandMutex`，且 `setMediaData` 已成功返回——上游在 open 内先 reset NetworkStats、
     * 再按 URI 判定媒体是否网络源，只有此刻开始订阅才读得到本媒体的速率。装载失败/被取消不会调用本
     * 方法，速率保持边界清空值 null。
     *
     * 缺 NetworkStats（非 mpv 后端或上游能力变化）时保持 null 并置 `networkRateActive = false`，
     * 不静默替换成别的来源。
     */
    @OptIn(ExperimentalMediampApi::class)
    private suspend fun startNetworkStatsCollector(epochId: Long) {
        val speedFlow = mediamp.features[NetworkStats.Key]?.downloadSpeedBytesPerSecond
        bufferingMutex.withLock {
            downloadRateBytesPerSec = null
            networkRateActive = speedFlow != null
        }
        if (speedFlow == null) return
        networkStatsJob = scope.launch {
            speedFlow.collect { rawSpeed ->
                if (!loadEpoch.ownsActive(epochId)) return@collect
                val rate = mediampNetworkRateOrNull(rawSpeed)
                bufferingMutex.withLock {
                    // 清位后或代际失效后到达的迟样本不得写回：订阅已在边界前 cancelAndJoin，这里是第二道保证。
                    if (loadEpoch.ownsActive(epochId) && networkRateActive) downloadRateBytesPerSec = rate
                }
            }
        }
    }

    /**
     * 停止上一媒体的速率订阅。调用方持有 `commandMutex`；**不得**在持有 [bufferingMutex] 时调用
     * （join 期间订阅协程还需要那把锁写字段）。
     */
    private suspend fun cancelNetworkStatsCollector() {
        val job = networkStatsJob ?: return
        networkStatsJob = null
        job.cancelAndJoin()
    }

    /**
     * 媒体/会话边界：清空速率并停用，与 [next] 状态事件在同一把 [bufferingMutex] 下完成。这样旧快照
     * 要么在边界事件之前完整发出，要么只能读到已清空的 null——不会出现「边界之后仍带上一媒体的值」。
     */
    private suspend fun clearNetworkRateAndTransition(
        next: PlayerState,
        sessionEpoch: Long? = null,
        allowEndedSession: Boolean = false,
    ) {
        bufferingMutex.withLock {
            downloadRateBytesPerSec = null
            networkRateActive = false
            transitionTo(next, sessionEpoch = sessionEpoch, allowEndedSession = allowEndedSession)
        }
    }

    private suspend fun emitBufferingSnapshot(epochId: Long, isBuffering: Boolean) {
        if (!loadEpoch.ownsActive(epochId)) return
        // 一次属性读同时供「缓存区间」与「临时文件上限判定」使用：两者都出自 demuxer-cache-state，
        // 分开读会多一次 JNI 调用且两值可能来自不同时刻。**两个字段用途严格分离**——
        // seekable-ranges 决定显示什么，file-cache-bytes 只用于限制磁盘占用。
        val cacheState = handle.getPropertyString("demuxer-cache-state")
        if (!loadEpoch.ownsActive(epochId)) return
        enforceDiskCacheCutoff(cacheState)
        // 读速率字段与发射在 bufferingMutex 内成对完成：边界清空与边界事件也在同一把锁内，
        // 因此这里读到的值要么完全属于本次媒体边界之前，要么已是被清空后的 null。
        bufferingMutex.withLock {
            if (!loadEpoch.ownsActive(epochId)) return@withLock
            emitForSession(
                epochId,
                MediampSessionEventMapper.bufferingChanged(
                    epochId,
                    PlayerBufferingState(
                        isBuffering = isBuffering,
                        cachedRanges = DemuxerCacheStateParser.parseSeekableRanges(cacheState),
                        downloadRateBytesPerSec = downloadRateBytesPerSec,
                    ),
                ),
            )
        }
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
            diagnosticLogger.info(
                tag = "DesktopMediamp",
                message = "Stopped writing new data to the temporary cache file " +
                    "(file=${used} B, limit=${limit} B, usable disk space=${usable} B, " +
                    "floor=${DiskCacheCutoff.MIN_FREE_SPACE_BYTES} B). Playback continues, " +
                    "already-cached content stays seekable, further caching goes to memory.",
            )
        } else {
            diagnosticLogger.warn(
                tag = "DesktopMediamp",
                message = "Temporary cache limit reached but mpv rejected " +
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
            diagnosticLogger.warn(
                tag = "DesktopMediamp",
                message = "Cannot read free space of $dir: ${error.message}",
                cause = error,
            )
            null
        }
    }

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
    private suspend fun applyExternalSubtitlesForSession(
        epochId: Long,
        activeSession: MediampLoadSession,
        sessionExternalSids: ConcurrentHashMap<String, String>,
    ) {
        val selectedId = session?.takeIf { loadEpoch.ownsActive(epochId) }?.selectedTracks?.subtitleTrackId
            ?: activeSession.selectedTracks.subtitleTrackId
        activeSession.externalSubtitles.forEach { subtitle ->
            if (!loadEpoch.ownsActive(epochId)) return
            if (sessionExternalSids.containsKey(subtitle.id)) return@forEach
            val url = subtitle.url?.takeIf { it.isNotBlank() } ?: return@forEach
            val select = subtitle.id == selectedId
            val beforeTrackIds = readMpvSubtitleTrackIds()
            val accepted = addExternalSubtitle(
                url = url,
                sourceUri = activeSession.uri,
                title = subtitle.displayName ?: subtitle.id,
                language = subtitle.language,
                select = select,
            )
            if (accepted) {
                if (loadEpoch.ownsActive(epochId)) {
                    sessionExternalSids[subtitle.id] = resolveAssignedExternalSubtitleSid(
                        beforeTrackIds = beforeTrackIds,
                        select = select,
                        activeSession = activeSession,
                        loadedSids = sessionExternalSids,
                    )
                }
            } else if (loadEpoch.ownsActive(epochId)) {
                // 原实现忽略返回值，sub-add 被拒完全不留痕。视频照常播放，属动作级失败：发 ActionFailed，不切 Error。
                emitForEpoch(
                    epochId,
                    MediampSessionEventMapper.actionFailed(
                        epochId,
                        PlayerError.BackendFailure("mpv rejected external subtitle ${subtitle.id}."),
                    ),
                )
            }
        }
    }

    private fun mpvNativeTrackCount(mpvTrackType: String): Int {
        val count = handle.getPropertyString("track-list/count")?.toIntOrNull()
        if (count == null || count <= 0) return 1
        var matches = 0
        for (index in 0 until count) {
            if (handle.getPropertyString("track-list/$index/type") == mpvTrackType) {
                matches += 1
            }
        }
        return if (matches > 0) matches else 1
    }

    private fun readMpvSubtitleTrackIds(): Set<String>? {
        val count = handle.getPropertyString("track-list/count")?.toIntOrNull() ?: return null
        if (count < 0) return null
        val ids = LinkedHashSet<String>()
        for (index in 0 until count) {
            if (handle.getPropertyString("track-list/$index/type") == "sub") {
                handle.getPropertyString("track-list/$index/id")?.takeIf { it.isNotBlank() }?.let(ids::add)
            }
        }
        return ids
    }

    private fun resolveAssignedExternalSubtitleSid(
        beforeTrackIds: Set<String>?,
        select: Boolean,
        activeSession: MediampLoadSession,
        loadedSids: Map<String, String>,
    ): String {
        if (beforeTrackIds != null) {
            val afterTrackIds = readMpvSubtitleTrackIds()
            if (afterTrackIds != null) {
                val added = afterTrackIds.firstOrNull { it !in beforeTrackIds }
                if (added != null) return added
            }
        }
        if (select) {
            val activeSid = handle.getPropertyString("sid")
                ?.takeIf { it.isNotBlank() && it != "no" && it != "auto" }
            if (activeSid != null) return activeSid
        }
        val maxEmbeddedOrdinal = activeSession.subtitleOrdinals.values.mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 0
        val maxLoadedSid = loadedSids.values.mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 0
        return (maxOf(maxEmbeddedOrdinal, maxLoadedSid) + 1).toString()
    }

    internal fun addExternalSubtitle(
        url: String,
        sourceUri: String,
        title: String,
        language: String?,
        select: Boolean,
    ): Boolean {
        val sourceTarget = parseDesktopMediampSourceTarget(sourceUri) ?: return false
        if (!isAllowedDesktopExternalSubtitle(url = url, sourceTarget = sourceTarget)) {
            return false
        }
        val args = buildList {
            add("sub-add")
            add(url)
            add(if (select) "select" else "auto")
            add(title)
            language?.let(::add)
        }
        return handle.command(*args.toTypedArray())
    }

    /** 清空 libmpv 全局 http-header-fields，防止会话请求头泄漏到后续跨 origin / 无头请求或残留到拆除期。 */
    private fun clearMpvHttpHeaderFields() {
        handle.setPropertyString("http-header-fields", "")
    }

    /** 装载前的轨道预选属性写入；失败仅记录（mpv 默认自动选轨仍可播放），不阻断装载。 */
    private fun applyPreloadTrackProperty(name: String, value: String) {
        if (!handle.setPropertyString(name, value)) {
            diagnosticLogger.warn(
                tag = "DesktopMediamp",
                message = "Preload track property $name=$value was rejected by mpv",
            )
        }
    }

    // ------------------------------------------------------------------ util

    private fun emitTracksChanged(
        sessionEpoch: Long,
        tracks: PlayerTracks,
        selected: SelectedTrackState,
        origin: TrackChangeOrigin,
    ) {
        emitForSession(
            sessionEpoch,
            MediampSessionEventMapper.tracksChanged(
                originEpoch = sessionEpoch,
                tracks = tracks,
                selected = selected,
                origin = origin,
            ),
        )
    }

    /** 致命失败：公共状态切 Error 并发 ErrorOccurred。只用于装载与 surface 协议失败。 */
    private suspend fun fail(
        error: PlayerError,
        sessionEpoch: Long? = null,
        allowEndedSession: Boolean = false,
    ): PlayerResult.Failure {
        transitionTo(PlayerState.Error, sessionEpoch = sessionEpoch, allowEndedSession = allowEndedSession)
        when {
            sessionEpoch != null && allowEndedSession ->
                emitTerminalForSession(sessionEpoch, MediampSessionEventMapper.errorOccurred(sessionEpoch, error))
            sessionEpoch != null ->
                emitForSession(sessionEpoch, MediampSessionEventMapper.errorOccurred(sessionEpoch, error))
            else -> emitLifecycle(PlayerEvent.ErrorOccurred(error))
        }
        return PlayerResult.Failure(error)
    }

    /**
     * 动作级失败（选轨、外挂字幕、统计层、倍速、seek 及其前置校验）：只返回失败，不改公共状态、不发事件；
     * 调用方据结果提示。截图（[screenshotFailure]）与统计抑制早已是这一语义。见
     * docs/architecture/player-backends.md「动作失败语义」。
     */
    private fun actionFailure(error: PlayerError): PlayerResult.Failure = PlayerResult.Failure(error)

    private suspend fun transitionTo(
        next: PlayerState,
        sessionEpoch: Long? = null,
        allowEndedSession: Boolean = false,
    ) {
        stateMutex.withLock {
            val previous = _state.value
            if (previous == next) return@withLock
            _state.value = next
            when {
                sessionEpoch != null && allowEndedSession ->
                    emitTerminalForSession(sessionEpoch, MediampSessionEventMapper.stateChanged(sessionEpoch, previous, next))
                sessionEpoch != null ->
                    emitForSession(sessionEpoch, MediampSessionEventMapper.stateChanged(sessionEpoch, previous, next))
                else -> emitLifecycle(PlayerEvent.StateChanged(previous, next))
            }
        }
    }

    private suspend fun transitionToForEpoch(epochId: Long, next: PlayerState) {
        stateMutex.withLock {
            if (!loadEpoch.ownsActive(epochId)) return@withLock
            val previous = _state.value
            if (previous == next) return@withLock
            _state.value = next
            emitForSession(epochId, MediampSessionEventMapper.stateChanged(epochId, previous, next))
        }
    }

    private fun emitForEpoch(epochId: Long, event: PlayerEvent) {
        if (!loadEpoch.ownsActive(epochId)) return
        emitForSession(epochId, event)
    }

    private fun emitFinalPositionIfActiveLocked() {
        if (loadEpoch.loading || session == null || isReleased()) return
        val activeEpoch = loadEpoch.current ?: return
        val positionMillis = mediamp.currentPositionMillis.value
        if (positionMillis <= 0L) return
        val duration = mediamp.mediaProperties.value?.durationMillis
            ?.takeIf { it > 0 }?.milliseconds
            ?: currentMedia?.duration
        emitForSession(
            activeEpoch,
            MediampSessionEventMapper.positionChanged(activeEpoch, PlayerPosition(positionMillis.milliseconds, duration)),
        )
    }

    private fun emitForSession(epochId: Long, event: PlayerEvent): Boolean =
        traceEmit(event) { eventHub.emitForSession(epochId, event) }

    private fun emitTerminalForSession(epochId: Long, event: PlayerEvent): Boolean =
        traceEmit(event) { eventHub.emitTerminalForSession(epochId, event) }

    private fun emitLifecycle(event: PlayerEvent) {
        traceEmit(event) { eventHub.emitLifecycle(event) }
    }

    private inline fun <T> traceEmit(event: PlayerEvent, block: () -> T): T {
        val diagnosticId = me.paxton.yanamix.videoplayer.api.diagnostics.DiagnosticPlayerTrace.begin("mediamp.emit", event)
        var completed = false
        return try {
            block().also { completed = true }
        } finally {
            me.paxton.yanamix.videoplayer.api.diagnostics.DiagnosticPlayerTrace.end("mediamp.emit", event, diagnosticId, completed)
        }
    }

    private fun isReleased(): Boolean = loadEpoch.released || _state.value == PlayerState.Released

    private fun invalidReleased(): PlayerResult.Failure = PlayerResult.Failure(
        PlayerError.InvalidState("Cannot use MediaMP player after release."),
    )
}

private val VIDEO_DIAGNOSTIC_PROPERTIES = listOf(
    "container-fps", "estimated-vf-fps", "display-fps", "video-sync", "hwdec-current", "current-vo",
    "video-params/w", "video-params/h", "frame-drop-count", "decoder-frame-drop-count",
    "vo-delayed-frame-count", "mistimed-frame-count", "vsync-jitter", "avsync",
)

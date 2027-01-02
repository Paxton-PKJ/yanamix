package me.paxton.yanamix.feature.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.SeekPreviewProvider
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.pageScopeContextElement
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.PlayerFeedbackBanner
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import me.paxton.yanamix.ui.foundation.i18n.presentPlayerError
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.ui.strings.asString
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshotSupport
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.api.isSessionScoped
import me.paxton.yanamix.videoplayer.ui.PlayerDanmakuIconState
import me.paxton.yanamix.videoplayer.ui.PlayerOverlayInteractionOptions
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockOverlay
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState
import me.paxton.yanamix.videoplayer.ui.VideoPlayerUi
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.resolveAppString

private sealed interface PlayerRouteError {
    data class Domain(val error: DomainError) : PlayerRouteError
    data class Player(val error: PlayerError) : PlayerRouteError
    data class Text(val text: UiText) : PlayerRouteError
}

@Composable
fun PlayerRoute(
    mediaRef: MediaRef,
    resume: Boolean,
    playbackUseCase: PlaybackUseCase,
    playerFactory: MediaPlayerFactory,
    trackSelectionRepository: TrackSelectionRepository,
    danmakuUseCase: DanmakuUseCase,
    danmakuSettingsRepository: DanmakuSettingsRepository,
    danmakuFontStore: DanmakuFontStore,
    playerInteractionSettingsRepository: PlayerInteractionSettingsRepository,
    playerEngineSettingsRepository: PlayerEngineSettingsRepository? = null,
    // 进度条悬停预览缩略图来源。null=宿主未装配该能力 → 悬停只显示时间（零回归）。
    seekPreviewProvider: SeekPreviewProvider? = null,
    appLogger: AppLogger? = null,
    onDanmakuSettingsWriteFailure: ((String, Throwable) -> Unit)? = null,
    danmakuFeedbackNotice: String? = null,
    onDismissDanmakuFeedback: () -> Unit = {},
    onExit: () -> Unit,
    // startPosition：非空时从该位置起播（章节点播），优先于服务端续播位置；null 时沿用原续播逻辑。
    startPosition: kotlin.time.Duration? = null,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    // 播放页 ColorScheme：始终为深色沉浸方案（不受全局模式 / 场景动态主题影响，见 ADR-0031 §4.1），
    // 但强调色（primary/secondary 等着色层）跟随用户调色板种子色——由宿主经 resolveColorScheme(Dark, seed=globalSeed)
    // 派生后下发，使进度条 / 选中高亮 / 错误色等 colorScheme 着色遵守调色板。宿主未下发时回退品牌基础深色
    // DarkColorScheme（seed=null），行为与历史一致（零回归）。见 ADR-0031 §4.1 v1.11。
    colorScheme: ColorScheme = DarkColorScheme,
    // Switches the player to a sibling episode in place: the same MediaPlayer (and its bound surface +
    // fullscreen state) is kept alive and only re-load()ed with the new episode. The episode media id
    // comes from the overlay's PlayerEpisodeContext (opaque to the player layer); the host resolves it
    // against the active server and re-enters playback (resume from history).
    onPlayEpisode: ((MediaRef) -> Unit)? = null,
    // 后端注入的视频画布 Composable（Compose 画布渲染路径，如 MediaMP Render API）。由应用入口按
    // 所选后端下发（backend 选择的唯一装配点），原样透传给 VideoPlayerUi；null=既有平台 surface。
    videoSurface: (@Composable (MediaPlayer, androidx.compose.ui.Modifier) -> Unit)? = null,
    // true only while a ComposeCanvas exit animation retains this route; pause preserves the last frame.
    isExiting: Boolean = false,
    // 页面会话锁态：由 app-shell 持有并下发（一个播放页会话一份，换集/全屏保留、退出重置）。null＝未注入
    // （假数据装配 / 预览）→ 本 route 自持一份 remember 状态，行为等价于「不锁定」。
    // **不得**以 mediaRef 之类媒体身份作 remember key：那样每次换集都会悄悄解锁。
    pageLock: PlayerPageLockState? = null,
    // 宿主应用级退出收尾作用域（如 app-shell 的 dependencies.appScope）：route 退出释放后，后台
    // closingQueue.close() 挂在其子 SupervisorJob 下运行，宿主关闭时统一取消；null（独立预览/测试）时
    // 回退到带显式超时上限的受监督子作用域，避免卡死的关闭协程永久泄漏。
    exitCleanupScope: CoroutineScope? = null,
) {
    val compositionScope = rememberCoroutineScope()
    val routeScope = remember(compositionScope, appLogger) {
        PlayerRouteScope(parent = compositionScope, logger = appLogger)
    }
    // 诊断自动播放场景（仅桌面统一采集显式提供；普通启动为 null）。弹幕层可见性只控制本次 Host 挂载。
    val diagnosticScenario = LocalPlayerDiagnosticScenario.current
    // 注入优先，缺失时自持一份。remember 无 key ⇒ 跨重组稳定；键里没有 mediaRef ⇒ 原地换集不重置锁。
    val lockState = pageLock ?: remember { PlayerPageLockState() }
    // The active media shown by the player UI. Created once and re-load()ed on episode switch, so the
    // surface binding and desktop native fullscreen controller survive the switch (a route teardown
    // would drop native fullscreen while app-shell still believed it was fullscreen, and reloading the
    // whole player produced a visible flash).
    var media by remember { mutableStateOf<PlayerMedia?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var eventBridgeQueue by remember { mutableStateOf<PlayerPlaybackEventQueue?>(null) }
    var error by remember { mutableStateOf<PlayerRouteError?>(null) }
    var reportingNotice by remember { mutableStateOf<UiText?>(null) }
    // 播放器实例创建的代际：仅当 player == null（如原生初始化失败）且用户点击重试时自增，
    // 以便重新执行 playerFactory.createPlayer()；已有播放器实例时的重试只自增 retryGeneration，
    // 避免重建健康实例。
    var playerCreationGeneration by remember { mutableStateOf(0) }
    // 错误页「重试」的代际：自增即让下方媒体生命周期 effect 以相同参数重跑一遍（stop 旧集 → 关旧 bridge →
    // prepare → load），与首次进入走同一路径。重试由用户点击触发，不自动重试、不设次数。
    var retryGeneration by remember { mutableStateOf(0) }
    // True from the moment an episode switch begins (old file stopped) until the new episode's load()
    // returns. Drives the overlay buffering spinner across the prepare() network window, where the
    // player's own state would otherwise read Stopped and show nothing.
    var switching by remember { mutableStateOf(false) }

    // ---------------------------------------------------------------- 自动续播
    // 「自然播完自动续到同剧下一集」的会话资格所有者（见 PlayerAutoNextController）。**不**读锁态：自动续播
    // 是播放业务事件，锁定 UI 的门控不得门控它——这正是用户「锁定时没有自动跳转下一集」的修复点。
    val autoNextController = remember { PlayerAutoNextController() }
    // 播放页错误恢复边界的会话代际门控（见 PlayerSessionErrorGuard）：防止旧会话迟到的 ErrorOccurred、
    // 被取代的 createPlayer() / prepare() / load() 异常以及旧 bridge 挂起后迟到的上报失败覆盖当前活跃会话状态。
    val errorGuard = remember { PlayerSessionErrorGuard() }
    // 采集器是 LaunchedEffect(Unit) 的长生命周期协程，不会随重组重启；若它直接读形参 mediaRef / onPlayEpisode /
    // isExiting，就会把这些**初次组合**的值固化进闭包——第一次续集能对，第二次切集后仍用旧的 ref 拼下一集、
    // 用旧回调导航。故一律经 rememberUpdatedState 取**实时快照**，采集器每次判定都读当前值。
    val currentMediaRef by rememberUpdatedState(mediaRef)
    val currentOnPlayEpisode by rememberUpdatedState(onPlayEpisode)
    val currentIsExiting by rememberUpdatedState(isExiting)
    val currentExitCleanupScope by rememberUpdatedState(exitCleanupScope)

    // 自动续播的一次尝试。只在「本集完成事件的上报已成功」之后由采集器调用；调用内**不再挂起**，故从判定到
    // 导航之间不会被打断（判定与会话作废都在同一组合线程里原子发生）。
    fun tryAutoPlayNext(bridge: PlayerPlaybackEventBridge) {
        // 会话还是当前：本集 bridge 若已被换集替换/关闭，本次完成属旧会话，放弃。
        if (eventBridgeQueue?.bridge !== bridge) return
        // 换集窗口（旧集已停、新集未就绪）内不再续播。
        if (switching) return
        // 页面正在退出：不再起一次导航。
        if (currentIsExiting) return
        // 宿主未注入切集回调（假装配/预览）时不动作；claimCompletion 再据身份/实时 ref/认领闩/有无 next 判定。
        val play = currentOnPlayEpisode ?: return
        val next = autoNextController.claimCompletion(bridge, currentMediaRef) ?: return
        // 与手动切集同一入口：宿主经 App.kt 的 onPlayEpisode 原地 nav.replaceCurrent，复用同一 MediaPlayer/
        // surface/锁态/全屏。claimCompletion 已同步闩住本场会话，同一集重复完成不会再进来。
        play(next)
    }

    // ---------------------------------------------------------------- 截图动作
    // 动作生命周期（忙态 / 在途 job / 局部提示）归 route 所有，但实现收在
    // PlayerScreenshotActionController（见 PlayerScreenshotAction.kt）：后端只提供 capture、平台只提供
    // save，route 只做透明转发。可测试的生命周期规则——重复点击不排队、换集/卸载取消、旧轮次迟到结果
    // 不污染新轮次——都在那个类里。
    val screenshotSaver = rememberPlayerScreenshotSaver(logger = appLogger)
    val screenshotController = remember(routeScope, appLogger) {
        PlayerScreenshotActionController(scope = routeScope, logger = appLogger)
    }
    val screenshotBusy by screenshotController.busy.collectAsState()
    val screenshotNotice by screenshotController.notice.collectAsState()

    // ---------------------------------------------------------------- 页面锁定
    // 锁定前置（取消在途截图 + 抑制 native 统计 OSD）与解除恢复收在 PlayerPageLockController；本 route 只
    // 提供锁态、入口回调与解除按钮。锁定/解除的 UI 呈现都不依赖 error / loading 分支，见下方 Box。
    val lockController = remember(lockState, routeScope, screenshotController, appLogger) {
        PlayerPageLockController(
            lockState = lockState,
            scope = routeScope,
            screenshotController = screenshotController,
            logger = appLogger,
        )
    }
    val lockNotice by lockController.notice.collectAsState()
    // 锁定前置进行中（抑制 native 统计在途）：截图入口据此保持禁用，见 screenshotEnabled / 点击回调。
    val lockTransitioning by lockController.transitioning.collectAsState()
    // route 卸载即释放锁控制器：取消在途 native 任务并拒绝迟到结果（scope 取消是另一道兜底）。
    DisposableEffect(lockController) {
        onDispose { lockController.dispose() }
    }

    // 桌面音量防抖持久化控制器：滑块拖动防抖等待挂在 routeScope，已开始与卸载刷出的持久化
    // 在独立于 routeScope Job 的作用域中串行完成，避免退出取消 routeScope 时丢失最后一次写入。
    val volumePersistenceController = remember(playerInteractionSettingsRepository, routeScope, appLogger) {
        DesktopVolumePersistenceController(
            repository = playerInteractionSettingsRepository,
            scope = routeScope,
            appLogger = appLogger,
        )
    }
    DisposableEffect(volumePersistenceController) {
        onDispose { volumePersistenceController.flushPending() }
    }

    // Player interaction/overlay preferences (gesture toggles, overlay info clusters, long-press speed).
    // Observed live so a change made in the settings subpage takes effect on the open player at once;
    // observeConfig() first-emits the current config, so the overlay never renders with stale defaults.
    // Guarded with remember + Flow.catch so storage/decode failures log sanitized errors and keep
    // PlayerInteractionConfig() as the safe fallback without crashing player composition.
    val interactionConfig by remember(playerInteractionSettingsRepository, appLogger) {
        observePlayerInteractionConfig(playerInteractionSettingsRepository, appLogger)
    }.collectAsState(initial = PlayerInteractionConfig())

    // 悬停预览取图入口：把 provider 绑定到**当前** mediaRef，overlay 只看到 (位置) -> URL?。
    // 绑定在 mediaRef 上是媒体切换隔离的关键：换集后 mediaRef 变化 → 重建 lambda → 旧集的在途
    // 请求即使返回也写不进新集的状态（它捕获的是旧 ref，且 overlay 侧的 LaunchedEffect 已随之重启）。
    val seekPreviewImageUrl: (suspend (kotlin.time.Duration) -> String?)? =
        remember(seekPreviewProvider, mediaRef) {
            seekPreviewProvider?.let { provider ->
                { position -> provider.previewImageUrl(mediaRef, position) }
            }
        }
    // 离开该集（换集 / 退出播放器）时释放其帧索引与不可用闩，避免跨媒体串味与状态泄漏。
    DisposableEffect(seekPreviewProvider, mediaRef) {
        onDispose { seekPreviewProvider?.forget(mediaRef) }
    }

    // Player lifecycle: created once, released on dispose. A single long-lived collector forwards every
    // event to the currently-active session bridge (swapped on each episode switch).
    //
    // 同 media lifecycle：包 withPageScope 使会话关闭/实例释放的告警日志归属「播放器」而非无页面。
    LaunchedEffect(playerCreationGeneration) {
        withPageScope(PlayerPageScope) {
            val creationEpoch = errorGuard.beginPlayerCreation()
            val activePlayer = try {
                playerFactory.createPlayer()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                currentCoroutineContext().ensureActive()
                if (!errorGuard.isCurrentPlayerCreation(creationEpoch)) {
                    return@withPageScope
                }
                appLogger?.log(
                    LogLevel.Error,
                    PlayerRouteLogTag,
                    "播放器实例创建失败: ${throwable.message ?: throwable::class.simpleName}",
                    cause = throwable,
                )
                switching = false
                error = PlayerRouteError.Text(throwable.playerCreationErrorUiText())
                return@withPageScope
            }
            if (!currentCoroutineContext().isActive || !errorGuard.isCurrentPlayerCreation(creationEpoch)) {
                withContext(NonCancellable) {
                    activePlayer.release()
                }
                return@withPageScope
            }
            player = activePlayer
            try {
                activePlayer.events.collect { event ->
                    val queue = eventBridgeQueue
                    val bridge = queue?.bridge
                    // 播放中途后端上报的错误经会话代际门控与事件自身 sessionEpoch 校验后归入 route 级 error 状态，
                    // 使 PlayerPageBody 统一呈现锁态感知的「重试 / 退出播放」恢复边界；旧会话缓冲中迟到的
                    // ErrorOccurred / StateChanged 直接按事件会话身份丢弃，既不污染新界面也不误伤新会话资格。
                    if (event is PlayerEvent.ErrorOccurred) {
                        if (!errorGuard.shouldAcceptPlaybackError(bridge, event.sessionEpoch)) {
                            return@collect
                        }
                        appLogger?.log(
                            LogLevel.Error,
                            PlayerRouteLogTag,
                            "播放过程中发生错误 (${event.error.code}): ${event.error.rawDiagnosticDescription()}",
                        )
                        switching = false
                        error = PlayerRouteError.Player(event.error)
                        if (bridge != null) {
                            autoNextController.invalidateActiveSession(bridge)
                        }
                    }
                    if (queue == null || bridge == null) return@collect
                    // 来源在事件入队时确定：捕获本次事件的会话/源归属，供队列派发前与异步回执返回时复核。
                    val eventOwnership = errorGuard.captureEventOwnership(
                        bridgeIdentity = bridge,
                        eventSessionEpoch = event.sessionEpoch,
                        isSessionScoped = event.isSessionScoped,
                        currentBackendSessionEpoch = activePlayer.currentSessionEpoch,
                    ) ?: return@collect
                    // 非挂起入队到本会话专属有序队列：同时隔离换集前旧会话的迟到事件，并合并高频 PositionChanged，
                    // 避免慢 Emby HTTP 上报阻塞事件采集循环或旧会话事件污染新会话。
                    if (!queue.enqueue(event, eventOwnership)) return@collect
                    // 本场会话**真正进入播放**：激活当前 pending 会话，使其自然完成日后可被认领。同步执行于
                    // 采集步内，使「本会话已播」这一事实不被本事件可能挂起的网络上报推迟。
                    if (event is PlayerEvent.StateChanged && event.to == PlayerState.Playing) {
                        autoNextController.markPlaying(bridge)
                    }
                    // 会话终态事件（stop/error/release）一到即作废本会话的自动续播资格，且必须在网络上报之前：
                    // 这样即便随后有一个**迟到**的 PlaybackCompleted（其上报入口会因 terminalReported 已置位而
                    // 直接返回 no-op Success），也因会话已作废而不放行——stop/error 后的迟到完成不得重启续播。
                    // 自然播完的 Completed **不**作废：那正是要放行的一种终态。
                    if (event.endsAutoNextEligibility()) {
                        autoNextController.invalidateActiveSession(bridge)
                    }
                }
            } finally {
                val closingQueue = eventBridgeQueue
                eventBridgeQueue = null
                errorGuard.invalidateMediaSession(activePlayer.currentSessionEpoch)
                cleanupPlayerRouteOnExit(
                    activePlayer = activePlayer,
                    closingQueue = closingQueue,
                    appLogger = appLogger,
                    diagnosticScenario = diagnosticScenario,
                    exitCleanupScope = currentExitCleanupScope,
                )
            }
        }
    }

    // Media lifecycle: on first entry and on every episode switch, close the previous session bridge,
    // prepare the next episode, and re-load() it on the existing player. The previous mpv file is
    // replaced in place (loadfile ... replace); no surface rebind, no fullscreen reset.
    //
    // 整体包 withPageScope(PlayerPageScope)：本效果里的 prepare() 会走 datasource.details()（取剧集/季/集
    // 列表），而 LaunchedEffect 用的是**组合作用域**、不是弹幕控制器那个已绑定页面归属的 scope，故这些日志
    // 原先 pageScope 为空、在查看器里回退显示成域标签「媒体库」——用户只在详情页与播放器之间切换却看到
    // 「媒体库」的操作节点，正是此因（ADR-0048 决策 18 声称「播放上报一处覆盖全部路径」时漏了 prepare
    // 这条**取数**路径：决策 18 只包了 PlayerPlaybackEventBridge 的上报入口）。
    // 组合时捕获**稳定局部**，effect 内只读它、不再读动态委托 `player`：否则 player 由 null 变为实例时，
    // 以 null 为 key 启动的那次 effect 会读到**后来**的非 null player 而先跑一遍 prepare/load，紧接着 key 变化
    // 又重启一遍——双重 prepare 且中途误停刚加载好的本集。夹具不再用人工挂起掩盖这一点（见 PlayerRouteAutoNextTest）。
    val mediaLifecyclePlayer = player
    LaunchedEffect(mediaRef, resume, startPosition, mediaLifecyclePlayer, isExiting, retryGeneration) {
        // 任意一场新媒体生命周期开始（换集 / 续播参数变化 / player 就绪 / 退出）即同步作废旧会话的自动续播
        // 资格与错误归属：这样即便旧集的完成上报正挂起、或旧会话有迟到 ErrorOccurred，都不会污染新会话。
        autoNextController.invalidate()
        errorGuard.invalidateMediaSession(mediaLifecyclePlayer?.currentSessionEpoch)
        val activePlayer = mediaLifecyclePlayer ?: return@LaunchedEffect
        if (isExiting) return@LaunchedEffect
        // 早退分支不记日志，故放在 withPageScope 之外——避免为两个 return 把整段包进嵌套 lambda。
        withPageScope(PlayerPageScope) {
            val sessionEpoch = errorGuard.beginMediaSession(activePlayer.currentSessionEpoch)
            error = null
            reportingNotice = null
            // On an episode switch the previous episode is already loaded: stop it immediately so it does
            // not keep playing through the prepare() network window, and raise the switching flag so the
            // overlay shows the buffering spinner the whole time. The first entry (no media yet) skips this.
            val isSwitch = media != null
            if (isSwitch) {
                switching = true
                try {
                    activePlayer.stop()
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    currentCoroutineContext().ensureActive()
                    appLogger?.log(
                        LogLevel.Warning,
                        PlayerRouteLogTag,
                        "切换剧集时停止旧播放失败: ${throwable.message ?: throwable::class.simpleName}",
                        cause = throwable,
                    )
                }
            }
            // Closing the bridge reports the outgoing episode's stop and clears the active session, so the
            // upcoming prepare() starts a fresh session without double-reporting.
            val previousQueue = eventBridgeQueue
            eventBridgeQueue = null
            val outgoingSnapshot = (activePlayer as? PlayerSessionSnapshotSupport)?.currentSessionSnapshot()
            if (previousQueue != null) {
                closeQueueSafely(
                    queue = previousQueue,
                    sessionSnapshot = outgoingSnapshot,
                    appLogger = appLogger,
                    logPrefix = "切换剧集时旧播放会话关闭",
                )
            }
            if (!errorGuard.isCurrentMediaSession(sessionEpoch)) return@withPageScope
            try {
                when (val result = playbackUseCase.prepare(PlaybackPrepareRequest(mediaRef, resume))) {
                    is DomainResult.Success -> {
                        if (!errorGuard.isCurrentMediaSession(sessionEpoch)) return@withPageScope
                        val pb = result.value
                        // 旧会话 stop 上报失败：新会话照常开始（见 PreparedPlayback.replacedSessionStopFailure），只记录。
                        pb.replacedSessionStopFailure?.let { stopFailure ->
                            appLogger?.log(
                                LogLevel.Warning,
                                PlayerRouteLogTag,
                                "替换播放会话时旧会话停止上报失败: ${stopFailure.message}",
                            )
                        }
                        // Publish the new episode's media and session bridge BEFORE load(). The UI keeps a
                        // rememberUpdatedState(media); publishing first ensures that snapshot already holds the
                        // new episode when the collector resets per-episode state on StateChanged→Loading (which
                        // load() emits). The bridge is set first too, so load's start events report to the new
                        // session.
                        val snapshotSupport = activePlayer as? PlayerSessionSnapshotSupport
                        val preLoadSessionEpoch = snapshotSupport?.currentSessionSnapshot()?.sessionEpoch
                        val newBridge = PlayerPlaybackEventBridge(
                            playbackUseCase = playbackUseCase,
                            session = pb.session,
                            ref = mediaRef,
                            trackSelectionRepository = trackSelectionRepository,
                            initialPosition = pb.resumePosition?.position ?: kotlin.time.Duration.ZERO,
                        )
                        val newQueue = PlayerPlaybackEventQueue(
                            bridge = newBridge,
                            scope = routeScope,
                            awaitingSessionStart = isSwitch,
                            supersededSessionEpoch = preLoadSessionEpoch,
                            shouldDispatchEvent = { _, ownership ->
                                ownership == null || errorGuard.shouldAcceptBridgeResult(
                                    ownership = ownership,
                                    currentBackendSessionEpoch = activePlayer.currentSessionEpoch,
                                )
                            },
                            onEventOutcome = { bridge, event, outcome, ownership ->
                                // 回执返回后再次核对事件入队时捕获的会话/源归属：同集换源复用同一 bridge，
                                // 旧源已排队或在途的回执不得再触发续播、覆盖错误或作废新源资格。
                                if (
                                    ownership != null &&
                                    !errorGuard.shouldAcceptBridgeResult(
                                        ownership = ownership,
                                        currentBackendSessionEpoch = activePlayer.currentSessionEpoch,
                                    )
                                ) {
                                    return@PlayerPlaybackEventQueue
                                }
                                when (val eventResult = outcome.result) {
                                    // 上报成功后，仅当本事件是「自然播完」且本次确实执行了完成上报（非 terminalReported no-op）
                                    // 时才考虑自动续播：先走完上报（成功）才允许导航；失败走非破坏性局部提示，不假成功、不导航、不卸载视频。
                                    is DomainResult.Success -> if (
                                        event is PlayerEvent.PlaybackCompleted && outcome.completionReported
                                    ) {
                                        tryAutoPlayNext(bridge)
                                    }
                                    is DomainResult.Failure -> {
                                        if (eventBridgeQueue?.bridge === bridge) {
                                            val domainError = eventResult.error
                                            appLogger?.log(
                                                level = LogLevel.Warning,
                                                tag = PlayerRouteLogTag,
                                                message = playbackReportingFailureLogMessage(event, domainError),
                                                context = LogContext(domain = LogDomain.Playback),
                                            )
                                            reportingNotice = domainError.toReportingNoticeUiText()
                                        }
                                        // 完成上报失败：同步作废**本 bridge 身份**的续播资格（保留局部提示但不卸载视频）。否则下一次
                                        // **重复**的 PlaybackCompleted 会走上方 no-op Success 分支并被 claim 放行，把「失败不
                                        // 导航」变成「失败后重复事件导航」。按身份作废——只清这一场，绝不误伤此后新建的会话。
                                        if (event is PlayerEvent.PlaybackCompleted) {
                                            autoNextController.invalidateSession(bridge)
                                        }
                                    }
                                }
                            },
                            onWorkerFailure = { event, error ->
                                logSanitizedPlaybackQueueWorkerFailure(appLogger, event, error)
                            },
                        )
                        eventBridgeQueue = newQueue
                        media = pb.media
                        if (!errorGuard.markSessionLoading(sessionEpoch, newBridge)) {
                            if (eventBridgeQueue === newQueue) {
                                eventBridgeQueue = null
                                closeQueueSafely(newQueue, sessionSnapshot = null, appLogger = appLogger)
                            }
                            return@withPageScope
                        }
                        // 建立本场会话的自动续播资格：身份＝本集 bridge，ref＝本集，next＝本集同剧下一集（无则
                        // null）。load 失败会在下方 invalidate，使该代际不被放行。
                        autoNextController.beginSession(
                            identity = newBridge,
                            ref = mediaRef,
                            next = pb.media.episodeContext?.next
                                ?.let { next -> MediaRef(mediaRef.serverId, MediaId(next.id)) },
                        )
                        // Fold the start position into load() (mpv start= option) instead of a post-load seek,
                        // so playback begins at the target position with no frame-0 flash — on both first
                        // entry and an in-place switch. 章节点播：startPosition 参数非空时优先，覆盖服务端续播位置；
                        // null 时沿用 prepare 返回的 resumePosition（原续播逻辑）。
                        val loadStartPosition = (startPosition ?: pb.resumePosition?.position)
                            ?.let { PlayerPosition(it, pb.media.duration) }
                        val loadResult = activePlayer.load(pb.media, loadStartPosition)
                        if (!errorGuard.isCurrentMediaSession(sessionEpoch)) return@withPageScope
                        when (loadResult) {
                            is PlayerResult.Success -> {
                                // 使用实际后端快照的 epoch 绑定队列（区分于事件上可能未打标的双 null 兼容）。
                                if (eventBridgeQueue === newQueue) {
                                    snapshotSupport?.currentSessionSnapshot()?.sessionEpoch?.let { loadedEpoch ->
                                        newQueue.bindSessionEpoch(loadedEpoch)
                                    }
                                }
                                errorGuard.markSessionActive(
                                    epoch = sessionEpoch,
                                    identity = newBridge,
                                    backendSessionEpoch = activePlayer.currentSessionEpoch,
                                )
                            }
                            is PlayerResult.Failure -> {
                                if (eventBridgeQueue === newQueue) {
                                    eventBridgeQueue = null
                                    closeQueueSafely(newQueue, sessionSnapshot = null, appLogger = appLogger)
                                }
                                errorGuard.markSessionFailed(sessionEpoch)
                                appLogger?.log(
                                    LogLevel.Error,
                                    PlayerRouteLogTag,
                                    "媒体加载失败 (${loadResult.error.code}): ${loadResult.error.rawDiagnosticDescription()}",
                                )
                                error = PlayerRouteError.Player(loadResult.error)
                                // load 失败：本会话**确定性**失败，无条件按本 bridge 身份作废——即便此刻仍 pending
                                // 也要作废，且不得被随后（若有）的 Playing 复活。按身份而非无条件清空：不误伤此后新会话。
                                autoNextController.invalidateSession(newBridge)
                            }
                        }
                        switching = false
                    }
                    is DomainResult.Failure -> {
                        if (!errorGuard.isCurrentMediaSession(sessionEpoch)) return@withPageScope
                        errorGuard.markSessionFailed(sessionEpoch)
                        switching = false
                        error = PlayerRouteError.Domain(result.error)
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                currentCoroutineContext().ensureActive()
                if (!errorGuard.isCurrentMediaSession(sessionEpoch)) return@withPageScope
                appLogger?.log(
                    LogLevel.Error,
                    PlayerRouteLogTag,
                    "播放会话准备或加载失败: ${throwable.message ?: throwable::class.simpleName}",
                    cause = throwable,
                )
                val failedQueue = eventBridgeQueue
                if (failedQueue != null) {
                    eventBridgeQueue = null
                    closeQueueSafely(failedQueue, sessionSnapshot = null, appLogger = appLogger)
                    autoNextController.invalidateSession(failedQueue.bridge)
                }
                errorGuard.markSessionFailed(sessionEpoch)
                switching = false
                error = PlayerRouteError.Text(throwable.playbackSessionErrorUiText())
            }
        }
    }

    // 平台前后台生命周期观察：Android Activity 进入 ON_STOP（且非配置变更）时立即暂停当前活跃播放器
    // （包含 Loading 期间清除 desiredPlaying 意图），回到前台不自动恢复；Desktop 侧为空实现。
    ObservePlatformPlaybackLifecycle(
        onBackground = {
            val activePlayer = player ?: return@ObservePlatformPlaybackLifecycle
            if (!shouldPausePlayerForBackground(activePlayer.state.value)) return@ObservePlatformPlaybackLifecycle
            routeScope.launch(start = CoroutineStart.UNDISPATCHED) {
                withPageScope(PlayerPageScope) {
                    pausePlayerForBackground(activePlayer, appLogger)
                }
            }
        },
    )

    LaunchedEffect(isExiting, mediaLifecyclePlayer) {
        if (isExiting) {
            // 开始退出即取消在途锁定前置：退出动画期间 route 被保留，晚返回的 native 抑制不得再置锁。
            lockController.onExit()
            // 同 media 生命周期：读组合期捕获的稳定局部，避免 body 与 key 读到不同的 player 快照。
            mediaLifecyclePlayer?.let { activePlayer -> pausePlayerForExit(activePlayer, appLogger) }
        } else {
            // 退出动画被中止、同一 route 槽位重新活跃（isExiting 回到 false）：显式恢复活跃，否则 onExit 置的
            // exiting=true 会让该 controller 永久拒绝再次锁定。onActive 自身是幂等的（仅在 exiting=true 时动作）。
            lockController.onActive()
        }
    }

    // 换集（mediaRef 变）、开始退出（isExiting）都取消在途截图动作并清掉旧提示：旧集的截图结果或失败
    // 不应出现在新集的界面上。route 卸载由 rememberCoroutineScope 的取消覆盖同一条路径。
    LaunchedEffect(mediaRef, isExiting) {
        screenshotController.cancelActive()
        lockController.dismissNotice()
        reportingNotice = null
    }

    fun exitPlayer() {
        reportingNotice = null
        // 导航与退出动画必须立即响应点击；session close 可能包含服务端 stop/report IO，不能成为 UI
        // 退出的前置门。route 卸载会取消上方 player LaunchedEffect，其 finally 已在 NonCancellable 中
        // 严格执行 eventBridge.close() + player.release()，因此提前导航不会丢失关闭上报或 native 释放。
        onExit()
    }

    fun retryPlayback() {
        error = null
        reportingNotice = null
        errorGuard.invalidateMediaSession(player?.currentSessionEpoch)
        if (player == null) {
            playerCreationGeneration += 1
        } else {
            retryGeneration += 1
        }
    }

    suspend fun selectSourceControlled(sourceId: String): PlayerResult<Unit> {
        val activePlayer = player ?: return PlayerResult.Failure(
            PlayerError.InvalidState("Cannot select a source before player is ready."),
        )
        val activeQueue = eventBridgeQueue ?: return PlayerResult.Failure(
            PlayerError.InvalidState("Cannot select a source before media is loaded."),
        )
        val activeBridge = activeQueue.bridge
        val snapshotSupport = activePlayer as? PlayerSessionSnapshotSupport
        val beforeBackendEpoch = activePlayer.currentSessionEpoch
        val beforeSnapshotEpoch = snapshotSupport?.currentSessionSnapshot()?.sessionEpoch
        val switchToken = errorGuard.beginSourceSwitch(activeBridge)
            ?: return PlayerResult.Failure(
                PlayerError.InvalidState("Cannot select a source while session is not active."),
            )
        val result = try {
            activePlayer.selectSource(sourceId)
        } catch (cancellation: CancellationException) {
            errorGuard.cancelSourceSwitch(switchToken)
            throw cancellation
        } catch (throwable: Throwable) {
            currentCoroutineContext().ensureActive()
            val afterBackendEpoch = activePlayer.currentSessionEpoch
            val afterSnapshotEpoch = snapshotSupport?.currentSessionSnapshot()?.sessionEpoch
            val enteredReload = didSourceSwitchEnterReload(
                beforeBackendEpoch = beforeBackendEpoch,
                afterBackendEpoch = afterBackendEpoch,
                beforeSnapshotEpoch = beforeSnapshotEpoch,
                afterSnapshotEpoch = afterSnapshotEpoch,
                playerState = activePlayer.state.value,
            )
            if (enteredReload) {
                if (errorGuard.failSourceSwitch(switchToken, afterBackendEpoch)) {
                    switching = false
                    autoNextController.invalidateActiveSession(activeBridge)
                    error = PlayerRouteError.Text(throwable.playbackSessionErrorUiText())
                }
            } else {
                errorGuard.cancelSourceSwitch(switchToken)
            }
            return PlayerResult.Failure(
                PlayerError.BackendFailure(throwable.playbackSessionErrorMessage()),
            )
        }
        val afterBackendEpoch = activePlayer.currentSessionEpoch
        val afterSnapshotEpoch = snapshotSupport?.currentSessionSnapshot()?.sessionEpoch
        return when (result) {
            is PlayerResult.Success -> {
                val completed = errorGuard.completeSourceSwitch(switchToken, afterBackendEpoch)
                if (completed && eventBridgeQueue === activeQueue) {
                    afterSnapshotEpoch?.let { activeQueue.bindSessionEpoch(it) }
                }
                result
            }
            is PlayerResult.Failure -> {
                val enteredReload = didSourceSwitchEnterReload(
                    beforeBackendEpoch = beforeBackendEpoch,
                    afterBackendEpoch = afterBackendEpoch,
                    beforeSnapshotEpoch = beforeSnapshotEpoch,
                    afterSnapshotEpoch = afterSnapshotEpoch,
                    playerState = activePlayer.state.value,
                )
                if (enteredReload) {
                    if (errorGuard.failSourceSwitch(switchToken, afterBackendEpoch)) {
                        switching = false
                        autoNextController.invalidateActiveSession(activeBridge)
                        appLogger?.log(
                            LogLevel.Error,
                            PlayerRouteLogTag,
                            "切换播放源失败 (${result.error.code}): ${result.error.rawDiagnosticDescription()}",
                        )
                        error = PlayerRouteError.Player(result.error)
                    }
                } else {
                    errorGuard.cancelSourceSwitch(switchToken)
                }
                result
            }
        }
    }

    var diagnosticDanmakuVisible by remember { mutableStateOf(true) }
    var diagnosticStrokeOff by remember { mutableStateOf(diagnosticScenario?.danmakuStrokeOff == true) }
    val currentExit by rememberUpdatedState(onExit)

    val danmakuController = if (player != null) {
        rememberPlayerDanmakuController(
            player = player!!,
            media = media,
            mediaRef = mediaRef,
            danmakuUseCase = danmakuUseCase,
            settingsRepository = danmakuSettingsRepository,
            danmakuFontStore = danmakuFontStore,
            logger = appLogger,
            diagnosticStrokeOff = diagnosticStrokeOff,
            onSettingsWriteFailure = onDanmakuSettingsWriteFailure,
            shouldAcceptEvent = { event ->
                errorGuard.shouldAcceptSessionEvent(
                    bridgeIdentity = eventBridgeQueue?.bridge,
                    eventSessionEpoch = event.sessionEpoch,
                    isSessionScoped = event.isSessionScoped,
                    currentBackendSessionEpoch = player?.currentSessionEpoch,
                )
            },
        )
    } else {
        null
    }

    if (diagnosticScenario != null) {
        val scenarioPlayer = player
        val panelState = danmakuController?.panelState
        LaunchedEffect(diagnosticScenario, scenarioPlayer, panelState != null) {
            if (scenarioPlayer == null || panelState == null) return@LaunchedEffect
            val readiness = ScenarioDanmakuReadiness(
                enabled = { panelState.config.enabled },
                loadedCount = { panelState.currentDanmakuCount },
                loadFailure = { panelState.loadFailure?.message },
            )
            val failure = runPlayerDiagnosticScenario(
                scenario = diagnosticScenario,
                player = scenarioPlayer,
                danmaku = readiness,
                awaitDanmakuReady = {
                    snapshotFlow { readiness.loadedCount() != null || readiness.loadFailure() != null }.first { it }
                },
                setDanmakuVisible = { diagnosticDanmakuVisible = it },
                setStrokeOff = { diagnosticStrokeOff = it },
                awaitFrames = { repeat(2) { withFrameNanos { } } },
            )
            diagnosticScenario.finished(failure)
            currentExit()
        }
    }

    val activePlayerState by remember(player) {
        player?.state ?: MutableStateFlow<PlayerState?>(null)
    }.collectAsState()
    // 播放页强制深色（沉浸式），不受全局主题模式 / 场景动态主题影响，退出播放页自然恢复外层主题。
    // colorScheme 由宿主下发：始终为深色方案，但强调色跟随用户调色板种子色（见形参注释与 ADR-0031 §4.1 v1.11）。
    YanamixTheme(colorScheme = colorScheme) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            val displayLanguage = LocalAppDisplayLanguage.current
            val errorMessage = when (val currentError = error) {
                is PlayerRouteError.Domain -> presentDomainError(currentError.error, displayLanguage)
                is PlayerRouteError.Player -> presentPlayerError(currentError.error, displayLanguage)
                is PlayerRouteError.Text -> currentError.text.asString()
                null -> null
            }
            PlayerPageLockFrame(
                lockState = lockState,
                onUnlock = { lockController.requestUnlock() },
                hideCursorWhenHidden = activePlayerState == PlayerState.Playing,
            ) {
                PlayerPageBody(
                    locked = lockState.isLocked,
                    error = errorMessage,
                    // 「重试」在无播放器实例时重新创建实例，已有实例时重新走 prepare + load；退出另给显式入口——
                    // 桌面全屏时错误页没有其他返回路径，不能因为重试不再退出就把用户困在错误页。
                    onRetry = { retryPlayback() },
                    onExit = { exitPlayer() },
                    loadingMessage = playerLoadingMessage(),
                    hasVideo = player != null && media != null,
                ) {
                    VideoPlayerUi(
                        player = player!!,
                        media = media!!,
                        onExit = { exitPlayer() },
                        onRetry = { retryPlayback() },
                        onSelectSource = { sourceId -> selectSourceControlled(sourceId) },
                        isFullscreen = isFullscreen,
                        onToggleFullscreen = onToggleFullscreen,
                        loadingOverride = switching,
                        // 双重门控：后端实现了截图能力 + 平台有保存能力 + 当前媒体有视频轨。任缺其一
                        // 入口整条不出现（经典 mpv / Android 当前后端都走这条）。
                        onScreenshot = if (
                            canOfferPlayerScreenshot(player, screenshotSaver, media)
                        ) {
                            {
                                // 执行期门控：读 lockController 的**实时**值（transitioning.value）与锁态当前
                                // 值，而非上面 collectAsState 的重组快照——从「按钮被点到」到「回调执行」之间
                                // 锁态可能已翻转（抑制 native 统计在途），过期快照会误放行一次截图，导致锁定后
                                // 仍写出截图、穿透锁态。这里调用的 canStartScreenshot() 是生产判定入口，
                                // 其内部正是读 _transitioning.value 与 lockState 当前值。
                                if (lockController.canStartScreenshot()) {
                                    val activePlayer = player
                                    val activeSaver = screenshotSaver
                                    if (activePlayer != null && activeSaver != null) {
                                        screenshotController.start(
                                            player = activePlayer,
                                            saver = activeSaver,
                                            suggestedFileName = playerScreenshotFileName(),
                                        )
                                    }
                                }
                            }
                        } else {
                            null
                        },
                        // 忙（动作进行中）、换集窗口内、已锁定、或锁定前置（抑制 native 统计）在途时，
                        // 按钮可见但禁用，不排队也不隐藏——锁定等待期间不得再起一轮截图。
                        screenshotEnabled = !screenshotBusy && !switching &&
                            !lockState.isLocked && !lockTransitioning,
                        pageLock = lockState,
                        // 锁入口：锁定前置（取消在途截图、抑制 native 统计）在 controller 内完成，
                        // 抑制失败不置锁并给局部提示，避免把用户困在仍显示统计的锁定页。
                        onRequestLock = { lockController.requestLock(player) },
                        onPlayEpisode = onPlayEpisode?.let { play ->
                            { episodeId ->
                                // 用户手动换集：同步作废旧集的自动续播资格与错误归属并清除陈旧错误，避免旧集状态干扰新集恢复。
                                error = null
                                reportingNotice = null
                                errorGuard.invalidateMediaSession(player?.currentSessionEpoch)
                                autoNextController.invalidate()
                                play(MediaRef(mediaRef.serverId, MediaId(episodeId)))
                            }
                        },
                        danmakuContent = danmakuController?.danmakuContent?.takeIf { diagnosticDanmakuVisible },
                        danmakuPanelContent = danmakuController?.panelContent,
                        danmakuIconState = danmakuController?.panelState?.let { panelState ->
                            resolvePlayerDanmakuIconState(
                                enabled = panelState.config.enabled,
                                currentDanmakuCount = panelState.currentDanmakuCount,
                            )
                        } ?: PlayerDanmakuIconState.Disabled,
                        interactionOptions = interactionConfig.toOverlayOptions(),
                        seekPreviewImageUrl = seekPreviewImageUrl,
                        videoSurface = videoSurface,
                        onTrackSwitched = { switch -> logPlayerTrackSwitch(appLogger, switch) },
                        onVideoEnhancementModeChanged = { mode ->
                            playerEngineSettingsRepository?.let { repository ->
                                routeScope.launch {
                                    updateVideoEnhancementMode(
                                        repository = repository,
                                        mode = mode,
                                        appLogger = appLogger,
                                    )
                                }
                            }
                        },
                        onVolumeChanged = { percent ->
                            volumePersistenceController.onVolumeChanged(percent)
                        },
                        onMutedChanged = { muted ->
                            volumePersistenceController.onMutedChanged(muted)
                        },
                    )
                }
                // 局部提示（截图结果 / 锁定抑制失败 / 解除恢复失败 / 弹幕设置写入失败 / 播放上报失败）：叠在播放器之上的统一可关闭提示横幅，
                // **不替换**播放器内容（失败时用户仍能继续看视频），也不依赖宿主注入的全局通知器。
                // 锁定态下不呈现任何提示——锁态承诺「全页只剩视频与解除按钮」，提示属于常规 UI。
                PlayerFeedbackBannerStack(
                    locked = lockState.isLocked,
                    lockNotice = lockNotice,
                    onDismissLockNotice = { lockController.dismissNotice() },
                    screenshotNotice = screenshotNotice,
                    onDismissScreenshotNotice = { screenshotController.dismissNotice() },
                    danmakuFeedbackNotice = danmakuFeedbackNotice,
                    onDismissDanmakuFeedback = onDismissDanmakuFeedback,
                    reportingNotice = if (error == null) reportingNotice else null,
                    onDismissReportingNotice = { reportingNotice = null },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 16.dp),
                )
            }
        }
    }
}

/**
 * 播放页内容 + 全页锁定层的外壳：锁定层是 content 的**顶层兄弟**、恒在其之上，故 content 渲染的是播放器、
 * 加载态还是错误态，都不影响解除按钮存在。锁态取自 [lockState]（唯一状态源），锁层还会把焦点状态写回它，
 * 供 App 根键门控判断是否放行 Enter/Space。
 *
 * 抽出来是为了让「解除入口在 error / loading 分支之外」这条契约可被离屏渲染直接验证（见
 * PlayerPageLockFrameTest）——如果它内联在 PlayerRoute 里，就只能读代码而不能守。
 */
@Composable
internal fun PlayerPageLockFrame(
    lockState: PlayerPageLockState,
    onUnlock: () -> Unit,
    modifier: Modifier = Modifier,
    hideCursorWhenHidden: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier = modifier.fillMaxSize()) {
        content()
        if (lockState.isLocked) {
            PlayerPageLockOverlay(
                onUnlock = onUnlock,
                lockState = lockState,
                hideCursorWhenHidden = hideCursorWhenHidden,
            )
        }
    }
}

/**
 * 播放页正文三分支（错误 / 视频 / 加载）的 **锁态呈现门控**，是 PlayerRoute 实际消费的那段逻辑。
 *
 * 为什么必须是独立的生产组件而不是内联在 PlayerRoute 的 `when`：锁定时的语义是「非视频 UI 完全不呈现」——
 * 错误页与加载页**不是**被锁层盖住，而是根本不组合。把它们内联在 route 里只能读代码而无法离屏守住。
 *
 * 关键约束：
 * - **未锁定时保持历史「错误优先」语义**：`error != null` 就显示错误页（即便已有视频实例），不被改动；
 * - **已锁定且已有视频实例**（[hasVideo]）时走**同一个** `video()` 调用点：锁定只隐藏错误/加载呈现，
 *   不卸载、不重建、不重绑视频 surface——业务状态（error / 加载）仍在 route 里，解锁后按最新值重现；
 * - 无视频（[hasVideo] 为假）时：未锁定显示加载态，锁定时正文为空——页面只剩锁层的黑底与解除按钮
 *   （此时即便 error 非空也不呈现错误，解锁后才按最新错误重现）。
 */
@Composable
internal fun PlayerPageBody(
    locked: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onExit: () -> Unit,
    loadingMessage: String,
    hasVideo: Boolean,
    video: @Composable () -> Unit,
) {
    when {
        // 未锁定：错误优先（历史语义不变）。
        !locked && error != null -> ErrorState(
            message = error,
            onRetry = onRetry,
            secondaryActionText = playerExitActionText(),
            onSecondaryAction = onExit,
        )
        // 有视频实例：锁与不锁都走这一同一调用点，错误/加载不夺走画面，锁态不重建 surface。
        hasVideo -> video()
        // 无视频：未锁定显示加载态；锁定时不组合。
        !locked -> LoadingState(message = loadingMessage)
    }
}

/**
 * 播放器顶部局部反馈横幅栈：统一渲染锁屏提示、截图提示、弹幕设置写入失败提示与播放上报失败提示，并在锁态下完全抑制组合。
 */
@Composable
internal fun PlayerFeedbackBannerStack(
    locked: Boolean,
    lockNotice: PlayerFeedbackNotice?,
    onDismissLockNotice: () -> Unit,
    screenshotNotice: PlayerFeedbackNotice?,
    onDismissScreenshotNotice: () -> Unit,
    danmakuFeedbackNotice: String?,
    onDismissDanmakuFeedback: () -> Unit,
    reportingNotice: UiText? = null,
    onDismissReportingNotice: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (locked) return
    if (
        lockNotice == null &&
        screenshotNotice == null &&
        danmakuFeedbackNotice == null &&
        reportingNotice == null
    ) {
        return
    }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        lockNotice?.let { notice ->
            PlayerFeedbackBanner(
                text = notice.text.asString(),
                severity = notice.severity,
                onDismiss = onDismissLockNotice,
            )
        }
        screenshotNotice?.let { notice ->
            PlayerFeedbackBanner(
                text = notice.text.asString(),
                severity = notice.severity,
                onDismiss = onDismissScreenshotNotice,
            )
        }
        danmakuFeedbackNotice?.let { noticeText ->
            PlayerFeedbackBanner(
                text = noticeText,
                severity = AppSnackbarSeverity.Error,
                onDismiss = onDismissDanmakuFeedback,
            )
        }
        reportingNotice?.let { notice ->
            PlayerFeedbackBanner(
                text = notice.asString(),
                severity = AppSnackbarSeverity.Warning,
                onDismiss = onDismissReportingNotice,
            )
        }
    }
}

@Composable
internal fun playerLoadingMessage(): String = appStringResource(AppStrings.player_loading)

@Composable
internal fun playerExitActionText(): String = appStringResource(AppStrings.player_exit_action)

private fun Throwable.playerCreationErrorUiText(): UiText =
    message?.takeIf { it.isNotBlank() }?.let(UiText::Raw)
        ?: UiText.Resource(AppStrings.player_creation_failed)

private fun Throwable.playbackSessionErrorUiText(): UiText =
    message?.takeIf { it.isNotBlank() }?.let(UiText::Raw)
        ?: UiText.Resource(AppStrings.player_session_load_failed)

private fun Throwable.playbackSessionErrorMessage(): String =
    message?.takeIf { it.isNotBlank() }
        ?: resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_session_load_failed)

private suspend fun closeQueueSafely(
    queue: PlayerPlaybackEventQueue,
    sessionSnapshot: PlayerSessionSnapshot?,
    appLogger: AppLogger?,
    logPrefix: String = "播放器会话关闭",
) {
    try {
        when (val closeResult = queue.close(sessionSnapshot = sessionSnapshot)) {
            is DomainResult.Failure -> appLogger?.log(
                LogLevel.Warning,
                PlayerRouteLogTag,
                "${logPrefix}失败: ${closeResult.error.message}",
            )
            is DomainResult.Success -> Unit
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (throwable: Throwable) {
        currentCoroutineContext().ensureActive()
        appLogger?.log(
            LogLevel.Warning,
            PlayerRouteLogTag,
            "${logPrefix}异常: ${throwable.message ?: throwable::class.simpleName}",
            cause = throwable,
        )
    }
}

internal fun observePlayerInteractionConfig(
    repository: PlayerInteractionSettingsRepository,
    appLogger: AppLogger?,
): Flow<PlayerInteractionConfig> = repository.observeConfig().catch { error ->
    if (error is CancellationException) throw error
    val errorType = error::class.simpleName ?: "Throwable"
    appLogger?.log(
        LogLevel.Error,
        PlayerRouteLogTag,
        "设置读取失败: 读取播放器交互设置 (type=$errorType)",
        cause = null,
        context = LogContext(domain = LogDomain.Playback),
    )
}

internal suspend fun updateVideoEnhancementMode(
    repository: PlayerEngineSettingsRepository,
    mode: VideoEnhancementMode,
    appLogger: AppLogger?,
) {
    try {
        repository.updateSettings { it.copy(videoEnhancementMode = mode) }
        logVideoEnhancementChange(appLogger, mode)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        logVideoEnhancementChange(appLogger, mode, error)
    }
}

internal fun shouldPausePlayerForBackground(state: PlayerState): Boolean =
    state == PlayerState.Playing ||
        state == PlayerState.Buffering ||
        state == PlayerState.Loading

internal suspend fun pausePlayerForBackground(
    player: MediaPlayer,
    appLogger: AppLogger?,
) {
    if (!shouldPausePlayerForBackground(player.state.value)) return
    try {
        when (val result = player.pause()) {
            is PlayerResult.Success -> Unit
            is PlayerResult.Failure -> appLogger?.log(
                LogLevel.Warning,
                PlayerRouteLogTag,
                "播放器退到后台暂停失败: ${result.error.message}",
            )
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (throwable: Throwable) {
        currentCoroutineContext().ensureActive()
        appLogger?.log(
            LogLevel.Warning,
            PlayerRouteLogTag,
            "播放器退到后台暂停异常: ${throwable.message ?: throwable::class.simpleName}",
            cause = throwable,
        )
    }
}

internal suspend fun pausePlayerForExit(
    player: MediaPlayer,
    appLogger: AppLogger?,
) {
    if (player.state.value != PlayerState.Playing && player.state.value != PlayerState.Buffering) return
    when (val result = player.pause()) {
        is PlayerResult.Success -> Unit
        is PlayerResult.Failure -> appLogger?.log(
            LogLevel.Warning,
            PlayerRouteLogTag,
            "播放器退出暂停失败: ${result.error.message}",
        )
    }
}

/**
 * 播放页路由的受监督子作用域：以 `SupervisorJob` 隔离截图、页锁、画质设置写入与播放事件上报等子系统的
 * 未捕获异常，避免单个子协程异常取消整个播放页路由；同时实现 [RememberObserver]，在退出组合或组合被放弃时
 * 主动取消子作用域与全部在途协程（与 [PlayerDanmakuScope] 和 `OwnedAppScope` 生命周期契约一致）。
 */
internal class PlayerRouteScope(
    parent: CoroutineScope,
    private val logger: AppLogger? = null,
) : CoroutineScope, RememberObserver {
    private val job = SupervisorJob(parent.coroutineContext[Job])
    private val exceptionHandler = CoroutineExceptionHandler { _, failure ->
        if (failure !is CancellationException) {
            logSanitizedPlayerRouteUnhandledException(logger, failure)
        }
    }

    override val coroutineContext: CoroutineContext = parent.coroutineContext + job +
        pageScopeContextElement(PlayerPageScope) + exceptionHandler

    fun close() {
        job.cancel()
    }

    override fun onRemembered() = Unit
    override fun onForgotten() = close()
    override fun onAbandoned() = close()
}

internal fun formatSanitizedPlayerThrowableDetail(error: Throwable): String {
    val errorType = error::class.simpleName ?: "Throwable"
    val causeType = error.firstDistinctCauseSimpleName()
    return if (causeType != null) {
        "exception_type=$errorType, cause_type=$causeType"
    } else {
        "exception_type=$errorType"
    }
}

private fun Throwable.firstDistinctCauseSimpleName(): String? {
    val seen = mutableSetOf(this)
    var current = cause
    while (current != null && seen.add(current)) {
        if (current::class != this::class) return current::class.simpleName ?: "Throwable"
        current = current.cause
    }
    return null
}

internal fun logSanitizedPlayerRouteUnhandledException(
    logger: AppLogger?,
    error: Throwable,
) {
    if (logger == null) return
    val detail = formatSanitizedPlayerThrowableDetail(error)
    logger.log(
        level = LogLevel.Error,
        tag = PlayerRouteLogTag,
        message = "播放器路由协程未捕获异常 ($detail)",
        cause = null,
        context = LogContext(domain = LogDomain.Playback),
    )
}

internal fun logSanitizedPlaybackQueueWorkerFailure(
    logger: AppLogger?,
    event: PlayerEvent,
    error: Throwable,
) {
    if (logger == null) return
    val eventType = event::class.simpleName ?: "PlayerEvent"
    val detail = formatSanitizedPlayerThrowableDetail(error)
    logger.log(
        level = LogLevel.Error,
        tag = PlayerRouteLogTag,
        message = "播放事件上报协程异常: event=$eventType ($detail)",
        cause = null,
        context = LogContext(domain = LogDomain.Playback),
    )
}

internal fun logSanitizedExitCleanupException(
    logger: AppLogger?,
    error: Throwable,
) {
    if (logger == null) return
    val detail = formatSanitizedPlayerThrowableDetail(error)
    logger.log(
        level = LogLevel.Warning,
        tag = PlayerRouteLogTag,
        message = "播放器会话关闭异常 ($detail)",
        cause = null,
        context = LogContext(domain = LogDomain.Playback),
    )
}

internal val DefaultStandaloneExitCleanupTimeout: Duration = 15.seconds

/**
 * 播放页退出收尾：
 * 1. 先非阻塞调用 `closingQueue?.cancelPending()`，确保在途慢网络上报不阻塞原生释放；
 * 2. 仅在 `NonCancellable` 中执行本地原生 `activePlayer.release()` 并捕获直接抛出的异常，
 *    避免原生释放抛错跳过后续本地收尾与诊断通知；
 * 3. 在受监督的可取消协程（绝不包进 `NonCancellable`）中执行 `closingQueue.close(sessionSnapshot)`：
 *    当提供宿主 [exitCleanupScope] 时，以 `SupervisorJob(exitCleanupScope.coroutineContext[Job])` 挂载其下，
 *    既能在退出取消外层 `LaunchedEffect` 后完成旧会话收尾，又能在宿主关闭时统一取消卡死请求；
 *    当 [exitCleanupScope] 为 null（独立预览/测试）时，回退到带显式超时上限 [standaloneCloseTimeout] 的
 *    受监督子作用域，避免关闭任务永久泄漏；
 * 4. 无论 `release()` 返回失败还是直接抛错，均保证执行 `diagnosticScenario?.playerReleased()`。
 *
 * 返回后台可取消的关闭 `Job`（若有 `closingQueue`），供测试可控取消与等待。
 */
internal suspend fun cleanupPlayerRouteOnExit(
    activePlayer: MediaPlayer,
    closingQueue: PlayerPlaybackEventQueue?,
    appLogger: AppLogger?,
    diagnosticScenario: PlayerDiagnosticScenario?,
    exitCleanupScope: CoroutineScope? = null,
    standaloneCloseTimeout: Duration = DefaultStandaloneExitCleanupTimeout,
    standaloneTimeoutContext: CoroutineContext = Dispatchers.Default,
): Job? {
    // 1. 非阻塞取消在途上报，并读取释前会话快照作为兜底。
    closingQueue?.cancelPending()
    var outgoingSnapshot = (activePlayer as? PlayerSessionSnapshotSupport)?.currentSessionSnapshot()

    // 2. 仅本地原生释放置于 NonCancellable；直接抛错时记录日志而不中断后续收尾。
    withContext(NonCancellable) {
        try {
            when (val releaseResult = activePlayer.release()) {
                is PlayerResult.Failure -> appLogger?.log(
                    LogLevel.Warning,
                    PlayerRouteLogTag,
                    "播放器实例释放失败: ${releaseResult.error.message}",
                )
                is PlayerResult.Success -> Unit
            }
            (activePlayer as? PlayerSessionSnapshotSupport)?.currentSessionSnapshot()?.let { refreshed ->
                outgoingSnapshot = refreshed
            }
        } catch (error: Throwable) {
            appLogger?.log(
                LogLevel.Warning,
                PlayerRouteLogTag,
                "播放器实例释放异常: ${error.message ?: error::class.simpleName}",
            )
        }
    }

    // 3. 在受监督的可取消协程中执行 closingQueue.close()：绝不把可能含远端 HTTP 的关闭放进 NonCancellable。
    val closeJob = if (closingQueue != null) {
        val closeScopeJob = SupervisorJob(exitCleanupScope?.coroutineContext?.get(Job))
        val exceptionHandler = CoroutineExceptionHandler { _, failure ->
            if (failure !is CancellationException) {
                logSanitizedExitCleanupException(appLogger, failure)
            }
        }
        val baseContext = exitCleanupScope?.coroutineContext ?: currentCoroutineContext().minusKey(Job)
        val closeScope = CoroutineScope(
            baseContext + closeScopeJob + pageScopeContextElement(PlayerPageScope) + exceptionHandler,
        )
        val job = closeScope.launch(start = CoroutineStart.LAZY) {
            try {
                when (val closeResult = closingQueue.close(sessionSnapshot = outgoingSnapshot)) {
                    is DomainResult.Failure -> appLogger?.log(
                        LogLevel.Warning,
                        PlayerRouteLogTag,
                        "播放器会话关闭失败: ${closeResult.error.message}",
                    )
                    is DomainResult.Success -> Unit
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logSanitizedExitCleanupException(appLogger, error)
            }
        }
        val timeoutWatcher = if (exitCleanupScope == null) {
            closeScope.launch(standaloneTimeoutContext) {
                delay(standaloneCloseTimeout)
                job.cancel(
                    CancellationException("Standalone player exit cleanup timed out after $standaloneCloseTimeout"),
                )
            }
        } else {
            null
        }
        job.invokeOnCompletion {
            timeoutWatcher?.cancel()
            closeScopeJob.cancel()
        }
        job.start()
        job
    } else {
        null
    }

    // 4. 本地收尾（含 release 与关闭任务已派发）必须执行，即使 release 抛错或外层协程已取消。
    diagnosticScenario?.playerReleased()
    return closeJob
}

internal fun resolvePlayerDanmakuIconState(
    enabled: Boolean,
    currentDanmakuCount: Int?,
): PlayerDanmakuIconState = when {
    !enabled -> PlayerDanmakuIconState.Disabled
    currentDanmakuCount == null -> PlayerDanmakuIconState.EnabledUnmatched
    else -> PlayerDanmakuIconState.EnabledMatched
}

/**
 * 该事件是否表示**本场会话已终止**（不再允许自动续播）：stop / error / released 三种终态，外加后端直接上报的
 * [PlayerEvent.ErrorOccurred]。由 [PlayerRoute] 的事件采集器在 `bridge.onEvent` **之前**据此作废该会话的续播资格。
 *
 * **`Completed` 明确不在内**：`StateChanged→Completed` 与紧随其后的 `PlaybackCompleted` 是自然播完的标记，
 * 正是要放行自动续播的那一种终态；把它也算作终止会让每次自然播完自我作废、续播永不生效。
 */
private fun PlayerEvent.endsAutoNextEligibility(): Boolean = when (this) {
    is PlayerEvent.ErrorOccurred -> true
    is PlayerEvent.StateChanged -> to == PlayerState.Stopped ||
        to == PlayerState.Error ||
        to == PlayerState.Released
    else -> false
}

/**
 * 判断一次失败的 `selectSource` 是否已经进入后端重载阶段：
 * - 若底层已切换为 `PlayerState.Error` 或后端会话代际已递增（与换源前不同），说明原源会话已被替换，
 *   属于致命装载失败，应交由 `PlayerRoute` 错误恢复边界处理；
 * - 否则仍停留在前置校验阶段（未触碰原源会话），属于动作级失败，保留原源继续播放并由 overlay 显示命令错误。
 */
private fun didSourceSwitchEnterReload(
    beforeBackendEpoch: Long?,
    afterBackendEpoch: Long?,
    beforeSnapshotEpoch: Long?,
    afterSnapshotEpoch: Long?,
    playerState: PlayerState,
): Boolean = playerState == PlayerState.Error ||
    (afterBackendEpoch != null && afterBackendEpoch != beforeBackendEpoch) ||
    (beforeSnapshotEpoch != null && afterSnapshotEpoch != null && afterSnapshotEpoch != beforeSnapshotEpoch)

private const val PlayerRouteLogTag = "PlayerRoute"

/**
 * 播放上报失败的用户可见局部提示：按错误类别映射到受控本地化资源，绝不直接透传底层异常或原始 message。
 */
internal fun DomainError.toReportingNoticeUiText(): UiText = when (this) {
    is PlaybackError.AuthenticationExpired,
    is DomainError.Unauthorized,
    -> UiText.Resource(AppStrings.player_reporting_auth_failed)
    is PlaybackError.NetworkFailure,
    is DomainError.NetworkFailure,
    -> UiText.Resource(AppStrings.player_reporting_network_failed)
    else -> UiText.Resource(AppStrings.player_reporting_failed)
}

internal fun playbackReportingFailureLogMessage(
    event: PlayerEvent,
    error: DomainError,
): String {
    val errorType = error::class.simpleName ?: "DomainError"
    val detail = error.message.takeIf { it.isNotBlank() } ?: "(no message)"
    return "Playback reporting failed (event=${event.reportingLogLabel()}, type=$errorType): $detail"
}

private fun PlayerEvent.reportingLogLabel(): String = when (this) {
    is PlayerEvent.StateChanged -> "StateChanged($to)"
    is PlayerEvent.PositionChanged -> "PositionChanged"
    is PlayerEvent.SeekCompleted -> "SeekCompleted"
    is PlayerEvent.PauseCheckpoint -> "PauseCheckpoint"
    is PlayerEvent.PlaybackCompleted -> "PlaybackCompleted"
    is PlayerEvent.TracksChanged -> "TracksChanged"
    else -> this::class.simpleName ?: "PlayerEvent"
}

// Maps the persisted interaction/overlay config to the video-player-ui layer's own options type. The two
// mirror each other field-for-field but are deliberately separate types: PlayerInteractionConfig lives in
// shared:data, while PlayerOverlayInteractionOptions lives in video-player-ui — reusing the former would
// force video-player-ui to depend on shared:data. feature:player depends on both, so the 1:1 copy lives
// here (see ADR-0038).
private fun PlayerInteractionConfig.toOverlayOptions(): PlayerOverlayInteractionOptions =
    PlayerOverlayInteractionOptions(
        brightnessGestureEnabled = brightnessGestureEnabled,
        volumeGestureEnabled = volumeGestureEnabled,
        seekGestureEnabled = seekGestureEnabled,
        showBufferSpeed = showBufferSpeed,
        showSystemTime = showSystemTime,
        showBattery = showBattery,
        showLogo = showLogo,
        showSeekPreviewThumbnails = showSeekPreviewThumbnails,
        longPressSpeedEnabled = longPressSpeedEnabled,
        longPressSpeedMultiplier = longPressSpeedMultiplier,
        longPressSlideAdjustEnabled = longPressSlideAdjustEnabled,
        autoHideTimeout = autoHideTimeout.durationMillis?.milliseconds,
    )

private fun PlayerError.rawDiagnosticDescription(): String {
    val cause = when (this) {
        is PlayerError.BackendFailure -> cause
        is PlayerError.MediaLoadFailed -> cause
        is PlayerError.PlaybackFailed -> cause
        is PlayerError.SurfaceBindingFailed -> cause
        is PlayerError.InvalidState,
        is PlayerError.UnsupportedOperation,
        -> null
    }
    return if (cause.isNullOrBlank()) message else "$message | cause=$cause"
}

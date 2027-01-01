package me.paxton.yanamix.appshell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.SeekPreviewProvider
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.feature.player.LocalPlayerDiagnosticScenario
import me.paxton.yanamix.feature.player.PlayerDiagnosticScenario
import me.paxton.yanamix.feature.player.PlayerRoute
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.PageBackButton
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.pageBackAvoidanceTop
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState

internal class AppPlayerOverlayState(
    val activeRoute: AppRoute.Player?,
    val lockState: PlayerPageLockState,
    val presentedRoute: AppRoute.Player?,
    val active: Boolean,
    val exitInProgress: Boolean,
    val overlayVisibility: MutableTransitionState<Boolean>,
    val fullscreenActive: Boolean,
    val requestExit: (AppRoute.Player) -> Unit,
    val toggleFullscreen: () -> Unit,
)

internal class AppPlayerDependencies(
    val playbackUseCase: PlaybackUseCase,
    val playerFactory: MediaPlayerFactory,
    val trackSelectionRepository: TrackSelectionRepository,
    val danmakuUseCase: DanmakuUseCase,
    val danmakuSettingsRepository: DanmakuSettingsRepository,
    val danmakuFontStore: DanmakuFontStore,
    val playerInteractionSettingsRepository: PlayerInteractionSettingsRepository,
    val playerEngineSettingsRepository: PlayerEngineSettingsRepository,
    val seekPreviewProvider: SeekPreviewProvider,
    val appLogger: AppLogger?,
    val settingsWriteErrors: SettingsWriteErrors,
    val snackbarManager: AppSnackbarManager,
    val appScope: CoroutineScope,
    val playerVideoSurface: (@Composable (MediaPlayer, Modifier) -> Unit)?,
    val playerDiagnosticScenario: PlayerDiagnosticScenario?,
)

internal class AppPlayerOverlayPresentation(
    val shellChrome: PlayerPageShellChrome,
    val navigationLayout: YanamixNavigationLayout,
    val padding: PaddingValues,
    val windowContentTopPadding: Dp,
    val strings: AppShellStrings,
    val playerColorScheme: ColorScheme,
    val isTv: Boolean,
    val sidebarSorting: Boolean,
    val syncSheetOpen: Boolean,
)

@Composable
internal fun rememberAppPlayerOverlayState(
    currentRoute: AppRoute,
    nav: AppNavigationState,
    isTv: Boolean,
    diagnosticScenario: DiagnosticPlaybackScenario?,
    retainPlayerContentOnExit: Boolean,
    onPlayerFullscreenChanged: (Boolean) -> Unit,
): AppPlayerOverlayState {
    // 播放器为覆盖在标签 scaffold 之上的全屏层（ADR-0032 §5 / ADR-0033 §6）。全屏状态由 app-shell 持有、
    // 不持久化：退出播放器路由时复位；TV 进入播放器即自动全屏。（try-mpv-overlay 播放器全屏能力并入 Nav3 壳。）
    val activePlayerRoute = currentRoute as? AppRoute.Player
    // 播放页全页锁态：**页面会话**状态。壳层持有唯一实例并下发给 PlayerRoute——换集与全屏切换保留，
    // 退出播放页复位、重进默认解锁（见下方 LaunchedEffect(playerActive)）。不用 rememberSaveable：
    // 锁态是会话内即时状态，进程重建后默认解锁即可。
    val playerLockState = remember { PlayerPageLockState() }
    val playerExitPresentation = remember { PlayerExitPresentationState() }
    val playerRoute = playerExitPresentation.presentedRoute(activePlayerRoute)
    val playerActive = playerRoute != null
    val playerExitInProgress = activePlayerRoute == null && playerExitPresentation.isRetainingRoute
    // 退出播放页（含退出滑动动画结束）即复位锁态；重进默认解锁。换集时 playerActive 恒真，故锁态保留。
    LaunchedEffect(playerActive) {
        if (!playerActive) playerLockState.unlock()
    }
    val playerOverlayVisibility = remember { MutableTransitionState(false) }
    playerOverlayVisibility.targetState = activePlayerRoute != null
    LaunchedEffect(playerOverlayVisibility.isIdle, playerOverlayVisibility.currentState) {
        if (playerOverlayVisibility.isIdle && !playerOverlayVisibility.currentState) {
            playerExitPresentation.finishExit()
        }
    }
    val requestPlayerExit: (AppRoute.Player) -> Unit = { route ->
        playerExitPresentation.beginExit(route, retainPlayerContentOnExit)
        if (!nav.goBack()) {
            playerExitPresentation.finishExit()
        }
    }
    var playerFullscreen by remember { mutableStateOf(false) }
    LaunchedEffect(playerActive, isTv) {
        playerFullscreen = when {
            !playerActive -> false
            isTv -> true
            // 诊断场景复现用户的全屏播放；场景只打开一个播放页。
            diagnosticScenario != null -> true
            else -> playerFullscreen
        }
    }
    val fullscreenActive = playerActive && playerFullscreen
    // 全屏状态上提给平台入口：桌面移动窗口铺满显示器、Android 沉浸式隐藏系统栏（不锁定屏幕方向）。
    LaunchedEffect(fullscreenActive) {
        onPlayerFullscreenChanged(fullscreenActive)
    }
    return AppPlayerOverlayState(
        activeRoute = activePlayerRoute,
        lockState = playerLockState,
        presentedRoute = playerRoute,
        active = playerActive,
        exitInProgress = playerExitInProgress,
        overlayVisibility = playerOverlayVisibility,
        fullscreenActive = fullscreenActive,
        requestExit = requestPlayerExit,
        toggleFullscreen = { playerFullscreen = !playerFullscreen },
    )
}

@Composable
internal fun AppPlayerOverlayHost(
    state: AppPlayerOverlayState,
    presentation: AppPlayerOverlayPresentation,
    dependencies: AppPlayerDependencies,
    nav: AppNavigationState,
    runBlockedAction: (ServerId, () -> Unit) -> Unit,
    systemBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit,
) {
    // 播放覆盖层（对齐 try-mpv-overlay 合并前）：渲染在 scaffold 内容区**内部**，盖在当前标签
    // NavDisplay 之上、侧边栏之内——窗口态下侧边栏/返回入口仍可见，播放画面只占内容区。全屏态由
    // showNavigation=false 收起导航骨架、windowOverlay 隐藏标题栏，画面铺满客户区（桌面端另经
    // onPlayerFullscreenChanged 切换主窗口全屏）。playerOverlay 状态不变，换集仍原地换源
    //（ADR-0029）。系统返回在 NavDisplay 之后组合，LIFO 优先消费用于退出播放；退出后交回 NavDisplay。
    // 播放覆盖层的进出过渡动画：进入横向滑入；退出按渲染能力分流。ComposeCanvas 视频与 UI
    // 同属 Compose 场景，保留 route snapshot 到退出动画结束，并先 pause 保持最后帧。
    // Android 的 PlayerView 由平台管理，退出时立即卸载，只让不透明黑色容器滑出。
    //
    // contentKey 语义：AnimatedVisibility 只看布尔 visible，换集（replaceCurrent 换新 Player 实例，route
    // 仍非空 → visible 恒 true）与全屏切换（仅改 playerFullscreen，route 引用不变 → visible 恒 true）
    // 均**不触发过渡**，PlayerRoute 留原 slot 不重建——ADR-0029 原地换源与 ADR-0033 v1.4 单一稳定调用点
    // 约束均不破。动画为纯 UI 呈现，时长为呈现参数、非功能限制/超时（与 ADR-0031/§4 定性一致）。
    AnimatedVisibility(
        visibleState = state.overlayVisibility,
        // 进入：从右滑入（与栈内 push 同向）；退出：向右滑出（与 pop 同向）。
        enter = slideInHorizontally(tween()) { it },
        exit = slideOutHorizontally(tween()) { it },
        modifier = Modifier.fillMaxSize(),
    ) {
        // 播放器主体：**单一稳定调用点**。窗口态/全屏态/锁态切换时，PlayerRoute 始终处于同一组合树
        // 位置（PlayerOverlayChromeLayout 内容槽的首子节点），只变**修饰符取值**（背景铺色开关、
        // 嵌入区 padding / 返回避让），并只在窗口态非锁定**追加/移除尾部兄弟节点** PageBackButton。
        // 切勿按 fullscreen/locked 分成两个结构不同的调用点——那会让切换时 Compose 从一分支销毁
        // PlayerRoute、在另一分支重建，导致 mpv 播放器 / surface 绑定 / 全屏控制器整体拆毁重建。
        // 返回避让顶距无条件计算（含 WindowInsets 读取），与 PageBackAction 同口径（pageBackAvoidanceTop）。
        val avoidanceTop = pageBackAvoidanceTop(
            presentation.navigationLayout,
            presentation.windowContentTopPadding,
        )
        PlayerOverlayChromeLayout(
            locked = state.lockState.isLocked,
            fullscreenActive = state.fullscreenActive,
            contentPadding = presentation.padding,
            backAvoidanceTop = avoidanceTop,
            // 窗口态铺不透明页面色盖住底下详情；全屏态不铺色，让视频画布铺满客户区。
            // ComposeCanvas 退出期 snapshot 仍在，保持播放器背景；native route 卸载后使用黑色块滑出。
            pageColor = MaterialTheme.colorScheme.background,
            playerContentPresent = state.presentedRoute != null,
            overlay = {
                // 窗口态返回浮层：与其他次级页面同位同式（内容区左上角，横屏避开侧边栏与桌面标题
                // 拖拽带）。作为**尾部条件兄弟节点**追加/移除，不改前面 PlayerRoute 的组合位置；
                // 锁定/全屏时一并卸载。退出滑动期一并卸载。
                val backRoute = state.presentedRoute
                if (backRoute != null && presentation.shellChrome.pageBackButton) {
                    PageBackButton(
                        backLabel = backRoute.backLabel(presentation.strings) ?: presentation.strings.back,
                        onBack = { state.activeRoute?.let(state.requestExit) },
                        layout = presentation.navigationLayout,
                        contentPadding = presentation.padding,
                        contentTopInset = presentation.windowContentTopPadding,
                        modifier = Modifier.align(Alignment.TopStart),
                    )
                }
            },
        ) {
            // presentedRoute 是 active route 或 ComposeCanvas 退出 snapshot；native 路径不会生成 snapshot。
            state.presentedRoute?.let { route ->
                CompositionLocalProvider(
                    LocalPlayerDiagnosticScenario provides dependencies.playerDiagnosticScenario,
                ) {
                    PlayerRoute(
                        mediaRef = route.mediaRef,
                        resume = route.resume,
                        startPosition = route.startPosition,
                        playbackUseCase = dependencies.playbackUseCase,
                        playerFactory = dependencies.playerFactory,
                        trackSelectionRepository = dependencies.trackSelectionRepository,
                        danmakuUseCase = dependencies.danmakuUseCase,
                        danmakuSettingsRepository = dependencies.danmakuSettingsRepository,
                        danmakuFontStore = dependencies.danmakuFontStore,
                        playerInteractionSettingsRepository = dependencies.playerInteractionSettingsRepository,
                        playerEngineSettingsRepository = dependencies.playerEngineSettingsRepository,
                        appLogger = dependencies.appLogger,
                        onDanmakuSettingsWriteFailure = { operation, error ->
                            reportPlayerDanmakuSettingsWriteFailure(
                                operation = operation,
                                error = error,
                                settingsWriteErrors = dependencies.settingsWriteErrors,
                                appLogger = dependencies.appLogger,
                                onShowSafeSnackbar = { text ->
                                    dependencies.appScope.launch {
                                        dependencies.snackbarManager.show(
                                            AppSnackbarMessage(
                                                text = text,
                                                severity = AppSnackbarSeverity.Error,
                                            ),
                                        )
                                    }
                                },
                            )
                        },
                        onExit = { state.activeRoute?.let(state.requestExit) },
                        isExiting = state.exitInProgress,
                        colorScheme = presentation.playerColorScheme,
                        isFullscreen = state.fullscreenActive,
                        // TV 不显示全屏按钮（进入即自动全屏，返回直接退出播放器）。
                        onToggleFullscreen = if (presentation.isTv) {
                            null
                        } else {
                            state.toggleFullscreen
                        },
                        onPlayEpisode = { episodeRef ->
                            runBlockedAction(episodeRef.serverId) {
                                nav.replaceCurrent(AppRoute.Player(episodeRef, resume = true))
                            }
                        },
                        videoSurface = dependencies.playerVideoSurface,
                        seekPreviewProvider = dependencies.seekPreviewProvider,
                        // 页面会话锁态：壳层持有唯一实例，路由只读它；换集/全屏不重建本调用点。
                        pageLock = state.lockState,
                        exitCleanupScope = dependencies.appScope,
                    )
                }
            }
            // 系统返回：仅在播放态注册（NavDisplay 之后组合，LIFO 优先消费用于退出播放）；退出滑动期
            // route 已 null → 不再拦截，交回 NavDisplay。位置固定，不随 PageBackButton 增删漂移。
            // `!syncSheetOpen`：sheet 盖在播放器之上时，一次返回应先关 sheet（顶层槽位），
            // 而不是退出播放——深层槽位注册更晚，LIFO 下会压过顶层，故显式让位（同 `!sidebarSorting`）。
            // 锁定期间仍注册（消费系统返回）：一次返回既不退出播放也不解锁，而是唤醒并聚焦解除按钮，
            // 让遥控器用户在自动隐藏后也能通过返回键找回唯一退路。不注册会让返回穿透到底层导航。
            systemBackHandler(
                state.activeRoute != null && !presentation.sidebarSorting && !presentation.syncSheetOpen,
            ) {
                handlePlayerOverlaySystemBack(
                    lockState = state.lockState,
                    activeRoute = state.activeRoute,
                    requestExit = state.requestExit,
                )
            }
        }
    }
}

internal class PlayerExitPresentationState {
    private var exitingRoute by mutableStateOf<AppRoute.Player?>(null)

    val isRetainingRoute: Boolean
        get() = exitingRoute != null

    fun beginExit(route: AppRoute.Player, retainPlayerContent: Boolean) {
        exitingRoute = route.takeIf { retainPlayerContent }
    }

    fun presentedRoute(activeRoute: AppRoute.Player?): AppRoute.Player? = activeRoute ?: exitingRoute

    fun finishExit() {
        exitingRoute = null
    }
}

/**
 * 播放覆盖层的系统返回动作：锁定时仅唤醒并聚焦解除按钮（不退出播放、不解锁）；未锁定时退出播放页。
 */
internal fun handlePlayerOverlaySystemBack(
    lockState: PlayerPageLockState,
    activeRoute: AppRoute.Player?,
    requestExit: (AppRoute.Player) -> Unit,
) {
    if (lockState.isLocked) {
        lockState.requestUnlockFocus()
    } else {
        activeRoute?.let(requestExit)
    }
}

/** 播放覆盖层的三态背景：全屏透明、有播放器内容时页面色、native route 卸载后为黑色。 */
internal fun playerOverlayContainerColor(
    fullscreenActive: Boolean,
    playerContentPresent: Boolean,
    pageColor: Color,
): Color? = when {
    fullscreenActive -> null
    playerContentPresent -> pageColor
    else -> Color.Black
}

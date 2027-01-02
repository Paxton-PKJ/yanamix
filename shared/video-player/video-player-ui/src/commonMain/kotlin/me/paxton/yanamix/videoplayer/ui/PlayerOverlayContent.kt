package me.paxton.yanamix.videoplayer.ui

import kotlinx.coroutines.CancellationException

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.foundation.shortcut.DesktopShortcutHandler
import me.paxton.yanamix.ui.foundation.shortcut.LocalDesktopShortcutRegistry
import me.paxton.yanamix.ui.foundation.shortcut.ShortcutScope
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.PlayerVolumeState
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

// OverlayAutoHideDelay / OverlayFadeDuration 已上移到 PlayerSideActions.kt：锁定层的解除按钮需要复用
// 同一节奏，不能各拍一份时长。

// 弹幕面板展开目标，供内部各分组卡片读取以决定横向弹入/弹出方向与错峰顺序。
// true=面板展开中（卡片弹入），false=面板收起中（卡片弹出）。默认 true 便于独立预览。
// public：面板内容由 feature:player 的 DanmakuControlPanel 提供，需跨模块读取该目标。
val LocalPanelExpandTarget = staticCompositionLocalOf { true }

// 选集抽屉「是否正在进出动画」信号：true 表示面板正处于打开/收起的过渡动画期（targetState 与
// currentState 不一致），false 表示已稳定。供 EpisodeStaggeredItem 区分「面板开合时入场/退场的项」
// 与「滚动被 LazyColumn 回收后重新带入视野的项」——后者不应再触发错峰动画，否则上下滚动会不断重播
// 过渡动画。默认 false（稳定），仅选集抽屉在 Popup 内提供真实值。弹幕面板用普通 Column 非懒加载、
// 项不会被回收，故不需要该信号。
val LocalPanelAnimating = staticCompositionLocalOf { false }

// overlay 可见视口尺寸，供弹幕面板内的居中弹窗（手动选集）在可见播放区正中定位。
// 下发实测播放区尺寸，供弹窗定位到视频视口内。
// public：面板内容由 feature:player 提供，需跨模块读取。默认 Zero，取不到时由弹窗回退到窗口居中。
val LocalOverlayViewportSize = staticCompositionLocalOf { IntSize.Zero }

// overlay 根在其所属 Compose 窗口内的左上角坐标（像素）。Popup 的 PopupPositionProvider 以**窗口**坐标系
// 计算落点，而 overlay 视口未必与窗口原点重合：
// overlay 是主窗口合成树内的普通层，被侧边栏/标题栏/内边距推离窗口原点，视口原点≠窗口原点。
// 侧边抽屉与下拉菜单若仍按 (0,0)/纯视口尺寸定位，会整体偏到窗口左上（露出与播放器边缘不齐的空隙、
// 上溢下不达）。故下发 overlay 根的窗口内偏移，供 Popup 定位叠加还原到视口坐标。
// 默认 Zero 表示无偏移。用动态 compositionLocalOf（非 static）：原点随窗口
// resize 变化，动态 local 仅重组真正读取它的 Popup 定位器，不牵动整棵 overlay 子树（static 会全量重组，
// 徒增 resize 期开销）。
internal val LocalOverlayWindowOrigin = compositionLocalOf { IntOffset.Zero }

internal const val PlayerOverlayRootTestTag = "player_overlay_root"

/**
 * 控件叠加层可见性状态
 */
enum class OverlayVisibilityState {
    Visible,    // 完全可见
    FadingOut,  // 淡出动画中
    Hidden,     // 完全隐藏
}

/**
 * 播放器叠加控件内容（commonMain 共享）
 *
 * 设计为全屏 Box 布局：
 * - 顶部居中：PlaybackStateBanner
 * - 底部对齐：半透明渐变背景条 + TimelineControl + 图标控制条
 *
 * 自动隐藏逻辑：
 * - 初始状态：Visible
 * - 3秒无操作 → FadingOut → 动画完成 → Hidden
 * - 鼠标移动/点击 → Visible + 重置计时器
 *
 * 职责：
 * - 只依赖 commonMain 可用的 Local（LocalInputProfile 等）
 * - 不直接持有 MediaPlayer 实例（由调用者传递 state 与 positionProvider）
 * - 提供纯 UI 展示和回调接口
 *
 * 位置以 `positionProvider` 传入，组合期只在控件条可见时由 [TimelineControl] 内的 [PlayerPositionReadScope] 读取：
 * 位置事件不重跑本函数体与 [PlayerOverlayControls]，控件隐藏时也不组合控件条；Touch 手势在事件回调中按需读取最新值。
 *
 * 使用场景：
 * - 桌面端：透明 overlay 窗口渲染此内容
 * - Android 端：Box 中 SurfaceView 之上渲染此内容
 */
@Composable
fun PlayerOverlayContent(
    state: PlayerState,
    positionProvider: () -> PlayerPosition,
    buffering: PlayerBufferingState,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    commandError: PlayerError?,
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
    onStop: () -> Unit,
    onExit: () -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    onToggleStats: (() -> Unit)? = null,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    onDismissCommandError: () -> Unit = {},
    logoUrl: String? = null,
    // Episode caption shown above the timeline (e.g. "S01E02 · Title"); null hides it.
    episodeLabel: String? = null,
    // Whether the prev/next episode button pair is shown at all. True only for a series episode with a
    // sibling list; a movie hides the pair. When shown, a null command greys the button out (the user
    // is at the first/last episode) rather than removing it.
    showEpisodeNavigation: Boolean = false,
    onPlayPrevious: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    // 选集抽屉的数据源与切集回调。episodeContext 非空（剧集且有同季/同剧集列表）时右侧控件组显示
    // 选集入口按钮，点开右侧抽屉列出全部集；点击某集经 onPlayEpisode(opaque id) 原地切集。movie 无此二者。
    episodeContext: PlayerEpisodeContext? = null,
    mediaTitle: String? = null,
    onPlayEpisode: ((String) -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
    danmakuIconState: PlayerDanmakuIconState = PlayerDanmakuIconState.EnabledUnmatched,
    // 移动端手势注入的平台副作用（仅 Touch 档位、平台提供能力时非空）：brightnessFraction/volumeFraction
    // 为当前归一化值（0..1），onBrightnessChange/onVolumeChange 为拖动中的提交回调。desktop 及无能力平台
    // 保持 null → 不启用对应竖向亮度/音量手势。水平 seek 复用既有 onSeek。见 ADR-0037。
    brightnessFraction: Float? = null,
    onBrightnessChange: ((Float) -> Unit)? = null,
    volumeFraction: Float? = null,
    onVolumeChange: ((Float) -> Unit)? = null,
    // overlay 交互 / 显示配置（宿主 feature:player 下发）：门控滑动手势、顶栏显示项与长按加速。
    // 默认值镜像 PlayerInteractionConfig 默认，未接线时行为与历史保持一致。
    interactionOptions: PlayerOverlayInteractionOptions = PlayerOverlayInteractionOptions(),
    // 进度条悬停预览缩略图的取图入口（宿主 feature:player 下发）：给定悬停位置返回图片 URL，
    // 不可用时返回 null。null 表示宿主未提供该能力 → 悬停只显示时间。
    // 用函数类型而非具体类型：本模块不依赖 shared:data，也不理解 Emby 的预览帧协议细节。
    seekPreviewImageUrl: (suspend (Duration) -> String?)? = null,
    // 长按加速回调holder（仅 Touch 档位、引擎支持变速时非空）。null → 长按加速手势整体关闭。
    speedBoost: PlayerSpeedBoostController? = null,
    // 常驻倍速控件（overlay 左中部三段列）当前倍率与选择回调。onSpeedSelected 为 null 表示引擎不支持
    // 变速（VideoPlayerUi 据 capabilities.supportsPlaybackSpeedChange 门控）→ 整列隐藏（Q12 镜像能力门控）。
    currentSpeed: PlaybackSpeed = PlaybackSpeed.Normal,
    onSpeedSelected: ((Float) -> Unit)? = null,
    // 截图入口（宿主下发）：null = 不显示入口（后端无截图能力 / 平台无保存能力 / 当前媒体无视频轨）。
    onScreenshot: (() -> Unit)? = null,
    // 截图动作进行中 / 换集窗口内：入口可见但禁用。默认 true，未接线的装配保持既有按钮语义。
    screenshotEnabled: Boolean = true,
    // 页面会话锁态。宿主（app-shell → PlayerRoute）持有并下发，本层只读。锁定时整棵 overlay 不再组合。
    // 必填：锁态必须来自页面会话那一份共享实例，给默认值会退化成「每个 overlay 自带一份互不相干的锁」。
    pageLock: PlayerPageLockState,
    // 锁入口回调（宿主下发）：非空时工具栏显示锁定按钮。锁定的前置动作（取消在途截图、抑制 native 统计）
    // 由宿主在回调里完成后才真正置锁，overlay 不直接改锁态——否则会在前置失败时把用户困在锁定态。
    onRequestLock: (() -> Unit)? = null,
    // 顶栏信息簇「剩余电量」百分比（0..100）。仅 Android 提供（BatteryManager），桌面及无能力平台为 null →
    // 顶栏不显示电量项（镜像 ADR-0037：能力缺席即隐藏）。是否真正展示还叠加 interactionOptions.showBattery 开关。
    batteryPercent: Int? = null,
    // 桌面指针档位专用音量状态与回调（由 PlayerVolumeSupport 能力门控；Android/TV 与不支持后端保持 null）。
    desktopVolumeState: PlayerVolumeState? = null,
    onDesktopVolumeChange: ((Int) -> Unit)? = null,
    onDesktopMuteToggle: (() -> Unit)? = null,
    // 向宿主（桌面端表面）上报当前控件可见性状态，用于同步隐藏/恢复鼠标光标。
    onVisibilityStateChange: ((OverlayVisibilityState) -> Unit)? = null,
    // Anime4K 画质增强当前模式与选择回调：两者均非空时底栏显示画质增强菜单，默认 null 不显示。
    videoEnhancementMode: VideoEnhancementMode? = null,
    onVideoEnhancementModeSelected: ((VideoEnhancementMode) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    // 锁定保留视频、字幕与弹幕：整棵 overlay（顶栏、信息簇、控件条、倍速列、手势 HUD、缓冲/加载提示，
    // 以及其中全部 Popup/下拉菜单）在此不再组合；锁前展开的菜单随之卸载，解锁后以默认（收起）状态重建。
    // 视频 surface 与弹幕 composable 不在这棵子树内——前者由平台内容原样挂载（组合调用点不变），
    // 后者继续绘制。解除按钮由 PlayerRoute 在更外层提供，不依赖本 overlay 是否组合。
    if (pageLock.isLocked) {
        LaunchedEffect(onVisibilityStateChange) {
            onVisibilityStateChange?.invoke(OverlayVisibilityState.Visible)
        }
        return
    }

    val strings = playerOverlayStrings()
    val inputProfile = LocalInputProfile.current
    val hasDesktopShortcutRegistry = inputProfile == InputProfile.Pointer && LocalDesktopShortcutRegistry.current != null

    // 控件可见性状态管理（与 PlayerPageLockOverlay 复用共享控制器）
    val visibilityController = rememberOverlayVisibilityController()
    val visibilityState = visibilityController.visibilityState
    val rootFocusRequester = remember { FocusRequester() }
    val playPauseFocusRequester = remember { FocusRequester() }
    val speedValueFocusRequester = remember { FocusRequester() }
    var restoreSpeedValueFocusVersion by remember { mutableIntStateOf(0) }
    var pendingPlayPauseFocus by remember { mutableStateOf(false) }
    var menuDismissSignal by remember { mutableIntStateOf(0) }
    var consumedKeyUpKey by remember { mutableStateOf<Key?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var overlayViewportSize by remember { mutableStateOf(IntSize.Zero) }
    // overlay 根在其所属 Compose 窗口内的左上角坐标（物理像素）。Popup 的定位以**所属窗口**坐标系为准，
    // 而本 overlay 在不同后端下相对窗口的位置不同：mpv 后端 overlay 独占一个正好覆盖视频区的窗口，原点即
    // 窗口 (0,0)；mediamp 后端 overlay 是主窗口 Compose 树内的普通层，被侧边栏/标题栏/内容区 padding 推离
    // 窗口原点。侧边弹窗（选集/弹幕抽屉、下拉菜单）此前按窗口 (0,0)==视口原点定位，故 mediamp 下整体偏移
    // （距侧边留空、y 轴上溢下不达底）。下发实测原点，供 Popup 定位补偿该偏移。
    var overlayWindowOrigin by remember { mutableStateOf(IntOffset.Zero) }
    // 常驻倍速控件展开态：点数值按钮拉伸为 0.25 档轮盘。展开时暂停自动隐藏并挂空 Touch 手势层
    // （与 menuExpanded 同口径），避免轮盘滑动与手势/淡出竞争。收起后恢复常规行为。
    var speedWheelExpanded by remember { mutableStateOf(false) }
    // 倍速胶囊收起↔展开过渡进行中标记（B-Q10）：由 PlayerSpeedColumn 经 onTransitioningChange 回传。
    // 过渡期间与 speedWheelExpanded 同口径暂停自动隐藏，避免伸展动画中途被淡出打断。
    var speedTransitioning by remember { mutableStateOf(false) }
    // 桌面音量滑块拖动中标记：拖动期间暂停自动隐藏，松手后恢复计时。
    var volumeDragging by remember { mutableStateOf(false) }

    // 移动端（Touch）手势的瞬时 HUD 状态：activeGesture 标记当前拖动种类（决定显示哪个 HUD 及其对侧半屏
    // 位置）；seekPreview 承载水平拖动的目标/总时长/带符号增量预览。二者随拖动开始出现、抬指清空，不引入
    // 任何计时器或残留时长阈值（见 ADR-0037）。
    var activeGesture by remember { mutableStateOf<PlayerGestureKind?>(null) }
    var seekPreview by remember { mutableStateOf<PlayerSeekPreview?>(null) }

    // pointerInput(Unit) 仅在首次组合捕获一次 lambda；手势内读取的最新值/回调经 rememberUpdatedState 透传
    // （State 身份稳定，读 .value 恒为最新），避免换集/参数变化后手势仍用旧值。
    // 位置 provider 同样经 rememberUpdatedState 透传；这里只保存 provider，不在组合期读取位置值。
    val positionProviderState = rememberUpdatedState(positionProvider)
    val stateState = rememberUpdatedState(state)
    val pageLockState = rememberUpdatedState(pageLock)
    val onPlayPauseState = rememberUpdatedState(onPlayPause)
    val isFullscreenState = rememberUpdatedState(isFullscreen)
    val onToggleFullscreenState = rememberUpdatedState(onToggleFullscreen)
    val onToggleStatsState = rememberUpdatedState(onToggleStats)
    val showEpisodeNavigationState = rememberUpdatedState(showEpisodeNavigation)
    val onPlayPreviousState = rememberUpdatedState(onPlayPrevious)
    val onPlayNextState = rememberUpdatedState(onPlayNext)
    val brightnessState = rememberUpdatedState(brightnessFraction)
    val volumeState = rememberUpdatedState(volumeFraction)
    val onSeekState = rememberUpdatedState(onSeek)
    val onStopState = rememberUpdatedState(onStop)
    val onBrightnessState = rememberUpdatedState(onBrightnessChange)
    val onVolumeState = rememberUpdatedState(onVolumeChange)
    val desktopVolumeStateState = rememberUpdatedState(desktopVolumeState)
    val onDesktopVolumeChangeState = rememberUpdatedState(onDesktopVolumeChange)
    val optionsState = rememberUpdatedState(interactionOptions)
    val speedBoostState = rememberUpdatedState(speedBoost)
    // 长按加速的「基准倍率」来源：pointerInput(Unit) 只捕获一次 lambda，故当前倍率经 rememberUpdatedState 取最新值，
    // 避免用到首帧的陈旧值。长按期间宿主忽略 SpeedChanged 回报，故这里读到的恒为加速前基准（Q9 相对加速的原点）。
    val currentSpeedState = rememberUpdatedState(currentSpeed)
    val onSpeedSelectedState = rememberUpdatedState(onSpeedSelected)

    // 长按加速指示器当前显示倍率：非空即在 HUD 居中显示「x.x× »」；长按触发时出现、滑动调速刷新、松手清空。
    var longPressSpeedLabel by remember { mutableStateOf<Float?>(null) }
    var toggleBoostActive by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current

    fun toggleSpeedBoost() {
        val controller = speedBoostState.value ?: return
        if (toggleBoostActive) {
            toggleBoostActive = false
            longPressSpeedLabel = null
            controller.onEnd()
        } else {
            val absolute = longPressBoostedSpeed(
                currentSpeedState.value.rate,
                optionsState.value.longPressSpeedMultiplier,
            )
            toggleBoostActive = true
            longPressSpeedLabel = absolute
            controller.onStart(absolute)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (toggleBoostActive) {
                toggleBoostActive = false
                longPressSpeedLabel = null
                speedBoostState.value?.onEnd?.invoke()
            }
        }
    }

    // 自动隐藏只影响控件可见性，不作为业务超时或失败判定；倍速轮盘展开、菜单展开、音量滑块拖动、键盘/遥控焦点停留在子控件上或
    // 用户关闭自动隐藏时暂停倒计时（WCAG 2.2 SC 2.2.1 / SC 2.4.7）；鼠标/触屏点击后残留的焦点不阻断自动隐藏。
    val forceVisible =
        state != PlayerState.Playing || menuExpanded || speedWheelExpanded || speedTransitioning || volumeDragging
    val shouldAutoHide = !forceVisible && !visibilityController.shouldPauseAutoHideForFocus
    OverlayAutoHideEffect(
        controller = visibilityController,
        shouldAutoHide = shouldAutoHide,
        autoHideDelay = interactionOptions.autoHideTimeout,
        forceVisible = forceVisible,
    )

    // 键盘/遥控唤醒后等待控件条重新组合，再将焦点落到主播放/暂停按钮（复用 PlayerPageLockOverlay 的 pendingFocus 模式）。
    LaunchedEffect(visibilityState, visibilityController.pendingFocus) {
        if (visibilityController.consumePendingFocus()) {
            try {
                playPauseFocusRequester.requestFocus()
            } catch (error: CancellationException) {
                throw error
            } catch (_: IllegalStateException) {
                // 节点尚未完成附着时忽略。
            }
        }
    }

    // 首次进入组合时：Remote 档位将初始焦点落到 Play/Pause，确保方向键立即可用；
    // 其余档位将焦点落在可聚焦的根唤醒目标上（isFocused=true，hasDescendantFocus=false，不影响初始自动隐藏），
    // 确保用户无需先点按即可直接响应键盘导航或 Escape/Back。
    LaunchedEffect(inputProfile) {
        if (inputProfile == InputProfile.Remote) {
            pendingPlayPauseFocus = true
        } else {
            try {
                rootFocusRequester.requestFocus()
            } catch (error: CancellationException) {
                throw error
            } catch (_: IllegalStateException) {
                // 节点尚未完成附着时忽略。
            }
        }
    }

    // 控件进入 Hidden 后将焦点保持在可聚焦的根唤醒目标上，确保后续首次 Tab / 方向键 / Enter / Space / Menu / 媒体键
    // 即可直接命中 onPreviewKeyEvent 唤醒控件，而不影响 PlayerPositionReadScope 零重组语义。
    LaunchedEffect(visibilityState) {
        if (visibilityState == OverlayVisibilityState.Hidden) {
            try {
                rootFocusRequester.requestFocus()
            } catch (error: CancellationException) {
                throw error
            } catch (_: IllegalStateException) {
                // 节点尚未完成附着时忽略。
            }
        }
    }

    // Remote 档位初始进入或关闭弹层/倍速轮盘后将焦点移交到 Play/Pause 按钮（不改变 isKeyboardFocusActive）。
    LaunchedEffect(pendingPlayPauseFocus, visibilityState) {
        if (pendingPlayPauseFocus && visibilityState != OverlayVisibilityState.Hidden) {
            try {
                playPauseFocusRequester.requestFocus()
            } catch (error: CancellationException) {
                throw error
            } catch (_: IllegalStateException) {
                // 节点尚未完成附着时忽略。
            }
            pendingPlayPauseFocus = false
        }
    }

    LaunchedEffect(visibilityState, onVisibilityStateChange) {
        onVisibilityStateChange?.invoke(visibilityState)
    }
    DisposableEffect(onVisibilityStateChange) {
        onDispose {
            onVisibilityStateChange?.invoke(OverlayVisibilityState.Visible)
        }
    }

    // 计算控件透明度
    val targetAlpha = when (visibilityState) {
        OverlayVisibilityState.Visible -> 1f
        OverlayVisibilityState.FadingOut -> 0f
        OverlayVisibilityState.Hidden -> 0f
    }
    val overlayAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = OverlayFadeDuration.inWholeMilliseconds.toInt()),
        label = "overlayAlpha",
    )

    // 用户交互处理
    fun onUserInteraction() {
        visibilityController.onInteraction()
    }

    fun seekByDelta(deltaMs: Long) {
        val target = computeStepSeekTarget(
            position = positionProviderState.value(),
            delta = deltaMs.milliseconds,
        )
        onUserInteraction()
        onSeekState.value(target)
    }

    // Priority 2: Dismiss open player menus, side sheets, or speed wheel on Escape (Pointer / desktop).
    DesktopShortcutHandler(
        scope = ShortcutScope.PlayerMenuOrSheet,
        enabled = inputProfile == InputProfile.Pointer && !pageLock.isLocked && (menuExpanded || speedWheelExpanded),
    ) { event ->
        if (pageLockState.value.isLocked) return@DesktopShortcutHandler false
        if (event.type == KeyEventType.KeyDown && event.isUnmodified && event.key == Key.Escape) {
            if (!event.isRepeat) {
                if (menuExpanded) {
                    menuDismissSignal += 1
                    menuExpanded = false
                }
                if (speedWheelExpanded) {
                    speedWheelExpanded = false
                    restoreSpeedValueFocusVersion += 1
                }
                onUserInteraction()
            }
            true
        } else {
            false
        }
    }

    // Priority 3: Desktop player overlay playback controls and fullscreen Escape (Pointer / desktop).
    DesktopShortcutHandler(
        scope = ShortcutScope.PlayerOverlay,
        enabled = inputProfile == InputProfile.Pointer && !pageLock.isLocked,
    ) { event ->
        if (pageLockState.value.isLocked) return@DesktopShortcutHandler false
        if (event.type != KeyEventType.KeyDown) return@DesktopShortcutHandler false
        when {
            event.isUnmodified -> when (event.key) {
                Key.Spacebar, Key.K -> {
                    if (stateState.value == PlayerState.Released) return@DesktopShortcutHandler false
                    if (!event.isRepeat) {
                        onUserInteraction()
                        onPlayPauseState.value()
                    }
                    true
                }

                Key.DirectionLeft -> {
                    if (stateState.value == PlayerState.Released) return@DesktopShortcutHandler false
                    seekByDelta(-5_000L)
                    true
                }

                Key.DirectionRight -> {
                    if (stateState.value == PlayerState.Released) return@DesktopShortcutHandler false
                    seekByDelta(5_000L)
                    true
                }

                Key.J -> {
                    if (stateState.value == PlayerState.Released) return@DesktopShortcutHandler false
                    seekByDelta(-10_000L)
                    true
                }

                Key.L -> {
                    if (stateState.value == PlayerState.Released) return@DesktopShortcutHandler false
                    seekByDelta(10_000L)
                    true
                }

                Key.F -> {
                    val toggleFullscreen = onToggleFullscreenState.value ?: return@DesktopShortcutHandler false
                    if (!event.isRepeat) {
                        onUserInteraction()
                        toggleFullscreen()
                    }
                    true
                }

                Key.I -> {
                    val toggleStats = onToggleStatsState.value ?: return@DesktopShortcutHandler false
                    if (!event.isRepeat) {
                        onUserInteraction()
                        toggleStats()
                    }
                    true
                }

                Key.Escape -> {
                    val toggleFullscreen = onToggleFullscreenState.value
                    if (isFullscreenState.value && toggleFullscreen != null) {
                        if (!event.isRepeat) {
                            onUserInteraction()
                            toggleFullscreen()
                        }
                        true
                    } else {
                        false
                    }
                }

                else -> false
            }

            event.isShiftPressed && !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed -> when (event.key) {
                Key.P -> {
                    val playPrevious = onPlayPreviousState.value
                    if (!showEpisodeNavigationState.value || playPrevious == null) {
                        return@DesktopShortcutHandler false
                    }
                    if (!event.isRepeat) {
                        onUserInteraction()
                        playPrevious()
                    }
                    true
                }

                Key.N -> {
                    val playNext = onPlayNextState.value
                    if (!showEpisodeNavigationState.value || playNext == null) {
                        return@DesktopShortcutHandler false
                    }
                    if (!event.isRepeat) {
                        onUserInteraction()
                        playNext()
                    }
                    true
                }

                else -> false
            }

            else -> false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag(PlayerOverlayRootTestTag)
            .focusRequester(rootFocusRequester)
            .onFocusChanged { focusState ->
                visibilityController.onFocusChanged(
                    hasDescendantFocus = focusState.hasFocus && !focusState.isFocused,
                )
            }
            .onPreviewKeyEvent { event ->
                if (pageLockState.value.isLocked) {
                    return@onPreviewKeyEvent false
                }
                // 仅跳过由 DesktopShortcutRegistry 接管的桌面快捷键，避免二次处理；
                // 媒体键与隐藏态唤醒等未由注册器消费的事件继续沿用浮层分发逻辑。
                if (hasDesktopShortcutRegistry && isDesktopRegistryOwnedOverlayKey(event)) {
                    return@onPreviewKeyEvent false
                }
                val key = event.key
                if (event.type == KeyEventType.KeyUp && consumedKeyUpKey == key) {
                    consumedKeyUpKey = null
                    return@onPreviewKeyEvent true
                }
                if (event.type != KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent false
                }

                val hasSystemModifier = event.isAltPressed || event.isCtrlPressed || event.isMetaPressed
                if (hasSystemModifier) {
                    return@onPreviewKeyEvent false
                }

                val isVisible = visibilityState == OverlayVisibilityState.Visible
                val hasOpenModal = speedWheelExpanded || menuExpanded
                val useDesktopVolumeShortcut =
                    inputProfile == InputProfile.Pointer &&
                        desktopVolumeStateState.value != null &&
                        onDesktopVolumeChangeState.value != null
                val shortcutVolumeFraction = if (useDesktopVolumeShortcut) {
                    desktopVolumeStateState.value!!.volumePercent / 100f
                } else {
                    volumeState.value
                }
                val shortcutOnVolumeChange: ((Float) -> Unit)? = if (useDesktopVolumeShortcut) {
                    { fraction ->
                        onDesktopVolumeChangeState.value?.invoke(
                            (fraction.coerceIn(0f, 1f) * 100f).roundToInt(),
                        )
                    }
                } else {
                    onVolumeState.value
                }
                if (
                    handlePlayerOverlayKeyEvent(
                        event = event,
                        inputProfile = inputProfile,
                        isLocked = pageLock.isLocked,
                        menuOrWheelOpen = hasOpenModal,
                        positionProvider = positionProviderState.value,
                        onSeek = onSeekState.value,
                        volumeFraction = shortcutVolumeFraction,
                        onVolumeChange = shortcutOnVolumeChange,
                        currentSpeed = currentSpeedState.value,
                        onSpeedSelected = onSpeedSelectedState.value,
                        onToggleSpeedBoost = speedBoostState.value?.let { { toggleSpeedBoost() } },
                        onUserInteraction = {
                            if (!isVisible) {
                                visibilityController.wakeAndRequestFocus()
                            } else {
                                visibilityController.onKeyboardInteraction()
                            }
                        },
                    )
                ) {
                    consumedKeyUpKey = key
                    return@onPreviewKeyEvent true
                }

                val action = mapPlayerKeyEventToAction(
                    event = event,
                    overlayVisible = isVisible,
                    hasOpenModal = hasOpenModal,
                )

                if (action != null) {
                    when (action) {
                        PlayerKeyAction.WakeOverlay -> {
                            if (!isVisible) {
                                visibilityController.wakeAndRequestFocus()
                            } else {
                                visibilityController.onKeyboardInteraction()
                            }
                        }

                        PlayerKeyAction.TogglePlayPause -> {
                            if (!isVisible) {
                                visibilityController.wakeAndRequestFocus()
                            } else {
                                visibilityController.onKeyboardInteraction()
                            }
                            if (stateState.value != PlayerState.Released) {
                                onPlayPauseState.value()
                            }
                        }

                        PlayerKeyAction.Play -> {
                            if (!isVisible) {
                                visibilityController.wakeAndRequestFocus()
                            } else {
                                visibilityController.onKeyboardInteraction()
                            }
                            val currentState = stateState.value
                            if (currentState != PlayerState.Released && !playerShowsPauseAction(currentState)) {
                                onPlayPauseState.value()
                            }
                        }

                        PlayerKeyAction.Pause -> {
                            if (!isVisible) {
                                visibilityController.wakeAndRequestFocus()
                            } else {
                                visibilityController.onKeyboardInteraction()
                            }
                            val currentState = stateState.value
                            if (currentState != PlayerState.Released && playerShowsPauseAction(currentState)) {
                                onPlayPauseState.value()
                            }
                        }

                        PlayerKeyAction.Stop -> {
                            if (!isVisible) {
                                visibilityController.wakeAndRequestFocus()
                            } else {
                                visibilityController.onKeyboardInteraction()
                            }
                            if (stateState.value != PlayerState.Released) {
                                onStopState.value()
                            }
                        }

                        is PlayerKeyAction.StepSeek -> {
                            if (!isVisible) {
                                visibilityController.wakeAndRequestFocus()
                            } else {
                                visibilityController.onKeyboardInteraction()
                            }
                            if (stateState.value != PlayerState.Released) {
                                val target = computeStepSeekTarget(
                                    position = positionProviderState.value(),
                                    delta = action.delta,
                                )
                                onSeekState.value(target)
                            }
                        }

                        PlayerKeyAction.NextEpisode -> {
                            if (!isVisible) {
                                visibilityController.wakeAndRequestFocus()
                            } else {
                                visibilityController.onKeyboardInteraction()
                            }
                            onPlayNextState.value?.invoke()
                        }

                        PlayerKeyAction.PreviousEpisode -> {
                            if (!isVisible) {
                                visibilityController.wakeAndRequestFocus()
                            } else {
                                visibilityController.onKeyboardInteraction()
                            }
                            onPlayPreviousState.value?.invoke()
                        }

                        PlayerKeyAction.DismissModal -> {
                            if (speedWheelExpanded) {
                                speedWheelExpanded = false
                                visibilityController.onKeyboardInteraction()
                                if (inputProfile == InputProfile.Remote) {
                                    pendingPlayPauseFocus = true
                                } else {
                                    restoreSpeedValueFocusVersion += 1
                                }
                            } else if (menuExpanded) {
                                menuDismissSignal += 1
                                menuExpanded = false
                                visibilityController.onKeyboardInteraction()
                                pendingPlayPauseFocus = true
                            }
                        }
                    }
                    consumedKeyUpKey = key
                    return@onPreviewKeyEvent true
                }

                if (!isVisible && isOverlayWakeKey(key)) {
                    consumedKeyUpKey = key
                    visibilityController.wakeAndRequestFocus()
                    return@onPreviewKeyEvent true
                }

                if (isVisible && isOverlayDismissKey(key) && !hasOpenModal) {
                    consumedKeyUpKey = key
                    visibilityController.hideNow()
                    try {
                        rootFocusRequester.requestFocus()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: IllegalStateException) {
                        // 节点尚未完成附着时忽略。
                    }
                    return@onPreviewKeyEvent true
                }

                if (isVisible) {
                    visibilityController.onKeyboardInteraction()
                }
                false
            }
            .focusable()
            .onSizeChanged { overlayViewportSize = it }
            // overlay 根在**宿主窗口**中的左上原点（像素）。Popup 的 PopupPositionProvider 收到的
            // windowSize/anchorBounds 均为窗口坐标系；MediaMP 路径下 overlay 处于主窗口 Compose 树内，
            // 被侧边栏 / 标题栏 / 内容内边距挤到窗口非零偏移处，故侧栏抽屉与下拉菜单须按此原点平移，才能
            // 贴合真实播放视口（mpv 路径 overlay 独占一个恰好覆盖视口的窗口，原点恒 (0,0)，平移为零、无回归）。
            .onGloballyPositioned { coordinates ->
                overlayWindowOrigin = coordinates.positionInWindow().let { position ->
                    IntOffset(position.x.toInt(), position.y.toInt())
                }
            }
            // 指针/遥控档位：移动或按下即唤醒控件（桌面移动鼠标显控件）。触摸档位不在此唤醒——触摸的
            // 「点按唤醒」与「拖动只显 HUD、不弹控件」由下方 Touch 专用手势层统一处理（见 ADR-0037 Q10）。
            .pointerInput(inputProfile) {
                if (inputProfile != InputProfile.Touch) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            when (event.type) {
                                PointerEventType.Move,
                                PointerEventType.Press,
                                -> visibilityController.onPointerInteraction()
                            }
                        }
                    }
                }
            }
            // 双击切换全屏：仅指针环境（桌面）生效；触摸/遥控不绑定双击手势。
            .then(
                if (inputProfile == InputProfile.Pointer && onToggleFullscreen != null) {
                    Modifier.pointerInput(onToggleFullscreen) {
                        detectTapGestures(
                            onDoubleTap = {
                                onUserInteraction()
                                onToggleFullscreen()
                            },
                        )
                    }
                } else {
                    Modifier
                },
            )
            // 移动端（Touch）手势层：水平拖动比例 seek、左半屏竖向调亮度、右半屏竖向调音量、点按唤醒控件。
            // 菜单/面板展开（menuExpanded）时挂空 Modifier 暂停手势，避免与弹层交互冲突（见 ADR-0037 Q15）。
            .then(
                if (inputProfile == InputProfile.Touch && !menuExpanded && !speedWheelExpanded) {
                    Modifier.pointerInput(Unit) {
                        detectPlayerTouchGestures(
                            currentPositionMillis = { positionProviderState.value().position.inWholeMilliseconds },
                            currentDurationMillis = { positionProviderState.value().duration?.inWholeMilliseconds ?: 0L },
                            // 亮度/音量手势门控：开关关闭时把 fraction 视作 null，直接落入既有「惰性手势」路径
                            // （不预览、不提交、不显 HUD），无需改动手势识别与换算数学。
                            currentBrightness = {
                                if (optionsState.value.brightnessGestureEnabled) brightnessState.value else null
                            },
                            currentVolume = {
                                if (optionsState.value.volumeGestureEnabled) volumeState.value else null
                            },
                            // 横向进度手势门控：关闭时该手势惰性化（仅消费事件，不 seek）。
                            seekEnabled = { optionsState.value.seekGestureEnabled },
                            onSeekPreview = { seekPreview = it },
                            onSeekCommit = { millis -> onSeekState.value(millis.milliseconds) },
                            onBrightness = { fraction -> onBrightnessState.value?.invoke(fraction) },
                            onVolume = { fraction -> onVolumeState.value?.invoke(fraction) },
                            onGestureChange = { activeGesture = it },
                            onTap = { onUserInteraction() },
                            // 长按加速门控：总开关开 + 回调holder 就绪（引擎支持变速且已接线）才启用。
                            longPressSpeedEnabled = {
                                optionsState.value.longPressSpeedEnabled && speedBoostState.value != null
                            },
                            longPressMultiplier = { optionsState.value.longPressSpeedMultiplier },
                            longPressSlideAdjustEnabled = { optionsState.value.longPressSlideAdjustEnabled },
                            // Q9 相对加速：长按倍率不再作为绝对目标速度下发，而是乘到「加速前基准倍率」上，
                            // 再夹到播放器上限 4.0×（PlaybackSpeedMaxPercent）。基准为 1.0× 时行为与旧逻辑一致（零回归）；
                            // 基准为 1.5× 时 2× 长按得到 3.0×。HUD 显示的是最终绝对速度而非配置倍率。
                            onLongPressStart = { multiplier ->
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                val absolute = longPressBoostedSpeed(currentSpeedState.value.rate, multiplier)
                                longPressSpeedLabel = absolute
                                speedBoostState.value?.onStart?.invoke(absolute)
                            },
                            onLongPressAdjust = { multiplier ->
                                val absolute = longPressBoostedSpeed(currentSpeedState.value.rate, multiplier)
                                longPressSpeedLabel = absolute
                                speedBoostState.value?.onAdjust?.invoke(absolute)
                            },
                            onLongPressEnd = {
                                longPressSpeedLabel = null
                                speedBoostState.value?.onEnd?.invoke()
                            },
                        )
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        // 顶部居中：缓冲/加载转圈（仅缓冲或加载时显示，自身门控，不受控件自动隐藏影响）
        PlaybackStateBanner(
            state = state,
            buffering = buffering,
            strings = strings,
            contentColor = Color.White,
            modifier = Modifier.align(Alignment.Center),
        )

        // 顶部状态栏（可自动隐藏，跟随控件淡出）：全屏时左上角显示退出按钮，logo 任意状态/平台都显示。
        if (visibilityState != OverlayVisibilityState.Hidden) {
            PlayerOverlayTopBar(
                showExit = isFullscreen,
                logoUrl = logoUrl.takeIf { interactionOptions.showLogo },
                contentColor = Color.White,
                strings = strings,
                alpha = overlayAlpha,
                onExit = {
                    onUserInteraction()
                    onExit()
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.55f * overlayAlpha),
                                Color.Transparent,
                            ),
                        ),
                    )
                    .padding(horizontal = spacingL, vertical = spacingM),
            )
        }

        // 顶部右上角常驻信息簇：系统时间 / 缓冲速度 / 电量。各项按对应开关 + 数据非空分别显隐；
        // 常驻显示（不随控件自动隐藏），与左上角可隐藏顶栏相互独立。见 ADR-0038。
        PlayerOverlayInfoCluster(
            showSystemTime = interactionOptions.showSystemTime,
            showBufferSpeed = interactionOptions.showBufferSpeed,
            showBattery = interactionOptions.showBattery,
            downloadRateBytesPerSec = buffering.downloadRateBytesPerSec,
            batteryPercent = batteryPercent,
            contentColor = Color.White,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(horizontal = spacingL, vertical = spacingM),
        )

        // 底部对齐：控件条（可自动隐藏）。位置透传到 TimelineControl 内部再于独立读取作用域内订阅，
        // 避免位置事件重跑整条 PlayerOverlayControls 与 PlayerControlRow。
        if (visibilityState != OverlayVisibilityState.Hidden) {
            val versionNameContext = remember(mediaTitle, episodeContext) {
                overlayVersionNameContext(mediaTitle, episodeContext)
            }
            CompositionLocalProvider(LocalOverlayWindowOrigin provides overlayWindowOrigin) {
                PlayerOverlayControls(
                    state = state,
                    positionProvider = positionProvider,
                    cachedRanges = buffering.cachedRanges,
                    tracks = tracks,
                    selected = selected,
                    sources = sources,
                    commandError = commandError,
                    onDismissCommandError = onDismissCommandError,
                    seekPreviewImageUrl = seekPreviewImageUrl,
                    showSeekPreviewThumbnails = interactionOptions.showSeekPreviewThumbnails,
                    onPlayPause = {
                        onUserInteraction()
                        onPlayPause()
                    },
                    onSeek = { seekPos ->
                        onUserInteraction()
                        onSeek(seekPos)
                    },
                    onVideoSelected = {
                        onUserInteraction()
                        onVideoSelected(it)
                    },
                    onAudioSelected = {
                        onUserInteraction()
                        onAudioSelected(it)
                    },
                    onSubtitleSelected = {
                        onUserInteraction()
                        onSubtitleSelected(it)
                    },
                    onSourceSelected = {
                        onUserInteraction()
                        onSourceSelected(it)
                    },
                    onToggleStats = onToggleStats?.let { toggle ->
                        {
                            onUserInteraction()
                            toggle()
                        }
                    },
                    isFullscreen = isFullscreen,
                    onToggleFullscreen = onToggleFullscreen?.let { toggle ->
                        {
                            onUserInteraction()
                            toggle()
                        }
                    },
                    onMenuExpandedChange = { expanded ->
                        val wasExpanded = menuExpanded
                        menuExpanded = expanded
                        onUserInteraction()
                        if (wasExpanded && !expanded && inputProfile == InputProfile.Remote) {
                            pendingPlayPauseFocus = true
                        }
                    },
                    episodeLabel = episodeLabel,
                    showEpisodeNavigation = showEpisodeNavigation,
                    onPlayPrevious = onPlayPrevious?.let { play ->
                        {
                            onUserInteraction()
                            play()
                        }
                    },
                    onPlayNext = onPlayNext?.let { play ->
                        {
                            onUserInteraction()
                            play()
                        }
                    },
                    episodeContext = episodeContext,
                    versionNameContext = versionNameContext,
                    onPlayEpisode = onPlayEpisode?.let { play ->
                        { episodeId ->
                            onUserInteraction()
                            play(episodeId)
                        }
                    },
                    danmakuPanelContent = danmakuPanelContent,
                    danmakuIconState = danmakuIconState,
                    desktopVolumeState = desktopVolumeState,
                    onDesktopVolumeChange = onDesktopVolumeChange?.let { changeVolume ->
                        { percent ->
                            onUserInteraction()
                            changeVolume(percent)
                        }
                    },
                    onDesktopMuteToggle = onDesktopMuteToggle?.let { toggleMute ->
                        {
                            onUserInteraction()
                            toggleMute()
                        }
                    },
                    onVolumeDraggingChange = { dragging ->
                        volumeDragging = dragging
                        onUserInteraction()
                    },
                    volumeFraction = volumeFraction,
                    onVolumeChange = onVolumeChange?.let { change ->
                        { fraction ->
                            onUserInteraction()
                            change(fraction)
                        }
                    },
                    brightnessFraction = brightnessFraction,
                    onBrightnessChange = onBrightnessChange?.let { change ->
                        { fraction ->
                            onUserInteraction()
                            change(fraction)
                        }
                    },
                    videoEnhancementMode = videoEnhancementMode,
                    onVideoEnhancementModeSelected = onVideoEnhancementModeSelected?.let { select ->
                        { mode ->
                            onUserInteraction()
                            select(mode)
                        }
                    },
                    playPauseFocusRequester = playPauseFocusRequester,
                    menuDismissSignal = menuDismissSignal,
                    onFocusActivity = {
                        if (visibilityState != OverlayVisibilityState.Hidden) {
                            onUserInteraction()
                        }
                    },
                    strings = strings,
                    contentColor = Color.White,
                    errorColor = MaterialTheme.colorScheme.error,
                    alpha = overlayAlpha,
                    overlayViewportSize = overlayViewportSize,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.Black.copy(alpha = 0.72f * overlayAlpha),
                                ),
                            ),
                        )
                        .padding(horizontal = spacingL, vertical = spacingM),
                )
            }
        }

        // 常驻倍速控件（overlay 左中部）：引擎支持变速（onSpeedSelected != null）时显示。收起态为三段圆角矩形
        // 列（加速 / 数值 / 减速），点数值展开为 0.25 档垂直轮盘。整列跟随控件自动隐藏；展开轮盘则由上方
        // speedWheelExpanded 暂停自动隐藏与 Touch 手势，直到收起。能力缺席（onSpeedSelected == null）时整列不渲染。
        if (onSpeedSelected != null && visibilityState != OverlayVisibilityState.Hidden) {
            // 展开态全屏透明 scrim：捕获轮盘之外的点击并折叠（Q7 折叠方式之二「点击外部」）。放在轮盘列之前，
            // 故 z 序在其之下——列上的点击照常命中，列外任意点击落到 scrim 被消费折叠。仅展开时存在。
            if (speedWheelExpanded) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures {
                                speedWheelExpanded = false
                                onUserInteraction()
                            }
                        },
                )
            }
            PlayerSpeedColumn(
                currentSpeed = currentSpeed,
                expanded = speedWheelExpanded,
                onExpandedChange = { expanded ->
                    speedWheelExpanded = expanded
                    onUserInteraction()
                },
                onSpeedSelected = { rate ->
                    onUserInteraction()
                    onSpeedSelected(rate)
                },
                onTransitioningChange = { speedTransitioning = it },
                speedBoostActive = toggleBoostActive,
                onToggleSpeedBoost = speedBoost?.let {
                    {
                        onUserInteraction()
                        toggleSpeedBoost()
                    }
                },
                strings = strings,
                contentColor = Color.White,
                alpha = overlayAlpha,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = spacingL),
                valueButtonFocusRequester = speedValueFocusRequester,
                restoreValueFocusVersion = restoreSpeedValueFocusVersion,
            )
        }

        // 右侧中部：锁定 / 截图两个入口（纵向，锁定在上、截图在下）。走共享 PlayerSideActionColumn，
        // 使几何与锁定层（PlayerPageLockOverlay）的解除按钮**同源**——同一 48dp 槽 + 同一间距，
        // 锁定前后上槽落在同一矩形。与底栏同口径跟随 overlayAlpha 淡入淡出、Hidden 时不组合；
        // 锁定态整棵 overlay 已提前 return（整列不组合）。位置相对**播放器区域**（本 Box）垂直居中、右对齐：
        // 窗口态与全屏态一致，且避开底栏（已移出）与顶部右上的 Anime4K / 信息簇。
        if (visibilityState != OverlayVisibilityState.Hidden && (onRequestLock != null || onScreenshot != null)) {
            PlayerSideActionColumn(
                top = onRequestLock?.let { request ->
                    PlayerSideAction(
                        icon = Icons.Filled.Lock,
                        label = strings.lock,
                        onClick = {
                            onUserInteraction()
                            request()
                        },
                    )
                },
                bottom = onScreenshot?.let { take ->
                    // 能力已由宿主门控（onScreenshot 非空＝后端支持截图 + 平台有保存器 + 有视频轨）；
                    // 这里叠加忙态 / 换集窗口 / 锁定前置的可用性：这些时刻入口可见但禁用，不排队也不隐藏。
                    PlayerSideAction(
                        icon = Icons.Filled.PhotoCamera,
                        label = strings.screenshot,
                        enabled = screenshotEnabled && state != PlayerState.Released,
                        onClick = {
                            onUserInteraction()
                            take()
                        },
                    )
                },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = spacingL),
                alpha = overlayAlpha,
            )
        }

        // 移动端手势 HUD：拖动中显示、抬指即隐藏，独立于控件自动隐藏。亮度/音量条显示在「对侧」半屏
        // （左调亮度→右显条、右调音量→左显条）；水平 seek 预览居中显示目标/总时长与带符号增量。
        PlayerGestureHudLayer(
            activeGesture = activeGesture,
            seekPreview = seekPreview,
            brightnessFraction = brightnessFraction,
            volumeFraction = volumeFraction,
            longPressSpeedLabel = longPressSpeedLabel,
            strings = strings,
        )
    }
}

private fun isDesktopRegistryOwnedOverlayKey(event: KeyEvent): Boolean {
    if (event.isAltPressed || event.isCtrlPressed || event.isMetaPressed) {
        return false
    }
    if (event.isShiftPressed) {
        return event.key == Key.P || event.key == Key.N
    }
    return when (event.key) {
        Key.Spacebar,
        Key.K,
        Key.DirectionLeft,
        Key.DirectionRight,
        Key.J,
        Key.L,
        Key.F,
        Key.I,
        Key.Escape,
        -> true

        else -> false
    }
}

internal fun handlePlayerOverlayKeyEvent(
    event: KeyEvent,
    inputProfile: InputProfile = InputProfile.Pointer,
    isLocked: Boolean,
    menuOrWheelOpen: Boolean,
    positionProvider: () -> PlayerPosition,
    onSeek: (Duration) -> Unit,
    volumeFraction: Float?,
    onVolumeChange: ((Float) -> Unit)?,
    currentSpeed: PlaybackSpeed,
    onSpeedSelected: ((Float) -> Unit)?,
    onToggleSpeedBoost: (() -> Unit)?,
    onUserInteraction: () -> Unit,
): Boolean {
    if (isLocked || menuOrWheelOpen) return false
    if (event.type != KeyEventType.KeyDown) return false
    if (event.isAltPressed || event.isCtrlPressed || event.isMetaPressed) return false

    // Remote 档位（TV 遥控器）下将方向键保留给焦点导航与时间轴（并兼容 #121 的遥控器分发逻辑），
    // 不在根层截获方向键作全局跳播或音量调节。
    val allowDirectionalShortcuts = inputProfile != InputProfile.Remote

    return when (event.key) {
        Key.DirectionLeft -> {
            if (!allowDirectionalShortcuts) return false
            val target = clampedSeekTarget(positionProvider(), -PlayerSeekStep) ?: return false
            onUserInteraction()
            onSeek(target)
            true
        }
        Key.DirectionRight -> {
            if (!allowDirectionalShortcuts) return false
            val target = clampedSeekTarget(positionProvider(), PlayerSeekStep) ?: return false
            onUserInteraction()
            onSeek(target)
            true
        }
        Key.DirectionUp -> {
            if (!allowDirectionalShortcuts) return false
            if (volumeFraction == null || onVolumeChange == null) return false
            onUserInteraction()
            onVolumeChange(stepLevelFraction(volumeFraction, PlayerLevelStep))
            true
        }
        Key.DirectionDown -> {
            if (!allowDirectionalShortcuts) return false
            if (volumeFraction == null || onVolumeChange == null) return false
            onUserInteraction()
            onVolumeChange(stepLevelFraction(volumeFraction, -PlayerLevelStep))
            true
        }
        Key.LeftBracket,
        Key.Minus,
        -> {
            if (onSpeedSelected == null) return false
            val next = stepPlaybackSpeedPercent((currentSpeed.rate * 100f).roundToInt(), direction = -1)
            onUserInteraction()
            if (next != null) onSpeedSelected(next / 100f)
            true
        }
        Key.RightBracket,
        Key.Equals,
        -> {
            if (onSpeedSelected == null) return false
            val next = stepPlaybackSpeedPercent((currentSpeed.rate * 100f).roundToInt(), direction = 1)
            onUserInteraction()
            if (next != null) onSpeedSelected(next / 100f)
            true
        }
        Key.B -> {
            if (onToggleSpeedBoost == null) return false
            onUserInteraction()
            onToggleSpeedBoost()
            true
        }
        else -> false
    }
}

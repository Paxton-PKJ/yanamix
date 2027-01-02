package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.Image
import kotlin.math.roundToInt
import me.paxton.yanamix.ui.adaptive.LocalIsTv
import me.paxton.yanamix.ui.foundation.image.FrostedBackdropSampler
import me.paxton.yanamix.ui.foundation.theme.FrostedPageBackground
import me.paxton.yanamix.ui.foundation.theme.LocalFrostedPageBackground
import me.paxton.yanamix.ui.foundation.theme.rememberAnimatedBackdropColor
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

private val NavigationContentCornerRadius = 24.dp
internal val TvOverscanHorizontalPadding = 48.dp
internal val TvOverscanVerticalPadding = 27.dp

// 竖屏侧边栏展开时，非侧边栏区域的浅灰色遮罩。用半透明黑表达浅灰，
// 同时让用户明确侧边栏处于展开态并可点击遮罩收起。
// internal 而非 private：通用覆盖层 YanamixSideSheet 复用同一个颜色（并列的第二层覆盖层，
// 两层遮罩深浅必须一致），故放宽可见性共用一份，而不是各写一份各自漂移。
internal val PortraitNavigationScrimColor = Color.Black.copy(alpha = 0.2f)

// 整页毛玻璃背景（媒体库 / 详情，全窗口，含侧边栏区域）呈现参数。纯 UI 呈现值、非功能限制。
// 一张背景图铺满整窗，侧边栏与内容区共用同一张图、同一裁切位置，形成连续的整窗毛玻璃底。
// - 主内容区：较强模糊 + 较低遮罩不透明度（较通透）。
// - 侧边栏：共用同一张模糊图（模糊相近），但遮罩不透明度更高（更实、更厚磨砂玻璃）。
private val NavigationFrostedBackdropBlur: Dp = 48.dp
// 主内容区 / 侧边栏遮罩不透明度默认值：与外观设置的默认一致（内容区 0.52 较通透 / 侧边栏额外叠加 0.55 更厚）。
// 实际生效值由外观设置经 [YanamixNavigationScaffold] 的 frostedContentScrimAlpha / frostedSidebarScrimAlpha 传入，
// 缺省参数时回退这些常量（供预览 / 未接线调用点使用）。
private const val DefaultNavigationFrostedContentScrimAlpha: Float = 0.52f
internal const val DefaultNavigationFrostedSidebarExtraScrimAlpha: Float = 0.55f

@Composable
fun YanamixNavigationScaffold(
    layout: YanamixNavigationLayout,
    items: List<YanamixNavigationItem>,
    compactItems: List<YanamixNavigationItem>,
    onItemSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
    showNavigation: Boolean = true,
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    snackbarHost: @Composable () -> Unit = {},
    contentTopInset: Dp = 0.dp,
    sideNavigationResetSignal: Any? = null,
    sideNavigationResetExpanded: Boolean? = null,
    // 用户主动设置的展开/收起偏好（由 app-shell 在 Splash 期间从 SettingsStore 读好后注入）。
    // null = 从未保存，使用 layout 默认值；非 null 则用该值。
    // ready=false 时仍在 Splash（showNavigation=false）；ready 变为 true 时 remember 以最终偏好重初始化，
    // 保证侧边栏首次可见即为最终态。播放器临时收起不会回调 preference change。
    sideNavigationExpandedPreference: Boolean? = null,
    sideNavigationExpandedPreferenceReady: Boolean = false,
    onSideNavigationExpandedPreferenceChange: (Boolean) -> Unit = {},
    // 整页毛玻璃背景图（媒体库 / 详情，全窗口）。非空时导航壳在侧边栏与内容区之下铺一张模糊背景图 +
    // 半透明遮罩，形成横跨整窗（含侧边栏区域）的连续毛玻璃底；侧边栏另叠更实遮罩（更厚磨砂玻璃）。
    // 为 null 时（外观开关关闭 / 非毛玻璃页）走原纯色 background，侧边栏为不透明 surface。
    frostedBackdropUrl: String? = null,
    // 用户可调的毛玻璃遮罩不透明度（仅 [frostedBackdropUrl] 非空时生效）：
    // - [frostedContentScrimAlpha]：主内容区遮罩（越低越通透）。
    // - [frostedSidebarScrimAlpha]：侧边栏在内容区遮罩之上再叠的一层（越高侧边栏越「厚」）。
    // 缺省回退呈现默认常量，供预览 / 未接线调用点使用。
    frostedContentScrimAlpha: Float = DefaultNavigationFrostedContentScrimAlpha,
    frostedSidebarScrimAlpha: Float = DefaultNavigationFrostedSidebarExtraScrimAlpha,
    // 毛玻璃背景模糊半径（dp），用户可调。
    frostedBackdropBlurDp: Float = 48f,
    /**
     * 页面过渡动画登记表。非空时整窗毛玻璃背景把换图推迟到页面过渡动画结束——两张全窗模糊图的 crossfade
     * 与页面滑动 / 淡入淡出同时跑会掉帧。仅背景层读取该状态（读它就会重组，故不上提到本函数体）。
     * 为 null（预览 / 未接线调用点）时不做该推迟，行为与接线前一致。
     */
    pageTransitions: PageTransitionRegistry? = null,
    sidebarServers: List<YanamixNavigationServerItem> = emptyList(),
    sidebarServersLoading: Boolean = false,
    sidebarServersError: String? = null,
    onSidebarServersRetry: () -> Unit = {},
    onSidebarServerSelected: (String) -> Unit = {},
    onSidebarServerRemoved: (String) -> Unit = {},
    onSidebarServersReordered: (List<String>) -> Unit = {},
    sidebarSortingExitSignal: Any? = null,
    onSidebarSortingChanged: (Boolean) -> Unit = {},
    portraitNavigationScrimContentDescription: String = appStringResource(AppStrings.navigation_close),
    /**
     * 覆盖层槽位：在**导航内容、底部导航栏与竖屏 Drawer 展开层之上**渲染，且位于毛玻璃上下文
     * （[LocalNavigationFrosted] / [LocalFrostedPageBackground]）**之内**。
     *
     * 为什么必须有这个槽位：本仓「浮层跟随侧边栏质感」的唯一实现是
     * [Modifier.navigationOverlaySurface]，而它读的是 [LocalNavigationFrosted]——那个
     * `staticCompositionLocalOf` 只在本函数内部的 `CompositionLocalProvider` 里被 provide。
     * 调用方若把覆盖层放在导航壳**外面**（同一个 `Box` 里、壳之后再画），读到的永远是默认上下文
     * （`alpha = 0`）⇒ 浮层恒为不透明平面，**结构上不可能**跟随侧边栏的毛玻璃。
     * 槽位默认空 lambda，既有调用点零改动。
     *
     * z 序：在 `when (layout)` 整块**之后**调用，因此压在内容区、底部栏与 Drawer 之上；
     * 竖屏 Drawer 是 Bottom 分支内部的 `AnimatedVisibility`，同样在槽位之下。
     */
    overlay: @Composable BoxScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val workObserver = LocalNavigationWorkObserver.current
    if (workObserver != null) ObserveNavigationComposition(workObserver, NavigationWorkStage.Shell)
    var displayedSidebarServers by remember { mutableStateOf(sidebarServers) }
    var sidebarSorting by remember { mutableStateOf(false) }
    var sidebarDragInProgress by remember { mutableStateOf(false) }
    // 拖拽起点的完整快照：取消时据此恢复本地顺序（来源可能尚未回流按钮换位，不能用来源恢复）。
    var sidebarDragStart by remember { mutableStateOf<List<YanamixNavigationServerItem>>(emptyList()) }
    var submittedSidebarOrder by remember { mutableStateOf(sidebarServers.map { it.id }) }
    var handledSortingExitSignal by remember { mutableStateOf(sidebarSortingExitSignal) }
    var previousNavigationLayout by remember { mutableStateOf(layout) }

    fun setSidebarSorting(value: Boolean) {
        if (sidebarSorting == value) return
        sidebarSorting = value
        onSidebarSortingChanged(value)
    }

    fun submitDisplayedSidebarOrder() {
        val ids = displayedSidebarServers.map { it.id }
        if (ids == submittedSidebarOrder) return
        submittedSidebarOrder = ids
        onSidebarServersReordered(ids)
    }

    fun moveSidebarServer(from: Int, to: Int) {
        displayedSidebarServers = displayedSidebarServers.moved(from, to)
        setSidebarSorting(true)
    }

    fun startSidebarDrag() {
        sidebarDragInProgress = true
        sidebarDragStart = displayedSidebarServers
    }

    fun cancelSidebarDrag() {
        displayedSidebarServers = sidebarDragStart
    }

    fun stopSidebarDrag() {
        sidebarDragInProgress = false
        setSidebarSorting(true)
        if (displayedSidebarServers.map { it.id } != sidebarDragStart.map { it.id }) {
            submitDisplayedSidebarOrder()
        }
    }

    fun exitSidebarSorting() {
        submitDisplayedSidebarOrder()
        sidebarDragInProgress = false
        setSidebarSorting(false)
    }

    val latestExitSidebarSorting = rememberUpdatedState(newValue = { exitSidebarSorting() })
    // In sorting mode, only taps not consumed by a child control exit sorting.
    val exitSortingOnUnconsumedTapModifier = if (sidebarSorting) {
        Modifier.pointerInput(sidebarSorting) {
            detectTapGestures {
                latestExitSidebarSorting.value()
            }
        }
    } else {
        Modifier
    }

    LaunchedEffect(sidebarServers) {
        if (!sidebarDragInProgress) {
            displayedSidebarServers = sidebarServers
            submittedSidebarOrder = sidebarServers.map { it.id }
        }
    }
    LaunchedEffect(sidebarSortingExitSignal) {
        if (handledSortingExitSignal != sidebarSortingExitSignal) {
            handledSortingExitSignal = sidebarSortingExitSignal
            exitSidebarSorting()
        }
    }
    LaunchedEffect(layout) {
        if (previousNavigationLayout != layout) {
            // 窗口尺寸／方向导致 Side、Rail、Bottom 形态变化时，先提交拖拽中的最终本地顺序再退出排序态。
            exitSidebarSorting()
            previousNavigationLayout = layout
        }
    }

    val modalOverlayRegistry = remember { ModalOverlayRegistry() }
    val currentSnackbarManager = LocalAppSnackbarManager.current
    val scaffoldModifier = modifier
        .observeNavigationWork(workObserver, NavigationWorkStage.Shell)
        .onPreviewKeyEvent { event ->
            if (sidebarSorting && event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                exitSidebarSorting()
                true
            } else {
                false
            }
        }
    val canOpenPortraitNavigation = showNavigation && layout == YanamixNavigationLayout.Bottom
    var portraitNavigationExpanded by remember(layout) {
        mutableStateOf(false)
    }
    var portraitNavigationDragOffsetPx by remember(layout) {
        mutableStateOf(0f)
    }
    var portraitNavigationWidthPx by remember(layout) {
        mutableStateOf(0)
    }
    // ready 从 false→true 时（Splash 内偏好读完）按最终偏好重初始化；之后用户切换只改本地 state，
    // 不再以 preference 为 key，避免写回触发 remember 重置。
    var sideNavigationExpanded by remember(layout, sideNavigationExpandedPreferenceReady) {
        mutableStateOf(
            if (sideNavigationExpandedPreferenceReady) {
                sideNavigationExpandedPreference ?: (layout == YanamixNavigationLayout.Side)
            } else {
                layout == YanamixNavigationLayout.Side
            },
        )
    }
    LaunchedEffect(sideNavigationResetSignal) {
        val resetExpanded = sideNavigationResetExpanded
        if (sideNavigationResetSignal != null && resetExpanded != null) {
            exitSidebarSorting()
            sideNavigationExpanded = resetExpanded
        }
    }
    LaunchedEffect(canOpenPortraitNavigation) {
        if (!canOpenPortraitNavigation) {
            exitSidebarSorting()
            portraitNavigationExpanded = false
        }
    }
    LaunchedEffect(portraitNavigationExpanded) {
        if (portraitNavigationExpanded) {
            portraitNavigationDragOffsetPx = 0f
        }
    }

    // 整页毛玻璃背景（外观开关开启且当前为媒体库 / 详情等提供背景图的页）：在侧边栏与内容区之下铺一张
    // 横跨整窗（含侧边栏区域）的模糊背景图 + 半透明遮罩，形成连续的整窗毛玻璃底。侧边栏 / 底部栏经
    // LocalNavigationFrosted 感知该状态，改走「透明容器 + 更实遮罩」样式（更厚磨砂玻璃），选中项用半透明容器。
    val frostedActive = frostedBackdropUrl != null
    // 整个毛玻璃可视区（背景模糊图 + 遮罩 + 侧边栏磨砂 + 内容面板透明度 + 选中项容器）随 frostedAlpha 缓动
    // 进出，而非随 frosted 布尔瞬切——进入 / 退出毛玻璃（含外观预览进出）时整片区域一起淡入淡出（220ms）。
    val frostedAlphaState = animateFloatAsState(
        targetValue = if (frostedActive) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "navigationFrostedAlpha",
    )
    // 淡出期 frostedBackdropUrl 已转 null，保留最近一张图源续渲染，使退出毛玻璃时背景随 frostedAlpha 平滑淡出
    // 而非瞬间消失。仅在有新非空图源时更新。
    var lastFrostedUrl by remember { mutableStateOf(frostedBackdropUrl) }
    LaunchedEffect(frostedBackdropUrl) {
        if (frostedBackdropUrl != null) lastFrostedUrl = frostedBackdropUrl
    }
    // ⚠️ frostedAlpha 是逐帧动画值，**导航壳的组合期一律不读它**。
    // 一旦在此函数体内裸读，整个导航壳（Scaffold / Row / BoxWithConstraints 子组合 / 内容面板 Surface）
    // 就会在进出毛玻璃的 220ms 内每帧重组一次，而这 220ms 恰好压在页面切换滑动上。
    // 规则：阶跃判定经 derivedStateOf（逐帧只重算不通知），连续量一律带着 State 进绘制期（drawBehind）。
    val frostedVisible by remember(frostedAlphaState) {
        derivedStateOf { frostedAlphaState.value > 0f }
    }
    val themeBackground = MaterialTheme.colorScheme.background
    // 两个 Scaffold 的容器底色：毛玻璃态透明，露出下方铺满整窗的模糊图（含侧边栏区域）；
    // 非毛玻璃态为不透明 background。原先经 containerColor 传入，现改为绘制期取值。
    val scaffoldContainerBackground = Modifier.drawBehind {
        drawRect(themeBackground.copy(alpha = 1f - frostedAlphaState.value))
    }
    // 内容区底色（=内容区毛玻璃遮罩）：从完全不透明 background 缓动到「background @ frostedContentScrimAlpha」半透明，
    // 露出下方模糊背景的同时保证内容可读。这是原「整窗内容遮罩」（曾画在 NavigationFrostedBackdrop 里、铺满含
    // 侧边栏的整窗）的等价替代，但**只铺在内容区**（Bottom 的内容 Box / Side 的内容面板 Surface），不再覆盖侧边栏。
    // 目的：消除侧边栏区域「内容遮罩 + 侧边栏遮罩」的双重叠加——该双重叠加会把毛玻璃态侧边栏选中高亮压暗。
    // 侧边栏此后仅受自身单层 sidebarScrimAlpha 遮罩控制。alpha = 1-(1-scrim)*frostedAlpha：
    // frostedAlpha=0 → 1（不透明），frostedAlpha=1 → frostedContentScrimAlpha（半透明）。
    val frostedContentPanelBackground = Modifier.drawBehind {
        drawRect(
            themeBackground.copy(
                alpha = 1f - (1f - frostedContentScrimAlpha) * frostedAlphaState.value,
            ),
        )
    }
    // 容器底色改走绘制期后，Material3 默认的 `contentColorFor(containerColor)` 拿不到原来的输入，
    // 故在此显式复现其逐态结果，保证内容色不变：非毛玻璃态 containerColor 恰为 colorScheme.background
    // → onBackground；毛玻璃态带 alpha、色板无匹配项 → contentColorFor 回退 LocalContentColor。
    val localContentColor = LocalContentColor.current
    val onThemeBackground = MaterialTheme.colorScheme.onBackground
    val scaffoldContentColor = if (frostedVisible) localContentColor else onThemeBackground
    // 毛玻璃背景图平均色采样（ADR-0050）：页面文本要按「真正落在它下方的那层背景」判可读性，而不是按主题
    // background——毛玻璃开启时内容区背景是「模糊图 + 用户可调遮罩」的合成结果，可以与主题极性相反，
    // 这正是亮色模式出现黑背景 / 暗色模式出现亮背景导致文本不可见的根因。
    // 采样连同该层捕获的 url 一起上报，使淡入中的新图样本覆盖旧图样本（latest-wins，与 ADR-0031 v1.7
    // 场景种子上报同构）；采样失败保留上一次成功样本，不清空。
    var backdropSample by remember { mutableStateOf<Pair<String, Image>?>(null) }
    var sampledBackdropColor by remember { mutableStateOf<Color?>(null) }
    LaunchedEffect(backdropSample) {
        val (_, image) = backdropSample ?: return@LaunchedEffect
        FrostedBackdropSampler.averageColor(image)?.let { sampledBackdropColor = it }
    }
    // 与背景层 Crossfade 同拍缓动（SceneThemeTransitionMillis），翻页换图时背景与文本判定同步过渡。
    // 持有 State 而非裸 Color：逐帧动画值若进入 FrostedPageBackground 的 equals，会让所有读该
    // CompositionLocal 的文本节点每帧重组；消费入口一律经 derivedStateOf 求阶跃结果（见 ADR-0050 决策 4）。
    val animatedBackdropColor = rememberAnimatedBackdropColor(
        sampled = sampledBackdropColor,
        themeBackground = MaterialTheme.colorScheme.background,
    )
    val frostedPageBackground = FrostedPageBackground(
        active = sampledBackdropColor != null && frostedVisible,
        backdropColor = animatedBackdropColor,
        frostedAlpha = frostedAlphaState,
        contentScrimAlpha = frostedContentScrimAlpha,
        sidebarScrimAlpha = frostedSidebarScrimAlpha,
        themeBackground = MaterialTheme.colorScheme.background,
    )
    // 静态 CompositionLocal 的值必须跨帧保持同一实例，否则整棵子树（含整页内容）无条件逐帧重组。
    // 故 remember 住，只在用户可调的侧边栏遮罩值变化时重建；逐帧 alpha 以 State 藏在对象内部。
    val frostedContext = remember(frostedAlphaState, frostedSidebarScrimAlpha) {
        NavigationFrostedContext(
            alphaState = frostedAlphaState,
            sidebarScrimAlpha = frostedSidebarScrimAlpha,
        )
    }
    val backgroundModalIsolationModifier = Modifier.modalOverlayBackgroundIsolation(
        isolated = modalOverlayRegistry.hasActiveOverlay,
    )
    val bottomBarHeightPxState = remember { mutableIntStateOf(0) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                    if (modalOverlayRegistry.hasActiveOverlay) {
                        modalOverlayRegistry.tryDismissTopmost()
                    } else {
                        currentSnackbarManager?.tryDismissCurrent() == true
                    }
                } else {
                    false
                }
            },
    ) {
        if (frostedVisible) {
            NavigationFrostedBackdrop(
                imageUrl = frostedBackdropUrl ?: lastFrostedUrl,
                blurDp = frostedBackdropBlurDp,
                pageTransitions = pageTransitions,
                onBackdropSampled = { url, image -> backdropSample = url to image },
                // graphicsLayer 的 block 在绘制期执行，读 State 只触发重绘、不触发重组。
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = frostedAlphaState.value },
            )
        }
        CompositionLocalProvider(
            LocalNavigationFrosted provides frostedContext,
            LocalFrostedPageBackground provides frostedPageBackground,
            LocalModalOverlayRegistry provides modalOverlayRegistry,
        ) {
            val isTv = LocalIsTv.current
    when (layout) {
        YanamixNavigationLayout.Bottom -> {
            val portraitNavigationTriggerFocusRequester = remember { FocusRequester() }
            Box(
                modifier = scaffoldModifier
                    .fillMaxSize()
                    .then(exitSortingOnUnconsumedTapModifier),
            ) {
                Scaffold(
                    // 毛玻璃模式下容器透明，露出下方铺满整窗的模糊背景图；否则不透明 background。
                    // 容器底色改由 scaffoldContainerBackground 在绘制期画（覆盖同一区域，含底部导航栏之下）。
                    modifier = Modifier
                        .fillMaxSize()
                        .then(scaffoldContainerBackground)
                        .then(backgroundModalIsolationModifier),
                    containerColor = Color.Transparent,
                    contentColor = scaffoldContentColor,
                    bottomBar = {
                        if (showNavigation) {
                            Box(
                                modifier = Modifier.onSizeChanged { size ->
                                    bottomBarHeightPxState.intValue = size.height
                                },
                            ) {
                                BottomNavigation(
                                    items = compactItems,
                                    onItemSelected = { id ->
                                        exitSidebarSorting()
                                        onItemSelected(id)
                                    },
                                )
                            }
                        }
                    },
                ) { padding ->
                    // 壳层只负责「竖屏根页汉堡」的顶部避让；子页返回按钮已下沉到条目内，其避让由页面内的
                    // PageBackAction 自行叠加（随页面一起滑动），故此处不再为返回预留空间。
                    val showHamburger = canOpenPortraitNavigation && backLabel == null
                    val topSafeInset = yanamixSafeDrawingTopInset()
                    val portraitActionContentTopPadding = if (topSafeInset > 0.dp) {
                        topSafeInset + spacingS + PortraitNavigationActionSize / 2
                    } else {
                        spacingS + PortraitNavigationActionSize
                    }
                    val portraitContentPadding = if (showHamburger) {
                        TopAddedPaddingValues(
                            base = padding,
                            extraTop = portraitActionContentTopPadding,
                        )
                    } else if (contentTopInset > 0.dp) {
                        TopAddedPaddingValues(base = padding, extraTop = contentTopInset)
                    } else {
                        padding
                    }
                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(
                            // 内容区毛玻璃遮罩：只铺在内容区（非底部导航栏），承接原「整窗内容遮罩」的职责。
                            // 非毛玻璃态为完全不透明 background；毛玻璃态缓动到半透明，露出下方模糊图。
                            modifier = Modifier.fillMaxSize().then(frostedContentPanelBackground),
                        ) {
                            content(portraitContentPadding)
                        }
                        // 竖屏左上角汉堡（打开导航）浮层。返回按钮已下沉到各 NavDisplay 条目内部（PageBackAction），
                        // 随页面横向滑动，不再由壳层渲染。此处仅在「根页（backLabel == null，无返回）」显示汉堡；
                        // push 到子页时 backLabel 立刻非空，汉堡 fadeOut，返回浮层随新页从右滑入完成交接。
                        PortraitNavigationAction(
                            visible = canOpenPortraitNavigation && backLabel == null,
                            onOpenNavigation = {
                                exitSidebarSorting()
                                portraitNavigationExpanded = true
                            },
                            // 聚合只看 **Bottom 区**（ADR-0072 决策 G-5）：悬浮按钮打开的是 Drawer，
                            // 而角标要回答的问题是「抽屉里有没有值得一看的东西」。Main 区项（服务器 / 媒体库 /
                            // 收藏…）是常驻导航入口，它们的角标不该把汉堡按钮点亮。
                            // 档位高低由枚举声明顺序决定（`maxByOrNull` 用 ordinal）。
                            badge = items
                                .filter { it.placement == YanamixNavigationPlacement.Bottom }
                                .mapNotNull { it.badge }
                                .maxByOrNull { it.severity },
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .yanamixSafeDrawingPadding(WindowInsetsSides.Top + WindowInsetsSides.Start)
                                .padding(start = spacingS, top = spacingS)
                                .zIndex(1f),
                            buttonFocusRequester = portraitNavigationTriggerFocusRequester,
                        )
                    }
                }
                // 竖屏侧边栏展开时需覆盖整个应用纵轴（含底部导航栏），因此遮罩与侧边栏置于
                // Scaffold 之上整窗渲染，而不是落在 Scaffold 内容槽内被底部导航栏盖住。
                YanamixInTreeModalOverlay(
                    visible = portraitNavigationExpanded,
                    onDismissRequest = {
                        exitSidebarSorting()
                        portraitNavigationDragOffsetPx = 0f
                        portraitNavigationExpanded = false
                    },
                    scrimContentDescription = portraitNavigationScrimContentDescription,
                    layerPriority = PortraitDrawerOverlayLayerPriority,
                    restoreFocusRequester = portraitNavigationTriggerFocusRequester,
                    onPreviewEscape = {
                        if (sidebarSorting) {
                            exitSidebarSorting()
                            true
                        } else {
                            false
                        }
                    },
                ) {
                    SideNavigation(
                        items = items,
                        expanded = true,
                        backLabel = backLabel,
                        onBack = onBack?.let { action ->
                            {
                                exitSidebarSorting()
                                action()
                            }
                        },
                        onExpandedChange = {
                            exitSidebarSorting()
                            portraitNavigationExpanded = it
                        },
                        onItemSelected = { id ->
                            exitSidebarSorting()
                            onItemSelected(id)
                            portraitNavigationExpanded = false
                        },
                        sidebarServers = displayedSidebarServers,
                        sidebarServersLoading = sidebarServersLoading,
                        sidebarServersError = sidebarServersError,
                        sidebarSorting = sidebarSorting,
                        onSidebarServersRetry = {
                            exitSidebarSorting()
                            onSidebarServersRetry()
                        },
                        onSidebarServerSelected = { id ->
                            exitSidebarSorting()
                            onSidebarServerSelected(id)
                            portraitNavigationExpanded = false
                        },
                        onBackgroundTap = { latestExitSidebarSorting.value() },
                        onSidebarServerRemoved = onSidebarServerRemoved,
                        onSidebarServerMoved = ::moveSidebarServer,
                        onSidebarServerMoveCommitted = ::submitDisplayedSidebarOrder,
                        onSidebarDragStarted = ::startSidebarDrag,
                        onSidebarDragCancelled = ::cancelSidebarDrag,
                        onSidebarDragStopped = ::stopSidebarDrag,
                        modifier = Modifier
                            .offset {
                                IntOffset(portraitNavigationDragOffsetPx.roundToInt(), 0)
                            }
                            .onSizeChanged { size ->
                                portraitNavigationWidthPx = size.width
                            }
                            .pointerInput(Unit) {
                                var lastHorizontalDragAmount = 0f
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        exitSidebarSorting()
                                        lastHorizontalDragAmount = 0f
                                    },
                                    onDragEnd = {
                                        if (lastHorizontalDragAmount < 0f) {
                                            portraitNavigationExpanded = false
                                        } else {
                                            portraitNavigationDragOffsetPx = 0f
                                        }
                                    },
                                    onDragCancel = {
                                        lastHorizontalDragAmount = 0f
                                        portraitNavigationDragOffsetPx = 0f
                                    },
                                    onHorizontalDrag = { change, dragAmount ->
                                        if (dragAmount != 0f) {
                                            lastHorizontalDragAmount = dragAmount
                                        }
                                        val minOffset = -portraitNavigationWidthPx.toFloat()
                                        portraitNavigationDragOffsetPx =
                                            (portraitNavigationDragOffsetPx + dragAmount).coerceIn(minOffset, 0f)
                                        change.consume()
                                    },
                                )
                            },
                        applySafeDrawingPadding = true,
                    )
                }
            }
        }
        YanamixNavigationLayout.Rail,
        YanamixNavigationLayout.Side,
        -> Scaffold(
            // 毛玻璃模式下 Scaffold 容器透明，露出 app-shell 铺在全窗口的背景图；否则不透明 background。
            // 容器底色改由 scaffoldContainerBackground 在绘制期画（覆盖同一整块 Scaffold 区域）。
            modifier = scaffoldModifier
                .then(scaffoldContainerBackground)
                .then(backgroundModalIsolationModifier),
            containerColor = Color.Transparent,
            contentColor = scaffoldContentColor,
        ) { innerPadding ->
            val tvOverscanHorizontal = if (isTv && showNavigation) TvOverscanHorizontalPadding else 0.dp
            val tvOverscanVertical = if (isTv && showNavigation) TvOverscanVerticalPadding else 0.dp
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .padding(horizontal = tvOverscanHorizontal, vertical = tvOverscanVertical),
            ) {
                // 横屏窗口下按总宽 35% 收紧侧边栏最大展开宽度，并钳制在 220dp..280dp 区间内
                // （当总宽 35% 小于 220dp 时，如 600dp 下为 210dp，优先保留 220dp 简中基线下限），
                // 避免窄横屏下扩展到 280dp 吞掉主内容区空间。
                val sideNavMaxExpandedWidth = (maxWidth * 0.35f)
                    .coerceIn(SideNavigationExpandedWidth, SideNavigationExpandedMaxWidth)
                Row(
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (showNavigation) {
                        // 横屏侧边栏只承载导航入口与侧边栏自身的展开/收起控件，不放入页面返回按钮
                        // （见 ADR-0022）：故横屏分支不向 SideNavigation 传 backLabel/onBack，
                        // 返回入口改由下方内容区左上角浮层提供。
                        SideNavigation(
                            items = items,
                            expanded = sideNavigationExpanded,
                            backLabel = null,
                            onBack = null,
                            onExpandedChange = {
                                exitSidebarSorting()
                                sideNavigationExpanded = it
                                onSideNavigationExpandedPreferenceChange(it)
                            },
                            onItemSelected = { id ->
                                exitSidebarSorting()
                                onItemSelected(id)
                            },
                            sidebarServers = displayedSidebarServers,
                            sidebarServersLoading = sidebarServersLoading,
                            sidebarServersError = sidebarServersError,
                            sidebarSorting = sidebarSorting,
                            onSidebarServersRetry = {
                                exitSidebarSorting()
                                onSidebarServersRetry()
                            },
                            onSidebarServerSelected = { id ->
                                exitSidebarSorting()
                                onSidebarServerSelected(id)
                            },
                            onBackgroundTap = { latestExitSidebarSorting.value() },
                            onSidebarServerRemoved = onSidebarServerRemoved,
                            onSidebarServerMoved = ::moveSidebarServer,
                            onSidebarServerMoveCommitted = ::submitDisplayedSidebarOrder,
                            onSidebarDragStarted = ::startSidebarDrag,
                            onSidebarDragCancelled = ::cancelSidebarDrag,
                            onSidebarDragStopped = ::stopSidebarDrag,
                            modifier = Modifier
                                .focusRestorer()
                                .focusGroup(),
                            animateWidth = true,
                            contentOverlap = NavigationContentCornerRadius,
                            maxExpandedWidth = sideNavMaxExpandedWidth,
                        )
                    }
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .focusRestorer()
                            .focusGroup(),
                    ) {
                        // 页面面板左上 / 左下角为圆角，并向左偏移 overlap 伸入侧边栏，
                        // 圆角缺口处露出底下的侧边栏色，形成页面圆角嵌入侧边栏的边界效果。
                        // 全屏只改几何取值，不切换 Scaffold/Row/Surface/content 调用结构；播放器因此保持同一
                        // composition identity。隐藏导航时 overlap/top inset 必须归零，让内容拿到完整客户区。
                        val overlap = if (showNavigation) NavigationContentCornerRadius else 0.dp
                        // 横屏返回入口已下沉到各 NavDisplay 条目内部（PageBackAction），随页面一起横向滑动
                        // （见 ADR-0022 修订注记）。壳层内容区只下发基础 contentTopInset（桌面=标题栏高度，
                        // 避开 ADR-0020 标题拖拽带）；返回浮层与其顶部避让由页面内 PageBackAction 自行叠加。
                        val contentTop = if (showNavigation) contentTopInset else 0.dp
                        Surface(
                            modifier = Modifier
                                .fillMaxHeight()
                                // 面板需向 start 方向伸入侧边栏 overlap（露出圆角缺口），同时另一侧边界精确贴到
                                // 内容区外框。requiredWidth + offset 不可靠：requiredWidth 把超出父约束的
                                // 子项居中放置，再叠加 offset 会让边界短 overlap/2。改用确定性 layout +
                                // placeRelative：以 (maxWidth + overlap) 测量并向 start 偏移 -overlap，
                                // 在 LTR 与 RTL 下都能贴合侧边栏与外边框。
                                .layout { measurable, constraints ->
                                    val overlapPx = overlap.roundToPx()
                                    val fullWidth = constraints.maxWidth + overlapPx
                                    val placeable = measurable.measure(
                                        constraints.copy(minWidth = fullWidth, maxWidth = fullWidth),
                                    )
                                    layout(constraints.maxWidth, placeable.height) {
                                        placeable.placeRelative(-overlapPx, 0)
                                    }
                                }
                                .then(exitSortingOnUnconsumedTapModifier),
                            shape = RoundedCornerShape(topStart = overlap, bottomStart = overlap),
                            // 毛玻璃模式：内容面板底色即内容区遮罩（background @ frostedContentScrimAlpha 半透明），
                            // 透出 app-shell 铺在全窗口的模糊背景形成较通透的主内容毛玻璃；非毛玻璃模式为不透明
                            // background 纯色底。此遮罩只铺在内容面板（含圆角切口精确贴合），不再覆盖侧边栏区域——
                            // 侧边栏遮罩由 SideNavigation 单独承担，消除原「整窗内容遮罩 + 侧边栏遮罩」双重叠加。
                            //
                            // 底色改走绘制期（见 frostedContentPanelBackground）后必须画在 Surface **内部**：
                            // Surface 的 `.clip(shape)` 只作用于其内容，画在外层 modifier 上会漏出方角、盖掉侧边栏圆角切口。
                            color = Color.Transparent,
                            contentColor = scaffoldContentColor,
                        ) {
                            Box(modifier = Modifier.fillMaxSize().then(frostedContentPanelBackground)) {
                                content(PaddingValues(start = overlap, top = contentTop))
                            }
                        }
                    }
                }
            }
        }
    }
        // 覆盖层槽位：必须在 when(layout) 之后（压在内容 / 底部栏 / Drawer 之上），
        // 且在 CompositionLocalProvider 之内（才读得到 LocalNavigationFrosted ⇒ 才能跟随侧边栏质感）。
        overlay()
        // 根级 Snackbar 宿主：提升到布局分支与 overlay() 之上、backgroundModalIsolationModifier 之外，
        // 使抽屉 / 侧边栏浮层打开时反馈仍可见且可由无障碍 live region 播报，同时保留底部导航避让与 TV 安全边距。
        HoistedNavigationSnackbarHost(
            layout = layout,
            showNavigation = showNavigation,
            isTv = isTv,
            bottomBarHeightPxState = bottomBarHeightPxState,
            snackbarHost = snackbarHost,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        }
    }
}

@Composable
private fun HoistedNavigationSnackbarHost(
    layout: YanamixNavigationLayout,
    showNavigation: Boolean,
    isTv: Boolean,
    bottomBarHeightPxState: State<Int>,
    snackbarHost: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val bottomBarClearance = if (layout == YanamixNavigationLayout.Bottom && showNavigation) {
        with(density) { bottomBarHeightPxState.value.toDp() }
    } else {
        0.dp
    }
    val insetSides = if (bottomBarClearance > 0.dp) {
        WindowInsetsSides.Horizontal
    } else {
        WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
    }
    val overscanModifier = if (isTv) {
        Modifier.padding(
            horizontal = TvOverscanHorizontalPadding,
            vertical = TvOverscanVerticalPadding,
        )
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .padding(bottom = bottomBarClearance)
            .windowInsetsPadding(ScaffoldDefaults.contentWindowInsets.only(insetSides))
            .then(overscanModifier),
    ) {
        snackbarHost()
    }
}

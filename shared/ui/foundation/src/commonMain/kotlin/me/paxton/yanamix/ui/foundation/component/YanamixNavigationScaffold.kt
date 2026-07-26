package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Menu
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.math.roundToInt

enum class YanamixNavigationLayout {
    Bottom,
    Rail,
    Side,
}

enum class YanamixNavigationPlacement {
    Top,
    Main,
    Bottom,
}

data class YanamixNavigationItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val selected: Boolean,
    val enabled: Boolean = true,
    val disabledLabel: String? = null,
    val placement: YanamixNavigationPlacement = YanamixNavigationPlacement.Main,
)

/**
 * 侧边栏中部「常用服务器」快速切换栏的单项。与 [YanamixNavigationItem] 分开建模，因为服务器项用
 * [ServerCardIconSource] 渲染服务器徽标（而非 [ImageVector]）。列表成员与顺序由仓库中的显式钉选数据决定；
 * [selected] 标记当前活跃服务器，[loggedIn] 只控制未登录提示，不改变成员或位置。
 */
data class YanamixNavigationServerItem(
    val id: String,
    val name: String,
    val icon: ServerCardIconSource?,
    val selected: Boolean,
    val loggedIn: Boolean = true,
)

private val SideNavigationExpandedWidth = 220.dp
private val SideNavigationCollapsedWidth = 80.dp
private val SideNavigationItemHeight = 56.dp
private val SideNavigationCollapsedItemHeight = 48.dp
private val SideNavigationCollapsedDividerVerticalPadding = 4.dp
private val SideNavigationIconSlotSize = SideNavigationItemHeight
private val SideNavigationIconBoxSize = 24.dp
// 竖屏左上角悬浮导航 / 返回按钮的边长。作为公共常量暴露，供页面内容计算
// 左上角避让偏移（如媒体库页服务器标识紧贴按钮右侧）。
val PortraitNavigationActionSize = 48.dp
private val NavigationContentCornerRadius = 24.dp

// 竖屏侧边栏展开时，非侧边栏区域的浅灰色遮罩。用半透明黑表达浅灰，
// 同时让用户明确侧边栏处于展开态并可点击遮罩收起。
private val PortraitNavigationScrimColor = Color.Black.copy(alpha = 0.2f)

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
    sidebarServers: List<YanamixNavigationServerItem> = emptyList(),
    sidebarServersLoading: Boolean = false,
    sidebarServersError: String? = null,
    onSidebarServersRetry: () -> Unit = {},
    onSidebarServerSelected: (String) -> Unit = {},
    onSidebarServerRemoved: (String) -> Unit = {},
    onSidebarServersReordered: (List<String>) -> Unit = {},
    sidebarSortingExitSignal: Any? = null,
    onSidebarSortingChanged: (Boolean) -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    var displayedSidebarServers by remember { mutableStateOf(sidebarServers) }
    var sidebarSorting by remember { mutableStateOf(false) }
    var sidebarDragInProgress by remember { mutableStateOf(false) }
    var sidebarDragStartOrder by remember { mutableStateOf<List<String>>(emptyList()) }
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

    val scaffoldModifier = modifier.onPreviewKeyEvent { event ->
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

    when (layout) {
        YanamixNavigationLayout.Bottom -> Box(
            modifier = scaffoldModifier
                .fillMaxSize()
                .then(exitSortingOnUnconsumedTapModifier),
        ) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                bottomBar = {
                    if (showNavigation) {
                        BottomNavigation(
                            items = compactItems,
                            onItemSelected = { id ->
                                exitSidebarSorting()
                                onItemSelected(id)
                            },
                        )
                    }
                },
            ) { padding ->
                // 壳层只负责「竖屏根页汉堡」的顶部避让；子页返回按钮已下沉到条目内，其避让由页面内的
                // PageBackAction 自行叠加（随页面一起滑动），故此处不再为返回预留空间。
                val showHamburger = canOpenPortraitNavigation && backLabel == null
                val statusBarTopPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                val portraitActionContentTopPadding = if (statusBarTopPadding > 0.dp) {
                    statusBarTopPadding + spacingS + PortraitNavigationActionSize / 2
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
                        modifier = Modifier.fillMaxSize(),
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
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .statusBarsPadding()
                            .padding(start = spacingS, top = spacingS)
                            .zIndex(1f),
                    )
                }
            }
            // 竖屏侧边栏展开时需覆盖整个应用纵轴（含底部导航栏），因此遮罩与侧边栏置于
            // Scaffold 之上整窗渲染，而不是落在 Scaffold 内容槽内被底部导航栏盖住。
            AnimatedVisibility(
                visible = portraitNavigationExpanded,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(PortraitNavigationScrimColor)
                        .pointerInput(Unit) {
                            detectTapGestures {
                                exitSidebarSorting()
                                portraitNavigationDragOffsetPx = 0f
                                portraitNavigationExpanded = false
                            }
                        }
                        .semantics {
                            contentDescription = "关闭导航"
                        },
                )
            }
            AnimatedVisibility(
                visible = portraitNavigationExpanded,
                enter = slideInHorizontally(initialOffsetX = { width -> -width }) + fadeIn(),
                exit = slideOutHorizontally(targetOffsetX = { width -> -width }) + fadeOut(),
                modifier = Modifier.align(Alignment.TopStart),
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
                    onSidebarServerMoved = { from, to ->
                        displayedSidebarServers = displayedSidebarServers.moved(from, to)
                        setSidebarSorting(true)
                    },
                    onSidebarServerMoveCommitted = { submitDisplayedSidebarOrder() },
                    onSidebarDragStarted = {
                        sidebarDragInProgress = true
                        sidebarDragStartOrder = displayedSidebarServers.map { it.id }
                    },
                    onSidebarDragStopped = {
                        sidebarDragInProgress = false
                        setSidebarSorting(true)
                        if (displayedSidebarServers.map { it.id } != sidebarDragStartOrder) {
                            submitDisplayedSidebarOrder()
                        }
                    },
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
                    applyStatusBarPadding = true,
                )
            }
        }
        YanamixNavigationLayout.Rail,
        YanamixNavigationLayout.Side,
        -> Scaffold(
            modifier = scaffoldModifier,
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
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
                        onSidebarServerMoved = { from, to ->
                            displayedSidebarServers = displayedSidebarServers.moved(from, to)
                            setSidebarSorting(true)
                        },
                        onSidebarServerMoveCommitted = { submitDisplayedSidebarOrder() },
                        onSidebarDragStarted = {
                            sidebarDragInProgress = true
                            sidebarDragStartOrder = displayedSidebarServers.map { it.id }
                        },
                        onSidebarDragStopped = {
                            sidebarDragInProgress = false
                            setSidebarSorting(true)
                            if (displayedSidebarServers.map { it.id } != sidebarDragStartOrder) {
                                submitDisplayedSidebarOrder()
                            }
                        },
                        animateWidth = true,
                        contentOverlap = NavigationContentCornerRadius,
                    )
                }
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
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
                            // 面板需向左伸入侧边栏 overlap（露出左侧圆角缺口），同时右边界精确贴到
                            // 内容区右边框。requiredWidth + offset 不可靠：requiredWidth 把超出父约束的
                            // 子项居中放置，再叠加 offset 会让右边界短 overlap/2。改用确定性 layout：
                            // 以 (maxWidth + overlap) 测量，强制放在 x = -overlap，右边界正好落在 maxWidth。
                            .layout { measurable, constraints ->
                                val overlapPx = overlap.roundToPx()
                                val fullWidth = constraints.maxWidth + overlapPx
                                val placeable = measurable.measure(
                                    constraints.copy(minWidth = fullWidth, maxWidth = fullWidth),
                                )
                                layout(constraints.maxWidth, placeable.height) {
                                    placeable.place(-overlapPx, 0)
                                }
                            }
                            .then(exitSortingOnUnconsumedTapModifier),
                        shape = RoundedCornerShape(topStart = overlap, bottomStart = overlap),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        content(PaddingValues(start = overlap, top = contentTop))
                    }
                }
            }
        }
    }
}

// 竖屏左上角「打开导航」汉堡浮层。返回按钮已下沉到各 NavDisplay 条目内部（PageBackAction），
// 不再由本浮层承担；此处仅在根页（无返回、visible=true）显示汉堡，push 到子页时 fadeOut 交接。
@Composable
private fun PortraitNavigationAction(
    visible: Boolean,
    onOpenNavigation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        YanamixIconButton(
            onClick = onOpenNavigation,
            contentDescription = "打开导航",
        ) {
            Icon(
                imageVector = Icons.Filled.Menu,
                contentDescription = "打开导航",
            )
        }
    }
}

// 页面级返回浮层：下沉到各 NavDisplay 条目内部渲染（见 ADR-0022 修订注记），故随页面横向 push/pop
// 一起滑动，Android 预测式返回手势也自动跟手，不再像旧壳层浮层那样在页面滑入时就地淡入造成错位。
//
// 呈现位置与 ADR-0022 约束完全一致（内容区左上角，横屏避开侧边栏、避开 ADR-0020 桌面标题拖拽带）：
// - start：contentPadding.start + spacingS。横屏内容 Surface 左移 overlap、contentPadding.start=overlap
//   正好补偿，按钮落在内容区左边 spacingS；竖屏 start≈0，落在 spacingS。横竖屏用同一式子。
// - top：竖屏用 statusBarsPadding + spacingS；横屏用 contentTopInset(桌面=标题栏高)+ spacingS。
// content 收到「已叠加返回避让」的 padding，避让数值沿用壳层旧值，保证页面标题不与浮层重合、位置零偏移。
@Composable
fun PageBackAction(
    backLabel: String,
    onBack: () -> Unit,
    layout: YanamixNavigationLayout,
    contentPadding: PaddingValues,
    contentTopInset: Dp = 0.dp,
    modifier: Modifier = Modifier,
    trailingAction: (@Composable () -> Unit)? = null,
    compactTopAvoidance: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
) {
    val backAvoidanceTop = pageBackAvoidanceTop(layout, contentTopInset, compact = compactTopAvoidance)
    Box(modifier = modifier.fillMaxSize()) {
        content(TopAddedPaddingValues(base = contentPadding, extraTop = backAvoidanceTop))
        PageBackButton(
            backLabel = backLabel,
            onBack = onBack,
            layout = layout,
            contentPadding = contentPadding,
            contentTopInset = contentTopInset,
            modifier = Modifier.align(Alignment.TopStart),
        )
        // 尾部动作浮层（右上角），与返回浮层同顶部避让口径、左右对称落点：详情页刷新按钮由此渲染，
        // 与返回按钮处于同一行（本次需求①）。start/end 对称：返回用 start=inset+spacingS，尾部用
        // end=inset+spacingS；top 复用 PageBackButton 的竖屏 statusBar+spacingS / 横屏 contentTopInset+spacingS。
        if (trailingAction != null) {
            val isPortrait = layout == YanamixNavigationLayout.Bottom
            val endInset = contentPadding.calculateEndPadding(LayoutDirection.Ltr)
            val trailingModifier = if (isPortrait) {
                Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(end = endInset + spacingS, top = spacingS)
                    .zIndex(1f)
            } else {
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = endInset + spacingS, top = contentTopInset + spacingS)
                    .zIndex(1f)
            }
            Box(modifier = trailingModifier) {
                trailingAction()
            }
        }
    }
}

// 返回避让顶部量（叠加到内容 padding，使页面正文下移到返回浮层下缘之外）。提取为公开函数，供
// 需要「单一稳定内容 + 兄弟叠加返回按钮」的场景（如播放器覆盖层）与 PageBackAction 共用同一口径，
// 避免两处避让数值漂移。
// - 竖屏：有状态栏时 statusBar + spacingS + 按钮半高（沿用旧「允许内容进入按钮下半区」的留白）；
//   无状态栏时 spacingS + 按钮全高。横屏：contentTopInset + spacingS + 按钮全高。
// - compact=true（本次需求④，仅设置子页启用）：把「按钮高度」项再减半，令正文/标题相对返回按钮
//   上移约半个按钮高，缩小标题与返回按钮之间的顶部空白。横屏由「全高」→「半高」，与竖屏既有口径
//   一致；竖屏由「半高」→「四分之一高」。仅按钮高度项减半，状态栏/内容内嵌/spacingS 基线不变，
//   保证标题不会被推到状态栏或桌面标题拖拽带之上。
@Composable
fun pageBackAvoidanceTop(
    layout: YanamixNavigationLayout,
    contentTopInset: Dp = 0.dp,
    compact: Boolean = false,
): Dp {
    val isPortrait = layout == YanamixNavigationLayout.Bottom
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val buttonTerm = if (compact) PortraitNavigationActionSize / 2 else PortraitNavigationActionSize
    val portraitStatusBarButtonTerm =
        if (compact) PortraitNavigationActionSize / 4 else PortraitNavigationActionSize / 2
    return if (isPortrait) {
        if (statusBarTop > 0.dp) {
            statusBarTop + spacingS + portraitStatusBarButtonTerm
        } else {
            spacingS + buttonTerm
        }
    } else {
        contentTopInset + spacingS + buttonTerm
    }
}

// 页面级返回浮层按钮（返回箭头）。定位与 ADR-0022 约束一致（内容区左上角，横屏避开侧边栏与
// ADR-0020 桌面标题拖拽带，竖屏避开状态栏）。提取为独立 API：PageBackAction 用它做包裹式返回浮层；
// 播放器覆盖层用它做「兄弟叠加」返回浮层（内容单一稳定、按钮增删不改内容 identity）。
// 调用方负责把本按钮 align 到 TopStart（本函数只贴内部 start/top 避让 padding）。
@Composable
fun PageBackButton(
    backLabel: String,
    onBack: () -> Unit,
    layout: YanamixNavigationLayout,
    contentPadding: PaddingValues,
    contentTopInset: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val isPortrait = layout == YanamixNavigationLayout.Bottom
    val startInset = contentPadding.calculateStartPadding(LayoutDirection.Ltr)
    val buttonModifier = if (isPortrait) {
        modifier
            .statusBarsPadding()
            .padding(start = startInset + spacingS, top = spacingS)
            .zIndex(1f)
    } else {
        modifier
            .padding(start = startInset + spacingS, top = contentTopInset + spacingS)
            .zIndex(1f)
    }
    YanamixIconButton(
        onClick = onBack,
        contentDescription = backLabel,
        modifier = buttonModifier,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = backLabel,
        )
    }
}

@Composable
private fun BottomNavigation(
    items: List<YanamixNavigationItem>,
    onItemSelected: (String) -> Unit,
) {
    NavigationBar {
        items.forEach { item ->
            NavigationBarItem(
                selected = item.selected,
                enabled = item.enabled,
                onClick = { onItemSelected(item.id) },
                icon = { Icon(imageVector = item.icon, contentDescription = item.label) },
                label = { NavigationItemLabel(item) },
                alwaysShowLabel = true,
            )
        }
    }
}

@Composable
private fun SideNavigation(
    items: List<YanamixNavigationItem>,
    expanded: Boolean,
    backLabel: String?,
    onBack: (() -> Unit)?,
    onExpandedChange: (Boolean) -> Unit,
    onBackgroundTap: () -> Unit = {},
    onItemSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
    applyStatusBarPadding: Boolean = false,
    animateWidth: Boolean = false,
    contentOverlap: Dp = 0.dp,
    sidebarServers: List<YanamixNavigationServerItem> = emptyList(),
    sidebarServersLoading: Boolean = false,
    sidebarServersError: String? = null,
    sidebarSorting: Boolean = false,
    onSidebarServersRetry: () -> Unit = {},
    onSidebarServerSelected: (String) -> Unit = {},
    onSidebarServerRemoved: (String) -> Unit = {},
    onSidebarServerMoved: (Int, Int) -> Unit = { _, _ -> },
    onSidebarServerMoveCommitted: () -> Unit = {},
    onSidebarDragStarted: () -> Unit = {},
    onSidebarDragStopped: () -> Unit = {},
) {
    val targetWidth = if (expanded) SideNavigationExpandedWidth else SideNavigationCollapsedWidth
    val transition = updateTransition(targetState = expanded, label = "sideNav")
    val animatedWidth = transition.animateDp(label = "width") {
        if (it) SideNavigationExpandedWidth else SideNavigationCollapsedWidth
    }
    val animatedItemHeight = transition.animateDp(label = "itemHeight") {
        if (it) SideNavigationItemHeight else SideNavigationCollapsedItemHeight
    }
    val animatedColumnVerticalPadding = transition.animateDp(label = "colVPad") {
        if (it) spacingM else spacingS
    }
    val animatedDividerHorizontalPadding = transition.animateDp(label = "divHPad") {
        if (it) spacingL else spacingS
    }
    val animatedDividerVerticalPadding = transition.animateDp(label = "divVPad") {
        if (it) spacingS else SideNavigationCollapsedDividerVerticalPadding
    }
    val animatedLabelAlpha = transition.animateFloat(label = "labelAlpha") {
        if (it) 1f else 0f
    }
    val latestOnBackgroundTap = rememberUpdatedState(onBackgroundTap)
    val backgroundTapModifier = if (sidebarSorting) {
        Modifier.pointerInput(sidebarSorting) {
            detectTapGestures {
                latestOnBackgroundTap.value()
            }
        }
    } else {
        Modifier
    }
    val currentWidth = if (animateWidth) animatedWidth.value else targetWidth
    Surface(
        modifier = modifier
            .width(currentWidth)
            .fillMaxHeight()
            .then(backgroundTapModifier),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .then(if (applyStatusBarPadding) Modifier.statusBarsPadding() else Modifier)
                .padding(vertical = animatedColumnVerticalPadding.value),
        ) {
            if (backLabel != null && onBack != null) {
                SideNavigationBackItem(
                    itemHeight = animatedItemHeight.value,
                    labelAlpha = animatedLabelAlpha.value,
                    currentWidth = currentWidth,
                    contentOverlap = contentOverlap,
                    backLabel = backLabel,
                    onBack = onBack,
                )
                HorizontalDivider(
                    modifier = Modifier.padding(
                        horizontal = animatedDividerHorizontalPadding.value,
                        vertical = animatedDividerVerticalPadding.value,
                    ),
                )
            }
            SideNavigationToggle(
                expanded = expanded,
                itemHeight = animatedItemHeight.value,
                labelAlpha = animatedLabelAlpha.value,
                currentWidth = currentWidth,
                contentOverlap = contentOverlap,
                onExpandedChange = onExpandedChange,
            )
            HorizontalDivider(
                modifier = Modifier.padding(
                    horizontal = animatedDividerHorizontalPadding.value,
                    vertical = animatedDividerVerticalPadding.value,
                ),
            )
            PlacedNavigationItems(
                items = items,
                dividerHorizontalPadding = animatedDividerHorizontalPadding.value,
                dividerVerticalPadding = animatedDividerVerticalPadding.value,
                mainItem = { item ->
                    SideNavigationItem(
                        item = item,
                        itemHeight = animatedItemHeight.value,
                        labelAlpha = animatedLabelAlpha.value,
                        currentWidth = currentWidth,
                        contentOverlap = contentOverlap,
                        onClick = { onItemSelected(item.id) },
                    )
                },
                showSidebarServersSection = sidebarServersLoading || sidebarServersError != null || sidebarServers.isNotEmpty(),
                sidebarServersSection = {
                    SidebarServersSection(
                        servers = sidebarServers,
                        loading = sidebarServersLoading,
                        error = sidebarServersError,
                        expanded = expanded,
                        sorting = sidebarSorting,
                        itemHeight = animatedItemHeight.value,
                        labelAlpha = animatedLabelAlpha.value,
                        currentWidth = currentWidth,
                        contentOverlap = contentOverlap,
                        onRetry = onSidebarServersRetry,
                        onServerSelected = onSidebarServerSelected,
                        onServerRemoved = onSidebarServerRemoved,
                        onServerMoved = onSidebarServerMoved,
                        onServerMoveCommitted = onSidebarServerMoveCommitted,
                        onDragStarted = onSidebarDragStarted,
                        onDragStopped = onSidebarDragStopped,
                    )
                },
            )
        }
    }
}

@Composable
private fun SideNavigationBackItem(
    itemHeight: Dp,
    labelAlpha: Float,
    currentWidth: Dp,
    contentOverlap: Dp,
    backLabel: String,
    onBack: () -> Unit,
) {
    SideNavigationActionSurface(
        selected = false,
        enabled = true,
        contentDescription = backLabel,
        onClick = onBack,
        currentWidth = currentWidth,
        itemHeight = itemHeight,
        labelAlpha = labelAlpha,
        contentOverlap = contentOverlap,
        label = { NavigationSingleLineText(text = backLabel) },
        icon = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = backLabel,
            )
        },
    )
}

@Composable
private fun SideNavigationToggle(
    expanded: Boolean,
    itemHeight: Dp,
    labelAlpha: Float,
    currentWidth: Dp,
    contentOverlap: Dp,
    onExpandedChange: (Boolean) -> Unit,
) {
    SideNavigationActionSurface(
        selected = false,
        enabled = true,
        contentDescription = if (expanded) "收起侧边栏" else "展开侧边栏",
        onClick = { onExpandedChange(!expanded) },
        currentWidth = currentWidth,
        itemHeight = itemHeight,
        labelAlpha = labelAlpha,
        contentOverlap = contentOverlap,
        label = { NavigationSingleLineText(text = "收起") },
        icon = {
            Crossfade(
                targetState = expanded,
                animationSpec = spring(),
                label = "toggleIcon",
            ) { isExpanded ->
                Icon(
                    imageVector = if (isExpanded) {
                        Icons.AutoMirrored.Filled.ArrowBack
                    } else {
                        Icons.AutoMirrored.Filled.ArrowForward
                    },
                    contentDescription = null,
                )
            }
        },
    )
}

@Composable
private fun SideNavigationItem(
    item: YanamixNavigationItem,
    itemHeight: Dp,
    labelAlpha: Float,
    currentWidth: Dp,
    contentOverlap: Dp,
    onClick: () -> Unit,
) {
    SideNavigationActionSurface(
        selected = item.selected,
        enabled = item.enabled,
        contentDescription = item.navigationContentDescription(),
        onClick = { if (item.enabled) onClick() },
        currentWidth = currentWidth,
        itemHeight = itemHeight,
        labelAlpha = labelAlpha,
        contentOverlap = contentOverlap,
        modifier = Modifier.navigationDisabledSemantics(item),
        label = { NavigationItemLabel(item, singleLine = true) },
        icon = {
            Icon(imageVector = item.icon, contentDescription = item.label)
        },
    )
}

@Composable
private fun SideNavigationActionSurface(
    selected: Boolean,
    enabled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    currentWidth: Dp,
    itemHeight: Dp,
    labelAlpha: Float,
    contentOverlap: Dp,
    modifier: Modifier = Modifier,
    endContentWidth: Dp = 0.dp,
    label: (@Composable () -> Unit)? = null,
    icon: @Composable () -> Unit,
) {
    val buttonWidth = currentWidth - spacingS - spacingS
    // 图标位置固定在收起态可见区域中轴，展开收起过程不移动。
    // 页面面板从右侧遮挡 contentOverlap，收起态按钮宽度减去遮挡部分取中点。
    val iconCenter = (SideNavigationCollapsedWidth - spacingS - spacingS - contentOverlap) / 2f
    val labelStart = SideNavigationIconSlotSize
    val labelWidth = (buttonWidth - labelStart - spacingS - endContentWidth).coerceAtLeast(0.dp)
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .padding(horizontal = spacingS)
            .fillMaxWidth()
            .height(itemHeight)
            .semantics {
                this.contentDescription = contentDescription
            },
        shape = MaterialTheme.shapes.large,
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            Color.Transparent
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .offset(x = iconCenter - SideNavigationIconBoxSize / 2f)
                    .width(SideNavigationIconBoxSize)
                    .fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                icon()
            }
            if (label != null) {
                Box(
                    modifier = Modifier
                        .offset(x = labelStart)
                        .width(labelWidth)
                        .fillMaxHeight()
                        .clipToBounds()
                        .alpha(labelAlpha),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    label()
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.PlacedNavigationItems(
    items: List<YanamixNavigationItem>,
    dividerHorizontalPadding: Dp,
    dividerVerticalPadding: Dp,
    mainItem: @Composable (YanamixNavigationItem) -> Unit,
    showSidebarServersSection: Boolean = false,
    sidebarServersSection: (@Composable () -> Unit)? = null,
) {
    val topItems = items.filter { it.placement == YanamixNavigationPlacement.Top }
    val mainItems = items.filter { it.placement == YanamixNavigationPlacement.Main }
    val bottomItems = items.filter { it.placement == YanamixNavigationPlacement.Bottom }

    topItems.forEach { item -> mainItem(item) }
    if (topItems.isNotEmpty()) {
        HorizontalDivider(
            modifier = Modifier.padding(
                horizontal = dividerHorizontalPadding,
                vertical = dividerVerticalPadding,
            ),
        )
    }
    mainItems.forEach { item -> mainItem(item) }
    // The server region keeps the flexible middle slot even when empty, while its divider
    // and content fade together when the first pinned server appears or the last one leaves.
    if (sidebarServersSection != null) {
        Box(modifier = Modifier.weight(1f)) {
            this@PlacedNavigationItems.AnimatedVisibility(
                visible = showSidebarServersSection,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(
                            horizontal = dividerHorizontalPadding,
                            vertical = dividerVerticalPadding,
                        ),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        sidebarServersSection()
                    }
                }
            }
        }
    } else {
        Spacer(modifier = Modifier.weight(1f))
    }
    if (bottomItems.isNotEmpty()) {
        HorizontalDivider(
            modifier = Modifier.padding(
                horizontal = dividerHorizontalPadding,
                vertical = dividerVerticalPadding,
            ),
        )
        bottomItems.forEach { item -> mainItem(item) }
    }
}

/**
 * 侧边栏显式钉选服务器区：列表成员与顺序由调用方控制，拖拽只在本地即时换位，结束时提交一次。
 * 长按未移动也会收到 onDragStopped，从而进入排序态；叉是服务器主 Surface 的兄弟节点，不属于拖拽区域。
 */
@Composable
private fun SidebarServersSection(
    servers: List<YanamixNavigationServerItem>,
    loading: Boolean,
    error: String?,
    expanded: Boolean,
    sorting: Boolean,
    itemHeight: Dp,
    labelAlpha: Float,
    currentWidth: Dp,
    contentOverlap: Dp,
    onRetry: () -> Unit,
    onServerSelected: (String) -> Unit,
    onServerRemoved: (String) -> Unit,
    onServerMoved: (Int, Int) -> Unit,
    onServerMoveCommitted: () -> Unit,
    onDragStarted: () -> Unit,
    onDragStopped: () -> Unit,
) {
    val strings = sidebarServerStrings()
    val haptic = LocalHapticFeedback.current
    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        onServerMoved(from.index, to.index)
    }
    val sortingRotation = if (sorting) {
        val transition = rememberInfiniteTransition(label = "sidebar-server-sorting-jitter")
        transition.animateFloat(
            initialValue = -1.5f,
            targetValue = 1.5f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 180),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "sidebar-server-sorting-rotation",
        ).value
    } else {
        0f
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (error != null) {
            SidebarServersError(
                message = error,
                expanded = expanded,
                retryLabel = strings.retry,
                onRetry = onRetry,
            )
        }
        if (loading && servers.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            }
        } else {
            AnimatedVisibility(
                visible = servers.isNotEmpty(),
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = lazyListState,
                ) {
                    itemsIndexed(servers, key = { _, server -> server.id }) { index, server ->
                        ReorderableItem(reorderableState, key = server.id) { isDragging ->
                            val accessibilityActions = buildList {
                                if (index > 0) {
                                    add(
                                        CustomAccessibilityAction(strings.moveUp) {
                                            onServerMoved(index, index - 1)
                                            onServerMoveCommitted()
                                            true
                                        },
                                    )
                                }
                                if (index < servers.lastIndex) {
                                    add(
                                        CustomAccessibilityAction(strings.moveDown) {
                                            onServerMoved(index, index + 1)
                                            onServerMoveCommitted()
                                            true
                                        },
                                    )
                                }
                                add(
                                    CustomAccessibilityAction(strings.removeFromSidebar) {
                                        onServerRemoved(server.id)
                                        true
                                    },
                                )
                            }
                            SideNavigationServerItem(
                                server = server,
                                expanded = expanded,
                                sorting = sorting,
                                sortingRotation = sortingRotation,
                                isDragging = isDragging,
                                itemHeight = itemHeight,
                                labelAlpha = labelAlpha,
                                currentWidth = currentWidth,
                                contentOverlap = contentOverlap,
                                strings = strings,
                                onClick = { onServerSelected(server.id) },
                                onRemove = { onServerRemoved(server.id) },
                                dragModifier = Modifier.longPressDraggableHandle(
                                    onDragStarted = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onDragStarted()
                                    },
                                    onDragStopped = onDragStopped,
                                ),
                                accessibilityActions = accessibilityActions,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarServersError(
    message: String,
    expanded: Boolean,
    retryLabel: String,
    onRetry: () -> Unit,
) {
    if (expanded) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacingM, vertical = spacingS),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
            TextButton(onClick = onRetry) {
                Text(retryLabel)
            }
        }
    } else {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            YanamixIconButton(
                onClick = onRetry,
                contentDescription = "$retryLabel: $message",
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun SideNavigationServerItem(
    server: YanamixNavigationServerItem,
    expanded: Boolean,
    sorting: Boolean,
    sortingRotation: Float,
    isDragging: Boolean,
    itemHeight: Dp,
    labelAlpha: Float,
    currentWidth: Dp,
    contentOverlap: Dp,
    strings: SidebarServerStrings,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    dragModifier: Modifier,
    accessibilityActions: List<CustomAccessibilityAction>,
) {
    val scale by animateFloatAsState(
        targetValue = if (isDragging) 1.03f else 1f,
        label = "sidebar-server-drag-scale",
    )
    val rotation = if (sorting && !isDragging) sortingRotation else 0f
    val statusDescription = if (server.loggedIn) server.name else "${server.name}, ${strings.loggedOut}"
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                rotationZ = rotation
            }
            .zIndex(if (isDragging) 1f else 0f),
    ) {
        SideNavigationActionSurface(
            selected = server.selected,
            enabled = true,
            contentDescription = statusDescription,
            onClick = onClick,
            currentWidth = currentWidth,
            itemHeight = itemHeight,
            labelAlpha = labelAlpha,
            contentOverlap = contentOverlap,
            endContentWidth = if (sorting && expanded) 48.dp else 0.dp,
            modifier = dragModifier.semantics {
                customActions = accessibilityActions
            },
            label = {
                Column {
                    NavigationSingleLineText(text = server.name)
                    if (!server.loggedIn) {
                        NavigationSingleLineText(
                            text = strings.loggedOut,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            icon = {
                Box(modifier = Modifier.size(SideNavigationIconBoxSize)) {
                    val iconSource = server.icon
                    if (iconSource != null) {
                        ServerLogo(
                            icon = iconSource,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Dns,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (!server.loggedIn && !expanded) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(10.dp),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                modifier = Modifier.padding(1.dp),
                            )
                        }
                    }
                }
            },
        )
        if (sorting) {
            YanamixIconButton(
                onClick = onRemove,
                contentDescription = "${strings.removeFromSidebar}: ${server.name}",
                modifier = Modifier
                    .align(if (expanded) Alignment.CenterEnd else Alignment.TopEnd)
                    .padding(end = spacingS + contentOverlap)
                    .size(if (expanded) 40.dp else 32.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private data class SidebarServerStrings(
    val loggedOut: String,
    val retry: String,
    val moveUp: String,
    val moveDown: String,
    val removeFromSidebar: String,
)

private fun sidebarServerStrings(): SidebarServerStrings = SidebarServerStrings(
    loggedOut = localizedAppText("未登录", "Signed out"),
    retry = localizedAppText("重试", "Retry"),
    moveUp = localizedAppText("上移", "Move up"),
    moveDown = localizedAppText("下移", "Move down"),
    removeFromSidebar = localizedAppText("从侧边栏移除", "Remove from sidebar"),
)

private fun <T> List<T>.moved(fromIndex: Int, toIndex: Int): List<T> =
    toMutableList().apply {
        val item = removeAt(fromIndex)
        add(toIndex, item)
    }


@Composable
private fun NavigationItemLabel(
    item: YanamixNavigationItem,
    singleLine: Boolean = false,
) {
    Column {
        NavigationSingleLineText(
            text = item.label,
            color = if (item.enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant,
            enabled = singleLine,
        )
        if (!item.enabled && item.disabledLabel != null) {
            NavigationSingleLineText(
                text = item.disabledLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                enabled = singleLine,
            )
        }
    }
}

@Composable
private fun NavigationSingleLineText(
    text: String,
    color: Color = Color.Unspecified,
    style: TextStyle? = null,
    enabled: Boolean = true,
) {
    if (enabled) {
        if (style != null) {
            Text(
                text = text,
                color = color,
                style = style,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        } else {
            Text(
                text = text,
                color = color,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        }
    } else {
        if (style != null) {
            Text(
                text = text,
                color = color,
                style = style,
            )
        } else {
            Text(
                text = text,
                color = color,
            )
        }
    }
}

private fun Modifier.navigationDisabledSemantics(item: YanamixNavigationItem): Modifier =
    if (item.enabled) this else semantics { disabled() }

private class TopAddedPaddingValues(
    private val base: PaddingValues,
    private val extraTop: Dp,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        base.calculateLeftPadding(layoutDirection)

    override fun calculateTopPadding(): Dp =
        base.calculateTopPadding() + extraTop

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        base.calculateRightPadding(layoutDirection)

    override fun calculateBottomPadding(): Dp =
        base.calculateBottomPadding()
}

private fun YanamixNavigationItem.navigationContentDescription(): String =
    if (!enabled && disabledLabel != null) {
        "$label $disabledLabel"
    } else {
        label
    }

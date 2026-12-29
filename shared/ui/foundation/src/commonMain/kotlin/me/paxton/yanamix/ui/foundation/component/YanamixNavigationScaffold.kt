package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import coil3.Image
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.FrostedBackdropSampler
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRequest
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRole
import me.paxton.yanamix.ui.foundation.image.ImageTransitionPolicy
import me.paxton.yanamix.ui.foundation.image.rememberImagePreloadExecutor
import me.paxton.yanamix.ui.foundation.image.rememberSettledImageSource
import me.paxton.yanamix.ui.foundation.theme.FrostedPageBackground
import me.paxton.yanamix.ui.foundation.theme.LocalFrostedPageBackground
import me.paxton.yanamix.ui.foundation.theme.PageForegroundTransitionMillis
import me.paxton.yanamix.ui.foundation.theme.SceneThemeTransitionMillis
import me.paxton.yanamix.ui.foundation.theme.rememberAnimatedBackdropColor
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry
import sh.calvin.reorderable.DragGestureDetector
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

/**
 * 导航项 badge 的严重度档位。**声明顺序即优先级**（`Notice` < `Failure` < `Critical`），
 * 竖屏悬浮按钮的聚合角标直接取 `maxByOrNull { it.severity }`。
 *
 * 档位名是 foundation 的**通用命名**，本文件不知道「同步」这件事：`Backlog` / `Failed` / `Blocked`
 * 到三档的映射由调用方（app-shell 的同步中心接线）写死，见 ADR-0072 决策 D 与 G。
 */
enum class YanamixNavigationBadgeSeverity {
    Notice,
    Failure,
    Critical,
}

/**
 * 导航项角标：档位 + 数字。
 *
 * [count] <= 0 与 `badge == null` 同效——**不渲染角标**（数字 0 没有语义；渲染一个空角标只会
 * 让用户以为「有 0 项待处理」）。调用方本就不该传 0，这里不替它兜成一个别的档位。
 */
data class YanamixNavigationBadge(
    val severity: YanamixNavigationBadgeSeverity,
    val count: Int,
)

data class YanamixNavigationItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val selected: Boolean,
    val enabled: Boolean = true,
    val disabledLabel: String? = null,
    val placement: YanamixNavigationPlacement = YanamixNavigationPlacement.Main,
    /** 项角标；null = 无（默认，既有调用点零改动）。语义见 [YanamixNavigationBadge]。 */
    val badge: YanamixNavigationBadge? = null,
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
private const val DefaultNavigationFrostedSidebarExtraScrimAlpha: Float = 0.55f
// 毛玻璃侧边栏选中项的半透明容器不透明度：仍保持半透明（<1），让下方侧边栏遮罩（sidebarScrimAlpha
// 拖拽条）与模糊背景仍透过选中容器叠加显现；但深色毛玻璃态下 0.55 会让深色 secondaryContainer
// 被稀释、对比塌陷、选中态不明显，故上调至 0.8——比原来更实、对比更强，同时保留磨砂通透感与拖拽条影响。
private const val NavigationFrostedSelectedContainerAlpha: Float = 0.8f

/**
 * 整页毛玻璃模式下发给侧边栏 / 底部栏的呈现上下文。[alpha] 为整片毛玻璃可视区的缓动不透明度
 * （0=完全非毛玻璃，1=完全毛玻璃；进出毛玻璃时在两者间过渡）：>0 时侧边栏走「透明 Surface + 更实遮罩」
 * 样式、选中项用半透明容器，且遮罩 / 容器颜色按 [alpha] 与非毛玻璃态插值，使整区随背景一起淡入淡出，
 * 避免遮住 app-shell 铺在全窗口的背景图（[YanamixNavigationScaffold] 提供）。
 * [sidebarScrimAlpha] 为用户可调的侧边栏遮罩不透明度（在内容区遮罩之上再叠一层，令侧边栏更「厚」）。
 * 用 CompositionLocal 下发，避免向侧边栏每一层组件透传参数。
 *
 * **动画量以 [State] 而非裸 `Float` 持有**，且本对象必须跨帧保持同一实例（调用方 `remember` 住）。
 * 原因：本上下文经 [staticCompositionLocalOf] 下发，静态语义在值变化时会**无条件重组整棵子树**、
 * 绕过一切 skip 判定——包括整个页面内容树。而 [alpha] 在进出毛玻璃的 220ms 内逐帧变化，
 * 裸值持有等于「整页每帧重组一次」，与页面切换滑动叠加即掉帧（与 [LocalFrostedPageBackground]
 * 的 ADR-0050 决策 4 同一结论）。改为 [State] 后只有真正读 [alpha] 的节点才逐帧失效。
 */
private class NavigationFrostedContext(
    val alphaState: State<Float>,
    val sidebarScrimAlpha: Float,
) {
    /** 读取即订阅逐帧动画值：组合期读会让调用方每帧重组，能放到绘制期就放到绘制期（见类文档）。 */
    val alpha: Float get() = alphaState.value
}

private val LocalNavigationFrosted = staticCompositionLocalOf {
    NavigationFrostedContext(
        alphaState = mutableStateOf(0f),
        sidebarScrimAlpha = DefaultNavigationFrostedSidebarExtraScrimAlpha,
    )
}

/**
 * 悬浮在导航内容区之上的浮层（如媒体库左上角服务器胶囊）跟随**侧边栏**的毛玻璃 / 纯色呈现：
 * 给 [Modifier] 叠加与侧边栏同一套「非毛玻璃不透明底 → 毛玻璃磨砂遮罩」背景，随进出毛玻璃
 * （[LocalNavigationFrosted] 的 `alpha`）缓动，与侧边栏同一驱动、同拍淡入淡出。
 *
 * - 非毛玻璃（frostedAlpha=0）：不透明 [baseColor]（默认 surfaceContainerHigh，较页面背景抬升一档、可区分）。
 * - 毛玻璃（frostedAlpha=1）：[baseColor] 淡出为透明 + 叠一层 background 半透明遮罩
 *   （alpha = 侧边栏可调的 `sidebarScrimAlpha`），与侧边栏磨砂玻璃同一遮罩强度，透出下方整窗模糊背景。
 *
 * 复用侧边栏的 frosted 上下文与 sidebarScrimAlpha，浮层与侧边栏因此始终保持同一玻璃质感、不会各自漂移。
 */
@Composable
fun Modifier.navigationOverlaySurface(
    shape: Shape,
    baseColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
): Modifier {
    val frosted = LocalNavigationFrosted.current
    val scrimColor = MaterialTheme.colorScheme.background
    return this
        .clip(shape)
        // 逐帧的毛玻璃 alpha 在**绘制期**读取：调用方的组合因此不订阅该动画值，进出毛玻璃的 220ms 内
        // 只重绘这一层，不把承载浮层的页面拖进逐帧重组（见 NavigationFrostedContext 类文档）。
        .drawBehind {
            val frostedAlpha = frosted.alpha
            drawRect(baseColor.copy(alpha = 1f - frostedAlpha))
            drawRect(scrimColor.copy(alpha = frosted.sidebarScrimAlpha * frostedAlpha))
        }
}

/**
 * 毛玻璃侧边栏裁切形状：「侧边栏矩形 − 内容面板圆角矩形」的差集。
 *
 * 内容面板向左伸入侧边栏 [overlap]，且左上 / 左下为半径 = [overlap] 的圆角（见 [YanamixNavigationScaffold]
 * 横屏内容面板 layout + RoundedCornerShape）。本形状把侧边栏右侧被内容面板覆盖的区域（含圆角切口）挖空，
 * 使侧边栏的更实遮罩与全部子内容（含选中 / 当前项高亮容器）都被裁到内容面板圆弧之外，边界与圆角精确吻合。
 * [overlap]=0（竖屏抽屉）时切口宽为 0，形状退化为整块矩形。
 */
private class SidebarContentNotchShape(private val overlap: Dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val overlapPx = with(density) { overlap.toPx() }
        if (overlapPx <= 0f) {
            return Outline.Rectangle(Rect(0f, 0f, size.width, size.height))
        }
        val fullPath = Path().apply { addRect(Rect(0f, 0f, size.width, size.height)) }
        val notchPath = Path().apply {
            addRoundRect(
                RoundRect(
                    left = size.width - overlapPx,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    topLeftCornerRadius = CornerRadius(overlapPx, overlapPx),
                    topRightCornerRadius = CornerRadius.Zero,
                    bottomRightCornerRadius = CornerRadius.Zero,
                    bottomLeftCornerRadius = CornerRadius(overlapPx, overlapPx),
                ),
            )
        }
        val notchedPath = Path().apply { op(fullPath, notchPath, PathOperation.Difference) }
        return Outline.Generic(notchedPath)
    }
}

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

    val scaffoldModifier = modifier.observeNavigationWork(workObserver, NavigationWorkStage.Shell).onPreviewKeyEvent { event ->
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
    Box(modifier = Modifier.fillMaxSize()) {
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
        ) {
    when (layout) {
        YanamixNavigationLayout.Bottom -> Box(
            modifier = scaffoldModifier
                .fillMaxSize()
                .then(exitSortingOnUnconsumedTapModifier),
        ) {
            Scaffold(
                // 毛玻璃模式下容器透明，露出下方铺满整窗的模糊背景图；否则不透明 background。
                // 容器底色改由 scaffoldContainerBackground 在绘制期画（覆盖同一区域，含底部导航栏之下）。
                modifier = Modifier.fillMaxSize().then(scaffoldContainerBackground),
                containerColor = Color.Transparent,
                contentColor = scaffoldContentColor,
                snackbarHost = snackbarHost,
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
                        sidebarDragStart = displayedSidebarServers
                    },
                    onSidebarDragCancelled = { displayedSidebarServers = sidebarDragStart },
                    onSidebarDragStopped = {
                        sidebarDragInProgress = false
                        setSidebarSorting(true)
                        if (displayedSidebarServers.map { it.id } != sidebarDragStart.map { it.id }) {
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
            // 毛玻璃模式下 Scaffold 容器透明，露出 app-shell 铺在全窗口的背景图；否则不透明 background。
            // 容器底色改由 scaffoldContainerBackground 在绘制期画（覆盖同一整块 Scaffold 区域）。
            modifier = scaffoldModifier.then(scaffoldContainerBackground),
            containerColor = Color.Transparent,
            contentColor = scaffoldContentColor,
            snackbarHost = snackbarHost,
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
                            sidebarDragStart = displayedSidebarServers
                        },
                        onSidebarDragCancelled = { displayedSidebarServers = sidebarDragStart },
                        onSidebarDragStopped = {
                            sidebarDragInProgress = false
                            setSidebarSorting(true)
                            if (displayedSidebarServers.map { it.id } != sidebarDragStart.map { it.id }) {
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
        // 覆盖层槽位：必须在 when(layout) 之后（压在内容 / 底部栏 / Drawer 之上），
        // 且在 CompositionLocalProvider 之内（才读得到 LocalNavigationFrosted ⇒ 才能跟随侧边栏质感）。
        overlay()
        }
    }
}

/**
 * 整页毛玻璃背景（媒体库 / 详情，全窗口）：由 app-shell 传入的背景图源在侧边栏与内容区之下铺一张
 * 横跨整窗（含侧边栏区域）的模糊图，形成连续的整窗毛玻璃底。图源随场景切换时用
 * [Crossfade] 平滑过渡（时长对齐 [SceneThemeTransitionMillis]，与页面动态主题色同拍）；略放大再模糊
 * 减轻裁边发硬（与 Library/Details 页内毛玻璃同思路）。
 *
 * 本层**只铺模糊图，不再画遮罩**：遮罩已按区域拆分——内容区遮罩由内容区自身底色承担
 * （见 [YanamixNavigationScaffold] 的 frostedContentPanelColor），侧边栏遮罩由侧边栏自身承担
 * （见 [SideNavigation] 的 sidebarScrimAlpha）。这样侧边栏区域不再被「整窗内容遮罩 + 侧边栏遮罩」双重
 * 覆盖，毛玻璃态侧边栏选中高亮不被压暗。
 */
@Composable
private fun NavigationFrostedBackdrop(
    imageUrl: String?,
    blurDp: Float,
    pageTransitions: PageTransitionRegistry?,
    onBackdropSampled: (String, Image) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrimColor = MaterialTheme.colorScheme.background
    // 换图前先把新图源热到内存缓存，且等页面过渡动画结束，再推进 Crossfade 目标（见 rememberSettledImageSource）。
    // 不预热时：Crossfade 按时间推进，旧图立即开始淡出，而新层还没有像素、画的是不透明占位，
    // 于是媒体库↔详情、跨服务器媒体库互切时中段退化成纯色，等图到了才跳成新背景——即用户报的
    // 「先变实色背景再换成对应页面的毛玻璃背景」。热好再切，两个槽位都能立刻出像素，是真正的图对图过渡。
    // 不等过渡结束时：这段两张全窗模糊图的 crossfade 会与页面滑动 / 淡入淡出同时跑，掉帧。
    // 只在本层读 pageTransitions.running：读它就会重组，放在导航壳顶部会让整棵壳每次过渡起止各重组一次。
    // fullSize = true 与下方显示层同口径，故预热命中的正是显示层要用的那条内存缓存键。
    val preloadExecutor = rememberImagePreloadExecutor()
    val settledImageUrl = rememberSettledImageSource(
        url = imageUrl,
        deferAdvance = pageTransitions?.running == true,
    ) { url ->
        preloadExecutor.execute(
            ImagePreloadRequest(
                url = url,
                fullSize = true,
                role = ImagePreloadRole.SceneBackdropHandoff,
            ),
        )
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(scrimColor)
            .clip(RectangleShape),
    ) {
        Crossfade(
            targetState = settledImageUrl,
            animationSpec = tween(durationMillis = SceneThemeTransitionMillis),
            label = "navigationFrostedBackdrop",
            modifier = Modifier.fillMaxSize(),
        ) { url ->
            if (url != null) {
                AsyncMediaImage(
                    url = url,
                    contentDescription = "",
                    modifier = Modifier
                        .fillMaxSize()
                        // 略放大再模糊，减轻裁边发硬（与 Library/Details 页毛玻璃背景同思路）。
                        .graphicsLayer {
                            scaleX = 1.08f
                            scaleY = 1.08f
                        }
                        // 离屏 layer #1（整窗）：BlurEffect ⇒ 每次合成都要重跑卷积。
                        .blur(blurDp.dp),
                    contentScale = ContentScale.Crop,
                    placeholderLabel = null,
                    // 换图由外层 Crossfade 负责过渡；层内命中缓存时不额外播一遍加载动画。
                    transitionPolicy = ImageTransitionPolicy.Preload,
                    fullSize = true,
                    // 上报本层捕获的 url + 原图，供导航壳采样平均色判文本可读性（ADR-0050）。
                    // 采样用原图而非模糊后画面：平均色与模糊无关，且模糊只发生在渲染层、取不到位图。
                    onImageLoaded = { image -> onBackdropSampled(url, image) },
                )
            } else {
                Box(Modifier.fillMaxSize().background(scrimColor))
            }
        }
    }
}

// 竖屏左上角「打开导航」汉堡浮层。返回按钮已下沉到各 NavDisplay 条目内部（PageBackAction），
// 不再由本浮层承担；此处仅在根页（无返回、visible=true）显示汉堡，push 到子页时 fadeOut 交接。
//
// [badge] 是 Drawer 内 Bottom 区各项角标的**最高档聚合**（调用点算好传入，见 ADR-0072 决策 G-5）：
// 竖屏底部导航不含同步项，收起态下积压/失败的唯一可发现入口就是这个角标——收起态看按钮，
// 展开态看抽屉里的具体项。本函数只负责渲染，不自己挑档（它拿不到 items）。
@Composable
private fun PortraitNavigationAction(
    visible: Boolean,
    onOpenNavigation: () -> Unit,
    badge: YanamixNavigationBadge?,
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
            BadgedNavigationIcon(badge = badge, tagPrefix = PortraitNavigationBadgeTagPrefix) {
                Icon(
                    imageVector = Icons.Filled.Menu,
                    contentDescription = "打开导航",
                )
            }
        }
    }
}

// 页面级返回浮层：下沉到各 NavDisplay 条目内部渲染（见 ADR-0022 修订注记），故随页面横向 push/pop
// 一起滑动，Android 预测式返回手势也自动跟手，不再像旧壳层浮层那样在页面滑入时就地淡入造成错位。
//
// 顶栏单行布局（返回 | 可选标题 | 可选尾部动作）：
// - 有页面标题的子页：标题与返回按钮同行（不再落在返回避让区下方的第二行）。
// - 有刷新等尾部动作：与返回按钮同行靠右（不再与标题分两行，也不再单独 TopEnd 浮层错位）。
// 呈现位置与 ADR-0022 约束一致（内容区顶栏，横屏避开侧边栏与 ADR-0020 桌面标题拖拽带）：
// - start/end：contentPadding + spacingS；横屏 start=overlap 时自然避开侧边栏。
// - top：竖屏 statusBarsPadding + spacingS；横屏 contentTopInset + spacingS。
// content 收到「已叠加返回避让」的 padding，正文从顶栏下缘开始，不与顶栏重叠。
@Composable
fun PageBackAction(
    backLabel: String,
    onBack: () -> Unit,
    layout: YanamixNavigationLayout,
    contentPadding: PaddingValues,
    contentTopInset: Dp = 0.dp,
    modifier: Modifier = Modifier,
    /** 页面标题；非空时与返回按钮同一行展示（headlineMedium，单行省略）。 */
    title: String? = null,
    trailingAction: (@Composable (buttonTint: Color) -> Unit)? = null,
    compactTopAvoidance: Boolean = false,
    /** 顶栏（返回 / 标题 / 尾部动作）不透明度；<1 时淡出顶栏。用于外观设置毛玻璃预览态隐藏页面 chrome。 */
    chromeAlpha: Float = 1f,
    /**
     * 顶部按钮主题：根据页面内容动态决定按钮颜色（亮色/暗色）。
     * true = 使用亮色按钮（暗色背景），false = 使用暗色按钮（亮色背景），null = 使用主题默认色。
     */
    useLightButtons: Boolean? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    val backAvoidanceTop = pageBackAvoidanceTop(layout, contentTopInset, compact = compactTopAvoidance)
    Box(modifier = modifier.fillMaxSize()) {
        content(TopAddedPaddingValues(base = contentPadding, extraTop = backAvoidanceTop))
        // 顶栏经 alpha 淡出（预览态隐藏 chrome）；alpha=0 时不接收指针，避免透明顶栏拦截下方交互。
        Box(modifier = Modifier.graphicsLayer { this.alpha = chromeAlpha }) {
            PageBackTopBar(
                backLabel = backLabel,
                onBack = onBack,
                layout = layout,
                contentPadding = contentPadding,
                contentTopInset = contentTopInset,
                title = title,
                trailingAction = trailingAction,
                useLightButtons = useLightButtons,
            )
        }
    }
}

/**
 * 子页顶栏：返回按钮 + 可选标题 + 可选尾部动作（如刷新），垂直居中同一行。
 * 定位口径与历史 [PageBackButton] 一致，保证横竖屏避让不漂移。
 */
@Composable
private fun PageBackTopBar(
    backLabel: String,
    onBack: () -> Unit,
    layout: YanamixNavigationLayout,
    contentPadding: PaddingValues,
    contentTopInset: Dp,
    title: String?,
    trailingAction: (@Composable (buttonTint: Color) -> Unit)?,
    useLightButtons: Boolean?,
) {
    val isPortrait = layout == YanamixNavigationLayout.Bottom
    val startInset = contentPadding.calculateStartPadding(LayoutDirection.Ltr)
    val endInset = contentPadding.calculateEndPadding(LayoutDirection.Ltr)
    val barModifier = if (isPortrait) {
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = startInset + spacingS, end = endInset + spacingS, top = spacingS)
            .zIndex(1f)
    } else {
        Modifier
            .fillMaxWidth()
            .padding(start = startInset + spacingS, end = endInset + spacingS, top = contentTopInset + spacingS)
            .zIndex(1f)
    }

    // 根据 useLightButtons 决定按钮颜色：true=白色（暗背景），false=纯黑（亮背景），null=主题默认
    val buttonTintTarget = when (useLightButtons) {
        true -> Color.White
        false -> Color.Black
        null -> MaterialTheme.colorScheme.onSurface
    }
    // 时长与 easing 取自 PageForegroundTransitionMillis：同一页上的文本变色复用同一常量，
    // 使「按钮与页面文本同一变色节奏」由代码保证而非靠注释约定（ADR-0050 v1.3）。
    val buttonTint by animateColorAsState(
        targetValue = buttonTintTarget,
        animationSpec = tween(
            durationMillis = PageForegroundTransitionMillis,
            easing = FastOutSlowInEasing,
        ),
    )

    Row(
        modifier = barModifier.height(PortraitNavigationActionSize),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        YanamixIconButton(
            onClick = onBack,
            contentDescription = backLabel,
            tint = buttonTint,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = backLabel,
            )
        }
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = buttonTint,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = spacingS, end = if (trailingAction != null) spacingS else 0.dp),
            )
        } else if (trailingAction != null) {
            Spacer(modifier = Modifier.weight(1f))
        }
        if (trailingAction != null) {
            trailingAction(buttonTint)
        }
    }
}

// 返回避让顶部量（作为 **extraTop** 叠加到已有 contentPadding 上，使正文下移到顶栏下缘之外）。
// 提取为公开函数，供 PageBackAction 与播放器覆盖层共用，避免两处漂移。
//
// 重要：横屏/侧栏布局下，scaffold 已把 contentTopInset（桌面标题拖拽带高度）写入 contentPadding.top；
// 顶栏自身再用 contentTopInset 做定位。本函数作为 extraTop **不得再加 contentTopInset**，否则
// contentPadding.top + extraTop 会重复计入，顶栏下方出现约一整段标题栏高度的空白
// （顶栏下缘到正文之间的大块空白，用户可见「顶栏下方空白过大」）。
//
// - 竖屏：有状态栏时 statusBar + spacingS + 按钮半高；无状态栏时 spacingS + 按钮全高。
// - 横屏：仅 spacingS + 按钮全高（contentTopInset 已在 base padding，勿重复）。
// - compact=true：按钮高度项再减半。
//
// [contentTopInset] 保留参数以兼容既有调用签名；横屏避让不再读取它（见上）。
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
        // 不重复加 contentTopInset（已在 contentPadding.top）。
        spacingS + buttonTerm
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
                icon = {
                    BadgedNavigationIcon(badge = item.badge, tagPrefix = NavigationBadgeTagPrefix) {
                        Icon(imageVector = item.icon, contentDescription = item.label)
                    }
                },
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
    onSidebarDragCancelled: () -> Unit = {},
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
    // 毛玻璃模式：侧边栏透明，仅在 app-shell 铺满整窗的模糊图 + 内容遮罩之上再叠一层更实的遮罩，
    // 形成「更厚磨砂玻璃」（模糊与内容区相近，但遮罩更实）；非毛玻璃走原不透明 surface + tonalElevation。
    val frostedContext = LocalNavigationFrosted.current
    // 毛玻璃程度 alpha（0=纯色不透明侧边栏，1=完全磨砂透明）：随进出毛玻璃缓动，使侧边栏磨砂与
    // 内容面板一起淡入淡出，而非布尔瞬切。> 0 即需裁切异形边界并叠磨砂遮罩。
    // 组合期只读**阶跃**结果（是否 >0）；连续值一律带进绘制期，否则侧边栏在这 220ms 内每帧重组。
    val frosted by remember(frostedContext) {
        derivedStateOf { frostedContext.alpha > 0f }
    }
    // 毛玻璃侧边栏须整体避让「内容面板圆角切入侧边栏」形成的异形边界（横屏内容面板向左伸入侧边栏
    // contentOverlap，且左上/左下为半径 = contentOverlap 的圆角，见下方内容面板 layout + RoundedCornerShape）。
    // 内容面板此时透明、露出整窗较通透的内容遮罩；侧边栏若铺满整个矩形（更实遮罩与选中/当前项高亮容器），
    // 会从透明内容面板下方透出，令「厚/薄」边界与高亮右缘塌成一条直线、丢掉圆角切口。
    // 故把整个侧边栏 Surface 裁切为「侧边栏矩形 − 内容面板圆角矩形」的差集形状（[SidebarContentNotchShape]）：
    // 更实遮罩与全部子内容（含选中项高亮）都被裁到切口之外，切口区保持内容区较通透遮罩，边界与圆角吻合。
    // 这与毛玻璃前「不透明内容面板遮挡侧边栏右侧」的视觉一致（当时高亮也被面板挡在切口线处）。
    // contentOverlap=0（竖屏抽屉）时切口宽为 0，差集即整块矩形，抽屉整体走更实遮罩（整覆盖、无圆角边界）。
    // 侧边栏遮罩不透明度取用户可调值（经 LocalNavigationFrosted 下发），在内容区遮罩之上再叠一层令侧边栏更「厚」。
    val sidebarFrostedShape = remember(contentOverlap) { SidebarContentNotchShape(contentOverlap) }
    // 磨砂遮罩不透明度随 frostedAlpha 缓动（进出毛玻璃时侧边栏磨砂淡入淡出，非瞬切），在绘制期取值。
    val sidebarScrimBase = MaterialTheme.colorScheme.background
    val sidebarFrostedModifier = if (frosted) {
        Modifier
            .clip(sidebarFrostedShape)
            .drawBehind {
                drawRect(
                    sidebarScrimBase.copy(
                        alpha = frostedContext.sidebarScrimAlpha * frostedContext.alpha,
                    ),
                )
            }
    } else {
        Modifier
    }
    // 侧边栏底色：非毛玻璃为不透明 surface，毛玻璃为透明；随 frostedAlpha 在两者间缓动，不透明度 = 1-alpha。
    // 同样走绘制期：Surface 自身的 `color` 若吃逐帧值，整条侧边栏每帧重组。
    // 必须排在 sidebarFrostedModifier **之后**，才能同时满足原有两条视觉约束：
    // ① 落在 `.clip(sidebarFrostedShape)` 内部（否则底色会盖掉内容面板的圆角切口）；
    // ② 画在磨砂遮罩之上（原实现中 caller modifier 的遮罩在 Surface 自身底色之下）。
    // tonalElevation 同步固定：原式 `1.dp*(1-a)` 在 a>0 时本就不生效——Material3 仅当 `color == colorScheme.surface`
    // 时才套用抬升色，而带 alpha 的底色不等于色板项。故 a==0 保留 1.dp、a>0 取 0.dp，与原行为逐态等价。
    val sidebarSurfaceBase = MaterialTheme.colorScheme.surface
    val sidebarSurfaceBackground = if (frosted) {
        Modifier.drawBehind { drawRect(sidebarSurfaceBase.copy(alpha = 1f - frostedContext.alpha)) }
    } else {
        Modifier
    }
    Surface(
        modifier = modifier
            .width(currentWidth)
            .fillMaxHeight()
            .then(sidebarFrostedModifier)
            .then(sidebarSurfaceBackground)
            .then(backgroundTapModifier),
        color = if (frosted) Color.Transparent else sidebarSurfaceBase,
        // 底色改走绘制期后显式复现 `contentColorFor(原底色)`：a==0 命中色板 surface → onSurface；
        // a>0 时原底色带 alpha、色板无匹配项 → 回退 LocalContentColor。
        contentColor = if (frosted) LocalContentColor.current else MaterialTheme.colorScheme.onSurface,
        tonalElevation = if (frosted) 0.dp else 1.dp,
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
                        onDragCancelled = onSidebarDragCancelled,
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
            BadgedNavigationIcon(badge = item.badge, tagPrefix = NavigationBadgeTagPrefix) {
                Icon(imageVector = item.icon, contentDescription = item.label)
            }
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
    // 选中项高亮容器按明暗分档取色：浅色态用饱和的 primary（够深，叠在浅色侧边栏 / 浅底毛玻璃上才明显），
    // 深色态用较亮的 primaryContainer（够亮，叠在深色侧边栏 / 明度不定的模糊封面上才脱得出）。
    // 原统一用 secondaryContainer（深色态暗蓝）在深色毛玻璃态对比塌陷；改统一用 primaryContainer 又让浅色态过淡——
    // 二者需求相反（浅色要够深、深色要够亮），故按 background 明度分档，各取该模式下最明显的着色。
    // 明暗不会同屏出现，用户不会对比两态色相差异。明度判定沿用项目既有范式（见 ColorScheme.cardHighlightShadow）。
    // 毛玻璃态仍按 frostedAlpha 插值到半透明（保留磨砂通透 + 让下方侧边栏遮罩/模糊背景透过选中容器继续叠加，
    // 侧边栏遮罩拖拽条对选中项区域仍有效）；非毛玻璃态不透明。未选中项两态均透明。
    val frostedContext = LocalNavigationFrosted.current
    val isLightScheme = MaterialTheme.colorScheme.background.luminance() >= 0.5f
    // 在 primary（饱和/亮）与 primaryContainer（浅/中）两 token 间插值微调，让两态各落在「明显但不过头」的中间档：
    // - 浅色态：从饱和的 primary 往浅的 primaryContainer 挪 0.3，避免选中块过深。
    // - 深色态：从中蓝 primaryContainer 往亮蓝 primary 挪 0.3，提高亮度/饱和度使其更醒目。
    val selectedContainerBase = if (isLightScheme) {
        lerp(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer, 0.3f)
    } else {
        lerp(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.primary, 0.3f)
    }
    val selectedContentColor =
        if (isLightScheme) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer
    // 逐帧的 frostedAlpha 在绘制期读取，且画在 Surface **内部**（受其 `.clip(shapes.large)` 约束，
    // 与原 `color =` 的圆角一致）。若在组合期读，每个选中项都会在进出毛玻璃的 220ms 内每帧重组。
    val selectedContainerBackground = if (selected) {
        Modifier.drawBehind {
            drawRect(
                selectedContainerBase.copy(
                    alpha = 1f - (1f - NavigationFrostedSelectedContainerAlpha) * frostedContext.alpha,
                ),
            )
        }
    } else {
        Modifier
    }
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
        color = Color.Transparent,
        contentColor = if (selected) {
            selectedContentColor
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Box(
            modifier = Modifier.fillMaxSize().then(selectedContainerBackground),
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
 * 手势取消时先调用 [onDragCancelled]（调用方据此恢复拖拽起点顺序），库随后同步调用 onDragStopped，
 * 届时顺序未变，不会提交（reorderable 在结束与取消时都调用 onDragStopped，见 ReorderableDraft）。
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
    onDragCancelled: () -> Unit,
    onDragStopped: () -> Unit,
) {
    val workObserver = LocalNavigationWorkObserver.current.takeIf { servers.isNotEmpty() }
    // Unlike the commit range, this covers only synchronous calls in this invocation.
    // Lazy item subcomposition runs during measure and is observed separately below.
    val sectionStart = workObserver?.nowNanos()
    if (workObserver != null) ObserveNavigationComposition(workObserver, NavigationWorkStage.Sidebar)
    val strings = sidebarServerStrings()
    val haptic = LocalHapticFeedback.current
    val listStateStart = workObserver?.nowNanos()
    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        onServerMoved(from.index, to.index)
    }
    val latestOnDragCancelled by rememberUpdatedState(onDragCancelled)
    val dragGestureDetector = remember {
        cancelAwareDragGestureDetector(DragGestureDetector.LongPress) { onCancel ->
            latestOnDragCancelled()
            onCancel()
        }
    }
    if (listStateStart != null) workObserver.span(NavigationWorkStage.SidebarListState, "setup", listStateStart, workObserver.nowNanos())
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

    Column(modifier = Modifier.fillMaxSize().observeNavigationWork(workObserver, NavigationWorkStage.Sidebar)) {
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
                        val reorderItemStart = workObserver?.nowNanos()
                        ReorderableItem(reorderableState, key = server.id) { isDragging ->
                            val actionsStart = workObserver?.nowNanos()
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
                            if (actionsStart != null) workObserver.span(NavigationWorkStage.SidebarActions, "build", actionsStart, workObserver.nowNanos())
                            val contentStart = workObserver?.nowNanos()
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
                                // 与 longPressDraggableHandle 手势等价（库内即 draggableHandle + LongPress 检测器），
                                // 换用可传检测器的重载以区分取消。
                                dragModifier = Modifier.draggableHandle(
                                    onDragStarted = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onDragStarted()
                                    },
                                    onDragStopped = onDragStopped,
                                    dragGestureDetector = dragGestureDetector,
                                ),
                                accessibilityActions = accessibilityActions,
                            )
                            if (contentStart != null) workObserver.span(NavigationWorkStage.SidebarServerContent, "compose-call", contentStart, workObserver.nowNanos())
                        }
                        if (reorderItemStart != null) workObserver.span(NavigationWorkStage.SidebarReorderItem, "compose-call", reorderItemStart, workObserver.nowNanos())
                    }
                }
            }
        }
    }
    if (sectionStart != null) workObserver.span(NavigationWorkStage.Sidebar, "compose-call", sectionStart, workObserver.nowNanos())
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

// 角标 tag 前缀。导航项与竖屏悬浮按钮各一套，渲染断言据此把「项上的角标」与「按钮上的聚合角标」
// 分开定位（两者可能同时存在，如 Drawer 展开时的悬浮按钮）。
private const val NavigationBadgeTagPrefix = "navigation-badge"
private const val PortraitNavigationBadgeTagPrefix = "portrait-navigation-badge"

/**
 * 把 [badge] 以 M3 [BadgedBox] 挂在 [icon] 右上角；`badge == null` 或 `count <= 0` 时**不渲染角标**
 * ——`BadgedBox` 的 badge 槽里什么都没有，而不是渲染一个空 badge（见 [YanamixNavigationBadge]）。
 *
 * 三档取主题里三组互不相同的配色（[colors]）：notice / failure 两档落在 container 对上（浅底深字），
 * critical 用饱和的 `error`（深底白字），使「最严重」在色相与明度上都与另外两档区分得开。
 *
 * 数字用阿拉伯数字、语言中立，故不经 i18n 分支；`testTag` 是 `$tagPrefix-${severity.name}`，
 * 档位名进 tag 使三档可分别定位（不是只断言「有一个角标」）。
 *
 * **不改变项几何**：M3 [BadgedBox] 把角标挂在图标右上角、不参与宿主的内容流；侧边栏项另有定尺图标槽
 * （`SideNavigationIconBoxSize = 24.dp`，见 `SideNavigationActionSurface`）把图标与角标一起框住，
 * 故角标既不推移标签、也不撑高项——这条由 `badgeDoesNotChangeItemBoundsOrSelection` 逐边断言。
 * （竖屏底部栏走 M3 `NavigationBarItem` 自己的图标槽布局，本单**未**对它的几何做断言。）
 */
@Composable
private fun BadgedNavigationIcon(
    badge: YanamixNavigationBadge?,
    tagPrefix: String,
    icon: @Composable () -> Unit,
) {
    BadgedBox(
        badge = {
            if (badge != null && badge.count > 0) {
                val (containerColor, contentColor) = badge.severity.colors()
                Badge(
                    containerColor = containerColor,
                    contentColor = contentColor,
                    modifier = Modifier.testTag("$tagPrefix-${badge.severity.name}"),
                ) {
                    Text(text = badge.count.toString())
                }
            }
        },
    ) {
        icon()
    }
}

@Composable
private fun YanamixNavigationBadgeSeverity.colors(): Pair<Color, Color> = when (this) {
    YanamixNavigationBadgeSeverity.Notice ->
        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer

    YanamixNavigationBadgeSeverity.Failure ->
        MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer

    YanamixNavigationBadgeSeverity.Critical ->
        MaterialTheme.colorScheme.error to MaterialTheme.colorScheme.onError
}

/**
 * 在 [base] 之上叠加顶部内边距。
 *
 * **必须实现 `equals`/`hashCode`**：本对象作为实参传给页面内容的 composable lambda（`content(padding)`）。
 * `PaddingValues` 被标注 `@Stable`，Compose 因此用 `equals` 判定「参数是否变化」来决定能否 skip；
 * 若沿用默认的引用相等，每次重建都判为「变了」，页面内容树就**永远无法 skip**——导航壳 / 顶栏的任何
 * 一次重组都会连带整页重组，与页面切换动画叠加即掉帧。
 */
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

    override fun equals(other: Any?): Boolean =
        other is TopAddedPaddingValues && other.base == base && other.extraTop == extraTop

    override fun hashCode(): Int = 31 * base.hashCode() + extraTop.hashCode()
}

private fun YanamixNavigationItem.navigationContentDescription(): String =
    if (!enabled && disabledLabel != null) {
        "$label $disabledLabel"
    } else {
        label
    }

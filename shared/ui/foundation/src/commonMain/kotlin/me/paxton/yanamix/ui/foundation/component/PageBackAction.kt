package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import me.paxton.yanamix.ui.foundation.theme.PageForegroundTransitionMillis
import me.paxton.yanamix.ui.foundation.theme.spacingS

// 竖屏左上角悬浮导航 / 返回按钮的边长。作为公共常量暴露，供页面内容计算
// 左上角避让偏移（如媒体库页服务器标识紧贴按钮右侧）。
val PortraitNavigationActionSize = 48.dp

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
            .yanamixSafeDrawingPadding(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            .padding(start = startInset + spacingS, end = endInset + spacingS, top = spacingS)
            .zIndex(1f)
    } else {
        Modifier
            .fillMaxWidth()
            .yanamixSafeDrawingPadding(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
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
                    .padding(start = spacingS, end = if (trailingAction != null) spacingS else 0.dp)
                    .semantics { heading() },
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
    val topSafeInset = yanamixSafeDrawingTopInset()
    val buttonTerm = if (compact) PortraitNavigationActionSize / 2 else PortraitNavigationActionSize
    val portraitStatusBarButtonTerm =
        if (compact) PortraitNavigationActionSize / 4 else PortraitNavigationActionSize / 2
    return if (isPortrait) {
        if (topSafeInset > 0.dp) {
            topSafeInset + spacingS + portraitStatusBarButtonTerm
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
            .yanamixSafeDrawingPadding(WindowInsetsSides.Top + WindowInsetsSides.Start)
            .padding(start = startInset + spacingS, top = spacingS)
            .zIndex(1f)
    } else {
        modifier
            .yanamixSafeDrawingPadding(WindowInsetsSides.Top + WindowInsetsSides.Start)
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

/**
 * 在 [base] 之上叠加顶部内边距。
 *
 * **必须实现 `equals`/`hashCode`**：本对象作为实参传给页面内容的 composable lambda（`content(padding)`）。
 * `PaddingValues` 被标注 `@Stable`，Compose 因此用 `equals` 判定「参数是否变化」来决定能否 skip；
 * 若沿用默认的引用相等，每次重建都判为「变了」，页面内容树就**永远无法 skip**——导航壳 / 顶栏的任何
 * 一次重组都会连带整页重组，与页面切换动画叠加即掉帧。
 */
internal class TopAddedPaddingValues(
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

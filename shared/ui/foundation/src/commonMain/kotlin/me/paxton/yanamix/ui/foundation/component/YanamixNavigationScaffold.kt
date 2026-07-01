package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Menu
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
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
    content: @Composable (PaddingValues) -> Unit,
) {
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
    var sideNavigationExpanded by remember(layout) {
        mutableStateOf(layout == YanamixNavigationLayout.Side)
    }
    LaunchedEffect(canOpenPortraitNavigation) {
        if (!canOpenPortraitNavigation) {
            portraitNavigationExpanded = false
        }
    }
    LaunchedEffect(portraitNavigationExpanded) {
        if (portraitNavigationExpanded) {
            portraitNavigationDragOffsetPx = 0f
        }
    }

    when (layout) {
        YanamixNavigationLayout.Bottom -> Box(modifier = modifier.fillMaxSize()) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                bottomBar = {
                    if (showNavigation) {
                        BottomNavigation(
                            items = compactItems,
                            onItemSelected = onItemSelected,
                        )
                    }
                },
            ) { padding ->
                val hasPortraitNavigationAction =
                    (backLabel != null && onBack != null) || canOpenPortraitNavigation
                val statusBarTopPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                val portraitActionContentTopPadding = if (statusBarTopPadding > 0.dp) {
                    statusBarTopPadding + spacingS + PortraitNavigationActionSize / 2
                } else {
                    spacingS + PortraitNavigationActionSize
                }
                val portraitContentPadding = if (hasPortraitNavigationAction) {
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
                    content(portraitContentPadding)
                    PortraitNavigationAction(
                        canOpenNavigation = canOpenPortraitNavigation,
                        backLabel = backLabel,
                        onBack = onBack,
                        onOpenNavigation = { portraitNavigationExpanded = true },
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
                    onBack = onBack,
                    onExpandedChange = { portraitNavigationExpanded = it },
                    onItemSelected = { id ->
                        onItemSelected(id)
                        portraitNavigationExpanded = false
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
            modifier = modifier,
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
                        onExpandedChange = { sideNavigationExpanded = it },
                        onItemSelected = onItemSelected,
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
                    val overlap = NavigationContentCornerRadius
                    val backText = backLabel
                    val backAction = onBack
                    val hasBack = backText != null && backAction != null
                    // 横屏返回入口为内容区左上角浮层（见 ADR-0022）。有返回时为页面内容预留顶部
                    // 安全空间，避免页面标题与返回浮层重合，与竖屏浮层避让保持一致。
                    val contentTop = if (hasBack) {
                        contentTopInset + spacingS + PortraitNavigationActionSize
                    } else {
                        contentTopInset
                    }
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
                            },
                        shape = RoundedCornerShape(topStart = overlap, bottomStart = overlap),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        content(PaddingValues(start = overlap, top = contentTop))
                    }
                    if (backText != null && backAction != null) {
                        // 返回浮层锚定内容区左上角；top 取 contentTopInset（桌面=标题栏高度）之下，
                        // 避开 desktop 标题拖拽带（见 ADR-0020），否则浮层会被窗口过程判为标题区而不可点击。
                        YanamixIconButton(
                            onClick = backAction,
                            contentDescription = backText,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(start = spacingS, top = contentTopInset + spacingS)
                                .zIndex(1f),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = backText,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PortraitNavigationAction(
    canOpenNavigation: Boolean,
    backLabel: String?,
    onBack: (() -> Unit)?,
    onOpenNavigation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = (backLabel != null && onBack != null) || canOpenNavigation,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        when {
            backLabel != null && onBack != null -> YanamixIconButton(
                onClick = onBack,
                contentDescription = backLabel,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = backLabel,
                )
            }
            canOpenNavigation -> YanamixIconButton(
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
    onItemSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
    applyStatusBarPadding: Boolean = false,
    animateWidth: Boolean = false,
    contentOverlap: Dp = 0.dp,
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
    val currentWidth = if (animateWidth) animatedWidth.value else targetWidth
    Surface(
        modifier = modifier
            .width(currentWidth)
            .fillMaxHeight(),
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
    label: (@Composable () -> Unit)? = null,
    icon: @Composable () -> Unit,
) {
    val buttonWidth = currentWidth - spacingS - spacingS
    // 图标位置固定在收起态可见区域中轴，展开收起过程不移动。
    // 页面面板从右侧遮挡 contentOverlap，收起态按钮宽度减去遮挡部分取中点。
    val iconCenter = (SideNavigationCollapsedWidth - spacingS - spacingS - contentOverlap) / 2f
    val labelStart = SideNavigationIconSlotSize
    val labelWidth = (buttonWidth - labelStart - spacingS).coerceAtLeast(0.dp)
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
    Spacer(modifier = Modifier.weight(1f))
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

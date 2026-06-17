package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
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
    val iconText: String,
    val selected: Boolean,
    val enabled: Boolean = true,
    val disabledLabel: String? = null,
    val placement: YanamixNavigationPlacement = YanamixNavigationPlacement.Main,
)

private val SideNavigationExpandedWidth = 220.dp
private val SideNavigationCollapsedWidth = 80.dp
private val SideNavigationItemHeight = 56.dp
private val SideNavigationIconSlotSize = SideNavigationItemHeight
private val SideNavigationIconBoxSize = 24.dp
private val PortraitNavigationActionSize = 48.dp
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
                    SideNavigation(
                        items = items,
                        expanded = sideNavigationExpanded,
                        backLabel = backLabel,
                        onBack = onBack,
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
                    Surface(
                        modifier = Modifier
                            .width(maxWidth + overlap)
                            .fillMaxHeight()
                            .offset(x = -overlap),
                        shape = RoundedCornerShape(topStart = overlap, bottomStart = overlap),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        content(PaddingValues(start = overlap, top = contentTopInset))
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
                Text(text = "<")
            }
            canOpenNavigation -> YanamixIconButton(
                onClick = onOpenNavigation,
                contentDescription = "打开导航",
            ) {
                Text(text = "...")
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
                icon = { Text(text = item.iconText) },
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
    val animatedWidth by animateDpAsState(targetValue = targetWidth)
    val currentWidth = if (animateWidth) animatedWidth else targetWidth
    val showExpandedContent = expanded || (animateWidth && currentWidth != targetWidth)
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
                .padding(vertical = spacingM)
                .animateContentSize(),
        ) {
            if (backLabel != null && onBack != null) {
                SideNavigationBackItem(
                    expanded = showExpandedContent,
                    currentWidth = currentWidth,
                    contentOverlap = contentOverlap,
                    backLabel = backLabel,
                    onBack = onBack,
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS))
            }
            SideNavigationToggle(
                expanded = showExpandedContent,
                currentWidth = currentWidth,
                contentOverlap = contentOverlap,
                onExpandedChange = onExpandedChange,
            )
            HorizontalDivider(modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS))
            PlacedNavigationItems(
                items = items,
                mainItem = { item ->
                    SideNavigationItem(
                        item = item,
                        expanded = showExpandedContent,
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
    expanded: Boolean,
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
        contentOverlap = contentOverlap,
        label = if (expanded) {
            { NavigationSingleLineText(text = backLabel) }
        } else {
            null
        },
        icon = {
            Text(text = "<")
        },
    )
}

@Composable
private fun SideNavigationToggle(
    expanded: Boolean,
    currentWidth: Dp,
    contentOverlap: Dp,
    onExpandedChange: (Boolean) -> Unit,
) {
    if (expanded) {
        SideNavigationActionSurface(
            selected = false,
            enabled = true,
            contentDescription = "收起侧边栏",
            onClick = { onExpandedChange(false) },
            currentWidth = currentWidth,
            contentOverlap = contentOverlap,
            label = { NavigationSingleLineText(text = "收起") },
            icon = { Text(text = "<") },
        )
    } else {
        SideNavigationActionSurface(
            selected = false,
            enabled = true,
            contentDescription = "展开侧边栏",
            onClick = { onExpandedChange(true) },
            currentWidth = currentWidth,
            contentOverlap = contentOverlap,
            label = null,
            icon = { Text(text = ">") },
        )
    }
}

@Composable
private fun SideNavigationItem(
    item: YanamixNavigationItem,
    expanded: Boolean,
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
        contentOverlap = contentOverlap,
        modifier = Modifier.navigationDisabledSemantics(item),
        label = if (expanded) {
            { NavigationItemLabel(item, singleLine = true) }
        } else {
            null
        },
        icon = {
            Text(text = item.iconText)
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
            .height(SideNavigationItemHeight)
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
                        .clipToBounds(),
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
    mainItem: @Composable (YanamixNavigationItem) -> Unit,
) {
    val topItems = items.filter { it.placement == YanamixNavigationPlacement.Top }
    val mainItems = items.filter { it.placement == YanamixNavigationPlacement.Main }
    val bottomItems = items.filter { it.placement == YanamixNavigationPlacement.Bottom }

    topItems.forEach { item -> mainItem(item) }
    if (topItems.isNotEmpty()) {
        HorizontalDivider(modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS))
    }
    mainItems.forEach { item -> mainItem(item) }
    Spacer(modifier = Modifier.weight(1f))
    if (bottomItems.isNotEmpty()) {
        HorizontalDivider(modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS))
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

package me.paxton.yanamix.ui.foundation.component

import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

internal val SideNavigationExpandedWidth = 220.dp
internal val SideNavigationExpandedMaxWidth = 280.dp
private val SideNavigationCollapsedWidth = 80.dp
private val SideNavigationItemHeight = 56.dp
private val SideNavigationCollapsedItemHeight = 48.dp
private val SideNavigationCollapsedDividerVerticalPadding = 4.dp
private val SideNavigationIconSlotSize = SideNavigationItemHeight
internal val SideNavigationIconBoxSize = 24.dp

// 毛玻璃侧边栏选中项的半透明容器不透明度：仍保持半透明（<1），让下方侧边栏遮罩（sidebarScrimAlpha
// 拖拽条）与模糊背景仍透过选中容器叠加显现；但深色毛玻璃态下 0.55 会让深色 secondaryContainer
// 被稀释、对比塌陷、选中态不明显，故上调至 0.8——比原来更实、对比更强，同时保留磨砂通透感与拖拽条影响。
private const val NavigationFrostedSelectedContainerAlpha: Float = 0.8f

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
            if (layoutDirection == LayoutDirection.Rtl) {
                addRoundRect(
                    RoundRect(
                        left = 0f,
                        top = 0f,
                        right = overlapPx,
                        bottom = size.height,
                        topLeftCornerRadius = CornerRadius.Zero,
                        topRightCornerRadius = CornerRadius(overlapPx, overlapPx),
                        bottomRightCornerRadius = CornerRadius(overlapPx, overlapPx),
                        bottomLeftCornerRadius = CornerRadius.Zero,
                    ),
                )
            } else {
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
        }
        val notchedPath = Path().apply { op(fullPath, notchPath, PathOperation.Difference) }
        return Outline.Generic(notchedPath)
    }
}

@Composable
internal fun SideNavigation(
    items: List<YanamixNavigationItem>,
    expanded: Boolean,
    backLabel: String?,
    onBack: (() -> Unit)?,
    onExpandedChange: (Boolean) -> Unit,
    onBackgroundTap: () -> Unit = {},
    onItemSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
    applySafeDrawingPadding: Boolean = false,
    animateWidth: Boolean = false,
    contentOverlap: Dp = 0.dp,
    maxExpandedWidth: Dp = SideNavigationExpandedMaxWidth,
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
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val baseLabelStyle = LocalTextStyle.current
    val collapseLabel = appStringResource(AppStrings.log_viewer_collapse)
    val effectiveMaxExpandedWidth = maxExpandedWidth.coerceAtLeast(SideNavigationExpandedWidth)
    val expandedWidth = remember(
        items,
        backLabel,
        collapseLabel,
        contentOverlap,
        effectiveMaxExpandedWidth,
        density,
        baseLabelStyle,
    ) {
        // 仅按固定导航项文案（返回/收起/导航入口）按需扩展宽度，避免任意长服务器名撑宽侧边栏吞掉内容区；
        // 服务器长名称统一由单行省略号收尾。
        val labelTexts = buildList {
            if (backLabel != null) add(backLabel)
            add(collapseLabel)
            items.forEach { add(it.label) }
        }
        val maxLabelWidth = with(density) {
            labelTexts.maxOfOrNull { text ->
                textMeasurer.measure(text = text, style = baseLabelStyle, maxLines = 1).size.width.toDp()
            } ?: 0.dp
        }
        val trailingInset = maxOf(spacingS, contentOverlap)
        // 至少保留 220dp 简中基线；遇到较长导航文案时按需扩展至调用方允许上限（窄横屏下由壳层收紧），超出则省略号收尾。
        val neededWidth = spacingS * 2 + SideNavigationIconSlotSize + maxLabelWidth + trailingInset
        neededWidth.coerceIn(SideNavigationExpandedWidth, effectiveMaxExpandedWidth)
    }
    val targetWidth = if (expanded) expandedWidth else SideNavigationCollapsedWidth
    val transition = updateTransition(targetState = expanded, label = "sideNav")
    val animatedWidth = animateDpAsState(targetValue = targetWidth, label = "width")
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
                .then(if (applySafeDrawingPadding) Modifier.yanamixSafeDrawingPadding() else Modifier)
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
        contentDescription = appStringResource(
            if (expanded) AppStrings.app_shell_sidebar_collapse else AppStrings.app_shell_sidebar_expand,
        ),
        onClick = { onExpandedChange(!expanded) },
        currentWidth = currentWidth,
        itemHeight = itemHeight,
        labelAlpha = labelAlpha,
        contentOverlap = contentOverlap,
        label = { NavigationSingleLineText(text = appStringResource(AppStrings.log_viewer_collapse)) },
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
        modifier = Modifier
            .then(item.focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
            .navigationDisabledSemantics(item),
        label = { NavigationItemLabel(item, singleLine = true) },
        icon = {
            BadgedNavigationIcon(badge = item.badge, tagPrefix = NavigationBadgeTagPrefix) {
                Icon(imageVector = item.icon, contentDescription = item.label)
            }
        },
    )
}

@Composable
internal fun SideNavigationActionSurface(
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
    // 右侧预留须覆盖 contentOverlap，确保单行省略号在内容面板圆角切口左侧可见，不被遮挡。
    val trailingInset = maxOf(spacingS, contentOverlap)
    val labelWidth = (buttonWidth - labelStart - trailingInset - endContentWidth).coerceAtLeast(0.dp)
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
            .heightIn(min = itemHeight)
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
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = itemHeight)
                .then(selectedContainerBackground),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = iconCenter - SideNavigationIconBoxSize / 2f)
                    .width(SideNavigationIconBoxSize),
                contentAlignment = Alignment.Center,
            ) {
                icon()
            }
            if (label != null) {
                Box(
                    modifier = Modifier
                        .offset(x = labelStart)
                        .width(labelWidth)
                        .padding(vertical = spacingXS)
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

private fun YanamixNavigationItem.navigationContentDescription(): String =
    if (!enabled && disabledLabel != null) {
        "$label $disabledLabel"
    } else {
        label
    }

private fun Modifier.navigationDisabledSemantics(item: YanamixNavigationItem): Modifier =
    if (item.enabled) this else semantics { disabled() }

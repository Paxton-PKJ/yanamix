package me.paxton.yanamix.videoplayer.ui

import kotlinx.coroutines.CancellationException

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusL
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusS
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed

// 倍速调节范围与步进（grilling Q2/Q3/Q4 共识）：范围 0.25×–4.0×；收起态 +/- 按钮 0.1× 步进；
// 展开轮盘 0.25× 档位。全部以「百分之一倍」的整数存储，避免 Float 反复累加导致的档位漂移。
private const val PlaybackSpeedMinPercent = 25
private const val PlaybackSpeedMaxPercent = 400
private const val PlaybackSpeedButtonStepPercent = 10
private const val PlaybackSpeedTickStepPercent = 25
// 三个圆角矩形按钮的半透明深色底透明度（Q11 共识：具名常量，便于统一调节可见度）。
// internal（非 private）：右侧中部入口按钮（PlayerSideActions.kt）沿用同一档底衬透明度，避免出现第二份数值。
internal const val PlaybackSpeedButtonBackgroundAlpha = 0.35f
// 展开轮盘可见档位数（奇数，中心档与收起态数值按钮对齐）。上下各留 (n/2) 档空白供首/末档滚到中心。
private const val PlaybackSpeedWheelVisibleTicks = 5
// 展开轮盘中心高亮窗透明度（微弱高亮，标示当前选中档所在的中心行）。
private const val PlaybackSpeedWheelHighlightAlpha = 0.18f
internal const val PlaybackSpeedCapsuleTestTag = "player-speed-capsule"
internal const val PlaybackSpeedHighlightTestTag = "player-speed-highlight"

// 单档行高 / 控件列宽度。行高统一用于收起态按钮与展开轮盘每档，保证中心档与按钮视觉对齐。
internal val PlaybackSpeedTickHeight = 40.dp
// 控件列宽度：保方正感（收起态每分区 52×40dp 接近方正略扁），最宽档位文本「4.0×/400%」两侧各留约 6dp 不贴边。
internal val PlaybackSpeedControlWidth = 52.dp

internal fun playbackSpeedScaledTickHeight(fontScale: Float): Dp =
    PlaybackSpeedTickHeight * fontScale.coerceAtLeast(1f)

internal fun playbackSpeedScaledControlWidth(fontScale: Float): Dp =
    PlaybackSpeedControlWidth * fontScale.coerceAtLeast(1f)
// 收起 ↔ 展开的高度伸展与内容 crossfade 共用时长（grilling B-Q5）。对齐同模块选集抽屉滑动节奏
// （EPISODE_DRAWER_SLIDE_MS=260，同属播放器 overlay 展开/收起类过渡），另立具名常量以免语义误导。
private const val PlaybackSpeedTransitionMillis = 260
// 收起态三分区之间的水平细分隔线透明度（grilling B-Q2：低透明度，仅示可点区边界，不破坏整体感）。
private const val PlaybackSpeedDividerAlpha = 0.12f

// 常驻倍速控件（overlay 左中部）。整体是一颗大圆角矩形胶囊（grilling B-Q1/B-Q7：cornerRadiusL 连续底衬），
// 收起态内分三等分区（加速 / 数值 / 减速，两条低透明度细分隔线示界，B-Q2），点数值展开为 0.25 档垂直轮盘。
// 收起 ↔ 展开：胶囊高度 animateDpAsState 伸展（120↔200dp）+ 内容 Crossfade（三分区 ↔ 轮盘），共用
// PlaybackSpeedTransitionMillis（B-Q4/B-Q5）；CenterStart 锚定使中点数值/中心档原地对齐（B-Q6）。
// 过渡进行中经 onTransitioningChange 回传给宿主暂停自动隐藏（B-Q10），并锁内容点击避免叠加期歧义（B-Q9）。
// 收起 +/- 按 0.1× 步进（Q3），展开轮盘按 0.25× 档（Q2/Q4）。整体透明度跟随 overlay 淡入淡出。
@Composable
internal fun PlayerSpeedColumn(
    currentSpeed: PlaybackSpeed,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSpeedSelected: (Float) -> Unit,
    onTransitioningChange: (Boolean) -> Unit,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    alpha: Float,
    modifier: Modifier = Modifier,
    speedBoostActive: Boolean = false,
    onToggleSpeedBoost: (() -> Unit)? = null,
    valueButtonFocusRequester: FocusRequester? = null,
    restoreValueFocusVersion: Int = 0,
) {
    // 收起态数值与 +/- 以「原始百分之一倍」为准（round(rate*100)，夹到 [25,400]）——不吸附 0.25 档，
    // 这样 0.1× 步进的中间档（如 1.1×、1.35×）能如实显示；轮盘中心定位另用 0.25 档对齐（见下）。
    val rawPercent = remember(currentSpeed) {
        (currentSpeed.rate * 100).roundToInt().coerceIn(PlaybackSpeedMinPercent, PlaybackSpeedMaxPercent)
    }
    val ticks = remember {
        (PlaybackSpeedMinPercent..PlaybackSpeedMaxPercent step PlaybackSpeedTickStepPercent).toList()
    }
    // 轮盘渲染方向反转（B2-Q2）：顶部 4.0× → 底部 0.25×（越往下越慢）。ticks 本身保持升序供 +/- 按值
    // 比较（firstOrNull{it>rawPercent} 需升序），轮盘另用降序列表——其内部一切基于传入列表的 index↔percent
    // 映射自洽，故轮盘零改动即随之反向。
    val wheelTicks = remember(ticks) { ticks.reversed() }

    val fontScale = LocalDensity.current.fontScale
    val scaledTickHeight = playbackSpeedScaledTickHeight(fontScale)
    val scaledControlWidth = playbackSpeedScaledControlWidth(fontScale)
    val collapsedHeight = scaledTickHeight * 3
    val expandedHeight = scaledTickHeight * PlaybackSpeedWheelVisibleTicks

    // 胶囊高度伸展：收起 3 档 ↔ 展开 5 档，tween + FastOutSlowIn（B-Q4/B-Q5）。
    val targetHeight = if (expanded) expandedHeight else collapsedHeight
    val capsuleHeight by animateDpAsState(
        targetValue = targetHeight,
        animationSpec = tween(durationMillis = PlaybackSpeedTransitionMillis, easing = FastOutSlowInEasing),
        label = "speedCapsuleHeight",
    )
    // 过渡进行中判定：高度尚未到达目标即为过渡态。animateDpAsState 结束时精确 snap 到 target，故相等即落定。
    // 过渡态用于（B-Q9）锁内容点击、（B-Q10）经回调暂停宿主自动隐藏。首帧 height==target → 非过渡，正确。
    val transitioning = capsuleHeight != targetHeight
    LaunchedEffect(transitioning) { onTransitioningChange(transitioning) }

    val wheelFocusRequester = remember { FocusRequester() }
    var pendingValueFocus by remember { mutableStateOf(false) }
    var lastHandledRestoreVersion by remember { mutableStateOf(restoreValueFocusVersion) }
    if (restoreValueFocusVersion != lastHandledRestoreVersion) {
        lastHandledRestoreVersion = restoreValueFocusVersion
        pendingValueFocus = true
    }

    LaunchedEffect(expanded) {
        if (expanded) {
            try {
                wheelFocusRequester.requestFocus()
            } catch (error: CancellationException) {
                throw error
            } catch (_: IllegalStateException) {
                // 节点尚未完成附着时忽略。
            }
        }
    }

    LaunchedEffect(expanded, transitioning, pendingValueFocus) {
        if (!expanded && !transitioning && pendingValueFocus && valueButtonFocusRequester != null) {
            try {
                valueButtonFocusRequester.requestFocus()
            } catch (error: CancellationException) {
                throw error
            } catch (_: IllegalStateException) {
                // 节点尚未完成附着时忽略。
            }
            pendingValueFocus = false
        }
    }

    Column(
        modifier = modifier.alpha(alpha),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        Box(
            modifier = Modifier
                .testTag(PlaybackSpeedCapsuleTestTag)
                .width(scaledControlWidth)
                .height(capsuleHeight)
                .clip(RoundedCornerShape(cornerRadiusL))
                .background(Color.Black.copy(alpha = PlaybackSpeedButtonBackgroundAlpha))
                .onPreviewKeyEvent { event ->
                    if (expanded && isOverlayDismissKey(event.key)) {
                        if (event.type == KeyEventType.KeyDown) {
                            pendingValueFocus = true
                            onExpandedChange(false)
                        }
                        true
                    } else {
                        false
                    }
                }
                .focusRequester(wheelFocusRequester)
                .focusable(enabled = expanded),
        ) {
            // 内容交叉淡入淡出：收起三分区 ↔ 展开轮盘。与高度伸展共用时长同步启停（B-Q4）。
            Crossfade(
                targetState = expanded,
                animationSpec = tween(durationMillis = PlaybackSpeedTransitionMillis, easing = FastOutSlowInEasing),
                label = "speedCapsuleContent",
                modifier = Modifier.fillMaxSize(),
            ) { isExpanded ->
                if (isExpanded) {
                    PlaybackSpeedWheel(
                        ticks = wheelTicks,
                        // 展开定位到当前倍率最近的 0.25 档（Q4 量化对齐）。
                        centerPercent = playbackSpeedToNearestTickPercent(currentSpeed.rate),
                        onTickCentered = { percent -> onSpeedSelected(percent / 100f) },
                        onCenterTickTapped = { onExpandedChange(false) },
                        // 过渡进行中锁点击（B-Q9）：淡入淡出叠加期两套内容重叠，点击语义歧义，落定后才响应。
                        interactive = !transitioning,
                        strings = strings,
                        contentColor = contentColor,
                        tickHeight = scaledTickHeight,
                        controlWidth = scaledControlWidth,
                        expandedHeight = expandedHeight,
                    )
                } else {
                    PlaybackSpeedCollapsedContent(
                        rawPercent = rawPercent,
                        onIncrease = {
                            val next = stepPlaybackSpeedPercent(rawPercent, direction = 1)
                            if (next != null) onSpeedSelected(next / 100f)
                        },
                        onDecrease = {
                            val next = stepPlaybackSpeedPercent(rawPercent, direction = -1)
                            if (next != null) onSpeedSelected(next / 100f)
                        },
                        onValueTapped = { onExpandedChange(true) },
                        interactive = !transitioning,
                        strings = strings,
                        contentColor = contentColor,
                        collapsedHeight = collapsedHeight,
                        valueButtonFocusRequester = valueButtonFocusRequester,
                    )
                }
            }
        }
        if (onToggleSpeedBoost != null) {
            val boostStateText = if (speedBoostActive) strings.speedBoostOn else strings.speedBoostOff
            val boostContainerColor = if (speedBoostActive) {
                MaterialTheme.colorScheme.primary
            } else {
                Color.Black.copy(alpha = PlaybackSpeedButtonBackgroundAlpha)
            }
            val boostIconColor = if (speedBoostActive) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                contentColor
            }
            Box(
                modifier = Modifier
                    .width(scaledControlWidth)
                    .height(scaledTickHeight)
                    .clip(RoundedCornerShape(cornerRadiusL))
                    .background(boostContainerColor)
                    .semantics {
                        contentDescription = strings.speedBoost
                        stateDescription = boostStateText
                    }
                    .clickable(
                        role = Role.Button,
                        onClickLabel = strings.speedBoost,
                        onClick = onToggleSpeedBoost,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.FastForward,
                    contentDescription = null,
                    tint = boostIconColor,
                )
            }
        }
    }
}

// 收起态三等分内容（无自身底衬，底衬由外层胶囊统一提供）：加速（+0.1，触顶禁用）/ 数值（点击展开轮盘）/
// 减速（-0.1，触底禁用）。三区 weight(1f) 均分胶囊高度，之间夹两条低透明度细分隔线（B-Q2）；分隔线属本
// 内容层，展开时随 Crossfade 一起淡出（B-Q11）。interactive=false（过渡中）时整体不响应点击（B-Q9）。
@Composable
private fun PlaybackSpeedCollapsedContent(
    rawPercent: Int,
    onIncrease: () -> Unit,
    onDecrease: () -> Unit,
    onValueTapped: () -> Unit,
    interactive: Boolean,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    collapsedHeight: Dp,
    valueButtonFocusRequester: FocusRequester? = null,
) {
    // 收起态三分区用 requiredHeight 恒定为收起态高度 + 顶部对齐锚定（B2-Q5）：与轮盘同理，Crossfade 期间
    // 胶囊高度在收起↔展开间伸展，若三分区 fillMaxSize 会跟着每帧重新三等分、字体上下窜动。固定为 collapsedHeight 令其
    // 尺寸恒定；展开动画期间超出/不足部分随 Crossfade 淡出，顶部锚定使其不窜动。
    val speedStateText = formatPlaybackSpeedPercent(rawPercent)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .requiredHeight(collapsedHeight),
    ) {
        SpeedCapsuleSegment(
            onClick = onIncrease,
            enabled = interactive && rawPercent < PlaybackSpeedMaxPercent,
            contentDescription = strings.increaseSpeed,
            stateDescription = speedStateText,
            modifier = Modifier.weight(1f),
        ) { enabled ->
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                tint = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
            )
        }
        HorizontalDivider(
            thickness = 1.dp,
            color = contentColor.copy(alpha = PlaybackSpeedDividerAlpha),
        )
        SpeedCapsuleSegment(
            onClick = onValueTapped,
            enabled = interactive,
            contentDescription = strings.playbackSpeed,
            stateDescription = speedStateText,
            modifier = Modifier
                .weight(1f)
                .then(
                    if (valueButtonFocusRequester != null) {
                        Modifier.focusRequester(valueButtonFocusRequester)
                    } else {
                        Modifier
                    },
                ),
        ) { _ ->
            // 数值方向性滚动过渡（B3-Q1/Q2）：点 +（值增大）旧值上移出、新值从下进（向上滚）；点 −（值减小）
            // 反向。方向由 AnimatedContent 内比较 target 与上一次 initial 值判定（Q3：无需调用方传差值）。
            // 时长/曲线复用 PlaybackSpeedTransitionMillis + FastOutSlowIn，与胶囊/轮盘同节奏（Q5，零新增常量）。
            AnimatedContent(
                targetState = rawPercent,
                transitionSpec = {
                    val increasing = targetState > initialState
                    val spec = tween<IntOffset>(
                        durationMillis = PlaybackSpeedTransitionMillis,
                        easing = FastOutSlowInEasing,
                    )
                    val fadeSpec = tween<Float>(
                        durationMillis = PlaybackSpeedTransitionMillis,
                        easing = FastOutSlowInEasing,
                    )
                    if (increasing) {
                        // 值增大：新值从下方滑入、旧值向上滑出（视觉“往上滚”）。
                        (slideInVertically(spec) { it } + fadeIn(fadeSpec))
                            .togetherWith(slideOutVertically(spec) { -it } + fadeOut(fadeSpec))
                    } else {
                        // 值减小：新值从上方滑入、旧值向下滑出。
                        (slideInVertically(spec) { -it } + fadeIn(fadeSpec))
                            .togetherWith(slideOutVertically(spec) { it } + fadeOut(fadeSpec))
                    }
                },
                // 滑出的旧值裁到分区内，不溢出盖住分隔线（Q7）。
                modifier = Modifier.clipToBounds(),
                label = "speedValueRoll",
            ) { percent ->
                Text(
                    text = formatPlaybackSpeedPercent(percent),
                    color = contentColor,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        HorizontalDivider(
            thickness = 1.dp,
            color = contentColor.copy(alpha = PlaybackSpeedDividerAlpha),
        )
        SpeedCapsuleSegment(
            onClick = onDecrease,
            enabled = interactive && rawPercent > PlaybackSpeedMinPercent,
            contentDescription = strings.decreaseSpeed,
            stateDescription = speedStateText,
            modifier = Modifier.weight(1f),
        ) { enabled ->
            Icon(
                imageVector = Icons.Filled.Remove,
                contentDescription = null,
                tint = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
            )
        }
    }
}

// 胶囊内单个分区：无底衬（底衬在外层胶囊），仅承载点击与居中内容。contentDescription/stateDescription 供无障碍。
@Composable
private fun SpeedCapsuleSegment(
    onClick: () -> Unit,
    enabled: Boolean,
    contentDescription: String,
    stateDescription: String,
    modifier: Modifier = Modifier,
    content: @Composable (enabled: Boolean) -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                this.contentDescription = contentDescription
                this.stateDescription = stateDescription
            }
            .clickable(
                enabled = enabled,
                onClickLabel = contentDescription,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content(enabled)
    }
}

// 展开态 0.25 档垂直轮盘：LazyColumn + 吸附 fling，中心行为选中档。上下各留 (visible/2) 档 contentPadding
// 使首/末档也能滚到中心。中心档变化即时下发（Q3）；点中心档收起（Q7），点非中心档滚到中心。
// 无自身底衬/固定高度（B-Q13）：fillMaxSize 填满外层胶囊，底衬由胶囊统一提供，故 Crossfade 期间背景连续不闪。
@Composable
private fun PlaybackSpeedWheel(
    ticks: List<Int>,
    centerPercent: Int,
    onTickCentered: (Int) -> Unit,
    onCenterTickTapped: () -> Unit,
    interactive: Boolean,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    tickHeight: Dp,
    controlWidth: Dp,
    expandedHeight: Dp,
) {
    val initialIndex = remember(ticks, centerPercent) {
        ticks.indexOf(centerPercent).coerceAtLeast(0)
    }
    // 从创建即定位到当前档（B-Q13-C）：initialFirstVisibleItemIndex 让首帧就落在中心行，避免 scrollToItem
    // 先渲染 0.25× 顶部再跳到中心的跳帧。配合 contentPadding=edgePadding，该 index 对齐到 viewport 中心。
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val flingBehavior = rememberSnapFlingBehavior(listState)
    val scope = rememberCoroutineScope()

    // 中心档索引（B-Q2 修 off-by-one）：直接由 snap 锚定的 firstVisibleItemIndex + 其滚动偏移派生，而非
    // 用连续像素中点 (viewportStart+viewportEnd)/2 去扫最近 item。后者曾稳态偏一档——Compose 的
    // viewportStartOffset 含 beforeContentPadding 负偏移，中点被算偏，扫出的档比高亮框物理框住的那档小 1
    // （列表里“上面”一档 = 更慢的值），故开一下就关也会误选高亮上方一档。改法：吸附完成后 centered 档恒等于
    // firstVisibleItemIndex；滚动偏移越过半档则进位到下一档。高亮框与提交值同源于 firstVisibleItemIndex，
    // 构造上不可能再错位。
    val centeredIndex by remember {
        derivedStateOf {
            val first = listState.firstVisibleItemIndex
            val itemPx = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0
            val advance = if (itemPx > 0 && listState.firstVisibleItemScrollOffset > itemPx / 2) 1 else 0
            (first + advance).coerceIn(0, ticks.lastIndex)
        }
    }

    // 中心档变化即时下发（Q3），但过渡进行中冻结提交（B-Q1）：收起/展开动画期间视口几何会抖动，若此时仍
    // 提交 centeredIndex，会把动画中途的瞬态档误当作用户选择下发（正是“关闭时选中高亮上方一档”的触发面）。
    // 仅在 interactive（非过渡态）时提交，保证关闭时下发的恒是用户最后手动停住的高亮档。
    // interactive 是普通形参，snapshotFlow 只追踪快照 State 读取，故经 rememberUpdatedState 转成 State
    // 后在 flow 内读 .value，才能让 interactive 翻转触发重算。drop(1) 跳过初始定位产生的首个（与当前相同的）
    // 值，避免冗余回写。
    val interactiveState = rememberUpdatedState(interactive)
    LaunchedEffect(Unit) {
        snapshotFlow { if (interactiveState.value) centeredIndex else null }
            .filterNotNull()
            .distinctUntilChanged()
            .drop(1)
            .collect { index ->
                if (index in ticks.indices) onTickCentered(ticks[index])
            }
    }

    val edgePadding = tickHeight * (PlaybackSpeedWheelVisibleTicks / 2)

    // 轮盘内容用 requiredHeight 恒定为展开态高度（B-Q1-A）：普通 height 会被外层收缩中的胶囊父约束 coerce
    // 回收起态高度，导致 LazyColumn 视口仍随动画收缩、firstVisibleItemScrollOffset 抖动。
    // requiredHeight 无视父 max 约束，视口几何恒定；超出胶囊的部分由胶囊 clip 裁剪，收起淡出交给 Crossfade。
    // 顶部对齐消抖（B3-Q4/Q5-C）：内容盒锚定胶囊顶部而非居中。居中对齐会让内容相对收缩中的胶囊
    // 每帧重算居中偏移 → 内容整体上下窜动（“胶囊带字体抖动”根因）。TopStart 令内容顶边恒锚
    // 胶囊顶部、不随高度重算，底部溢出由 clip 裁剪 + 同步淡出，伸展动态感保留而抖动消除。展开稳态
    // 完全重合，高亮框仍在正中。
    Box(
        modifier = Modifier
            .width(controlWidth)
            .requiredHeight(expandedHeight),
        contentAlignment = Alignment.TopStart,
    ) {
        // 中心高亮窗：标示选中档所在中心行。轮盘用 contentPadding=edgePadding（上下各 visible/2 档）
        // 把选中档吸附到视口正中，故高亮框必须落在视口垂直中心那一行——用 Alignment.Center 覆盖父
        // Box 的 TopStart 对齐（父用 TopStart 是为消除高度伸展期的居中重算抖动，见上方注释；那只针对
        // LazyColumn 内容盒，高亮框是独立兄弟节点，须各自对齐）。此前高亮框继承 TopStart 落在顶部第 0
        // 行，与实际居中的选中档错开 (visible/2) 行，表现为「高亮停在轮盘第一个而非中央」。
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .height(tickHeight)
                .clip(RoundedCornerShape(cornerRadiusS))
                .background(contentColor.copy(alpha = PlaybackSpeedWheelHighlightAlpha))
                .testTag(PlaybackSpeedHighlightTestTag),
        )
        LazyColumn(
            state = listState,
            flingBehavior = flingBehavior,
            contentPadding = PaddingValues(vertical = edgePadding),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(ticks) { percent ->
                val isCentered = ticks.getOrNull(centeredIndex) == percent
                val speedLabel = formatPlaybackSpeedPercent(percent)
                val rowDescription = "${strings.playbackSpeed} $speedLabel"
                val rowState = if (isCentered) strings.speedSelected else strings.speedUnselected
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(tickHeight)
                        .semantics(mergeDescendants = true) {
                            contentDescription = rowDescription
                            stateDescription = rowState
                        }
                        .clickable(
                            enabled = interactive,
                            role = Role.Button,
                            onClickLabel = rowDescription,
                        ) {
                            if (isCentered) {
                                onCenterTickTapped()
                            } else {
                                scope.launch { listState.animateScrollToItem(ticks.indexOf(percent)) }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = speedLabel,
                        color = if (isCentered) contentColor else contentColor.copy(alpha = 0.55f),
                        style = if (isCentered) {
                            MaterialTheme.typography.titleSmall
                        } else {
                            MaterialTheme.typography.bodyMedium
                        },
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

// Q9 相对长按加速：把配置的长按倍率乘到「加速前基准速度」上，得到最终绝对速度，再夹到播放器上限 4.0×
// （PlaybackSpeedMaxPercent / 100）。下限只做正数保护（base>0 由 PlaybackSpeed 保证，multiplier≥1）。
// 基准 1.0× 时结果 == multiplier（与旧绝对逻辑零回归）；基准 1.5×、倍率 2× → 3.0×；基准 3× 倍率 2× → 夹到 4.0×。
// 纯函数，供单测覆盖。
internal fun longPressBoostedSpeed(baseRate: Float, multiplier: Float): Float =
    (baseRate * multiplier).coerceAtMost(PlaybackSpeedMaxPercent / 100f)

// 常驻倍速控件的档位文案：统一补足两位小数 + "×"。入参为「百分之一倍」整数：
// 100→"1.00×"、125→"1.25×"、150→"1.50×"、400→"4.00×"。0.25 步进最多两位小数，故百分位补零即可对齐两位。
// 纯数字/符号指示，语言中立，无需本地化。纯函数，供单测覆盖。
internal fun formatPlaybackSpeedPercent(percent: Int): String {
    val whole = percent / 100
    val hundredths = percent % 100
    val fraction = if (hundredths < 10) "0$hundredths" else "$hundredths"
    return "$whole.$fraction×"
}

// Float 倍率 → 最接近的「百分之一倍」整数，并吸附到 0.25 档（Q4 量化对齐）后夹到 [25, 400]。
// 引擎回报的 currentSpeed 可能是任意实数（如长按加速余量或外部设置），据此对齐到最近展开档。
internal fun stepPlaybackSpeedPercent(rawPercent: Int, direction: Int): Int? {
    val clamped = rawPercent.coerceIn(PlaybackSpeedMinPercent, PlaybackSpeedMaxPercent)
    val ticks = (PlaybackSpeedMinPercent..PlaybackSpeedMaxPercent step PlaybackSpeedTickStepPercent)
    return when {
        direction > 0 -> ticks.firstOrNull { it > clamped }
        direction < 0 -> ticks.lastOrNull { it < clamped }
        else -> null
    }
}

internal fun playbackSpeedToNearestTickPercent(rate: Float): Int {
    val rawPercent = (rate * 100).roundToInt()
    val snapped = ((rawPercent + PlaybackSpeedTickStepPercent / 2) / PlaybackSpeedTickStepPercent) *
        PlaybackSpeedTickStepPercent
    return snapped.coerceIn(PlaybackSpeedMinPercent, PlaybackSpeedMaxPercent)
}

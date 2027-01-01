package me.paxton.yanamix.feature.details

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import me.paxton.yanamix.ui.foundation.shortcut.desktopTextInputShortcutGuard
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.ui.foundation.theme.cardElevation
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusL
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusS
import me.paxton.yanamix.ui.foundation.theme.focusHighlight
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 剧集行标题后的三分区定位胶囊：`< | 当前集数 | >`。
 *
 * 左右箭头是第一集 / 最后一集快捷定位，不是 ±1。中间点击展开纵向吸附选择器；
 * 选择器已展开时再点中间进入数字输入。滚动选择器只预览中央项，点击条目 /
 * 左右箭头 / 提交输入才写回 [onSelectEpisode]。
 */
@Composable
internal fun EpisodeJumpCapsule(
    episodes: List<EpisodeSummary>,
    selectedEpisodeRef: MediaRef?,
    playbackTargetRef: MediaRef?,
    onSelectEpisode: (EpisodeSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (episodes.isEmpty()) return

    val episodeIds = remember(episodes) { episodes.map { it.id.value } }
    val currentIndex = episodeJumpIndex(episodes, selectedEpisodeRef, playbackTargetRef)
    val currentEpisode = episodes[currentIndex]
    val currentNumber = episodeJumpNumber(currentEpisode, currentIndex)
    val strings = episodeJumpStrings()
    val capsuleHeight = episodeJumpCapsuleHeight()

    var mode by remember(episodeIds) { mutableStateOf(EpisodeJumpMode.Collapsed) }
    var inputValue by remember(episodeIds) { mutableStateOf(TextFieldValue()) }
    val focusManager = LocalFocusManager.current

    fun collapse(submitInput: Boolean) {
        if (mode == EpisodeJumpMode.Input && submitInput) {
            resolveEpisodeJumpInput(episodes, inputValue.text)?.let(onSelectEpisode)
        }
        mode = EpisodeJumpMode.Collapsed
        inputValue = TextFieldValue()
        focusManager.clearFocus()
    }

    fun enterInput() {
        val text = currentNumber.toString()
        inputValue = TextFieldValue(text, selection = TextRange(0, text.length))
        mode = EpisodeJumpMode.Input
    }

    fun submitInput(closePicker: Boolean) {
        resolveEpisodeJumpInput(episodes, inputValue.text)?.let(onSelectEpisode)
        inputValue = TextFieldValue()
        focusManager.clearFocus()
        mode = if (closePicker) EpisodeJumpMode.Collapsed else EpisodeJumpMode.Picker
    }

    fun selectFirst() {
        onSelectEpisode(episodes.first())
    }

    fun selectLast() {
        onSelectEpisode(episodes.last())
    }

    DisposableEffect(episodeIds) {
        onDispose {
            focusManager.clearFocus()
        }
    }

    var capsuleSize by remember { mutableStateOf(IntSize.Zero) }
    Box(
        modifier = modifier.onGloballyPositioned { coordinates ->
            capsuleSize = coordinates.size
        },
    ) {
        EpisodeJumpCapsuleRow(
            currentNumber = currentNumber,
            mode = mode,
            capsuleHeight = capsuleHeight,
            onFirstClick = ::selectFirst,
            onLastClick = ::selectLast,
            onMiddleClick = {
                when (mode) {
                    EpisodeJumpMode.Collapsed -> mode = EpisodeJumpMode.Picker
                    EpisodeJumpMode.Picker -> enterInput()
                    EpisodeJumpMode.Input -> Unit
                }
            },
            strings = strings,
            segmentsEnabled = mode == EpisodeJumpMode.Collapsed,
            firstTag = EpisodeJumpTags.First,
            middleTag = EpisodeJumpTags.Middle,
            lastTag = EpisodeJumpTags.Last,
            modifier = if (mode == EpisodeJumpMode.Collapsed) {
                Modifier
            } else {
                // 展开后由 Popup 内不透明胶囊副本承接点击。原胶囊只保留锚点尺寸，
                // 避免 Desktop 上透明 Popup 命中层把点击穿透到已禁用的原按钮。
                Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics {}
            },
        )

        val popupVisible = remember { MutableTransitionState(false) }
        popupVisible.targetState = mode != EpisodeJumpMode.Collapsed
        if (popupVisible.currentState || popupVisible.targetState) {
            Popup(
                popupPositionProvider = remember { EpisodeJumpPopupPositionProvider() },
                onDismissRequest = { collapse(submitInput = true) },
                properties = PopupProperties(focusable = true),
            ) {
                EpisodeJumpPopupContent(
                    episodes = episodes,
                    selectedIndex = currentIndex,
                    currentNumber = currentNumber,
                    mode = mode,
                    inputValue = inputValue,
                    onInputChange = { value ->
                        val filtered = filterEpisodeJumpInput(value.text)
                        inputValue = if (filtered == value.text) {
                            value
                        } else {
                            value.copy(text = filtered, selection = TextRange(filtered.length))
                        }
                    },
                    onSelectEpisode = onSelectEpisode,
                    onFirstClick = ::selectFirst,
                    onLastClick = ::selectLast,
                    onEnterInput = ::enterInput,
                    onSubmitInput = { submitInput(closePicker = false) },
                    onDismiss = { collapse(submitInput = true) },
                    strings = strings,
                    visibleState = popupVisible,
                    capsuleSize = capsuleSize,
                    capsuleHeight = capsuleHeight,
                )
            }
        }
    }
}

@Composable
private fun episodeJumpCapsuleHeight(): Dp {
    val lineHeight = MaterialTheme.typography.titleMedium.lineHeight
    val density = LocalDensity.current
    return with(density) { lineHeight.toDp() }
}

@Composable
private fun episodeJumpNumberStyle(): TextStyle = MaterialTheme.typography.labelMedium

/**
 * 中间集数槽位宽度：按当前集数在 [episodeJumpNumberStyle] 下的测量结果加左右内边距。
 * 输入态必须沿用同一宽度，避免 BasicTextField 的固有最小宽把胶囊撑开。
 */
@Composable
private fun episodeJumpMiddleWidth(currentNumber: Int): Dp {
    val style = episodeJumpNumberStyle()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val textWidthPx = remember(currentNumber, style, measurer) {
        measurer.measure(
            text = currentNumber.toString(),
            style = style,
            maxLines = 1,
        ).size.width
    }
    val textWidth = with(density) { textWidthPx.toDp() }
    return maxOf(EpisodeJumpMiddleMinWidth, textWidth + spacingXS * 2)
}

@Composable
private fun EpisodeJumpCapsuleRow(
    currentNumber: Int,
    mode: EpisodeJumpMode,
    capsuleHeight: Dp,
    onFirstClick: () -> Unit,
    onLastClick: () -> Unit,
    onMiddleClick: () -> Unit,
    strings: EpisodeJumpStrings,
    segmentsEnabled: Boolean,
    firstTag: String,
    middleTag: String,
    lastTag: String,
    modifier: Modifier = Modifier,
    showInputField: Boolean = false,
    inputValue: TextFieldValue = TextFieldValue(),
    onInputChange: (TextFieldValue) -> Unit = {},
    onSubmitInput: () -> Unit = {},
) {
    val shape = RoundedCornerShape(percent = 50)
    val arrowWidth = capsuleHeight
    val dividerHeight = (capsuleHeight * 0.55f)
    val middleWidth = episodeJumpMiddleWidth(currentNumber)
    val numberStyle = episodeJumpNumberStyle()
    Row(
        modifier = modifier
            .height(capsuleHeight)
            .clip(shape)
            .background(capsuleContainerColor())
            .border(width = 1.dp, color = capsuleOutlineColor(), shape = shape)
            .semantics { contentDescription = strings.capsule },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EpisodeJumpSegment(
            onClick = onFirstClick,
            enabled = segmentsEnabled,
            contentDescription = strings.first,
            testTag = firstTag,
            width = arrowWidth,
        ) {
            Icon(
                imageVector = Icons.Filled.ChevronLeft,
                contentDescription = null,
                modifier = Modifier.size(capsuleHeight * 0.6f),
            )
        }
        VerticalDivider(
            modifier = Modifier.height(dividerHeight),
            color = capsuleOutlineColor(),
        )
        EpisodeJumpSegment(
            onClick = onMiddleClick,
            enabled = segmentsEnabled && !showInputField,
            contentDescription = when (mode) {
                EpisodeJumpMode.Collapsed -> appStringResource(AppStrings.details_episode_jump_current, currentNumber)
                EpisodeJumpMode.Picker -> appStringResource(AppStrings.details_episode_jump_current_enter_input, currentNumber)
                EpisodeJumpMode.Input -> strings.input
            },
            testTag = middleTag,
            width = middleWidth,
        ) {
            if (showInputField) {
                EpisodeJumpInputField(
                    value = inputValue,
                    onValueChange = onInputChange,
                    onSubmit = onSubmitInput,
                    textStyle = numberStyle.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    ),
                    contentDescription = strings.input,
                    autoFocus = true,
                )
            } else {
                Text(
                    text = currentNumber.toString(),
                    style = numberStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
        }
        VerticalDivider(
            modifier = Modifier.height(dividerHeight),
            color = capsuleOutlineColor(),
        )
        EpisodeJumpSegment(
            onClick = onLastClick,
            enabled = segmentsEnabled,
            contentDescription = strings.last,
            testTag = lastTag,
            width = arrowWidth,
        ) {
            Icon(
                imageVector = Icons.Filled.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(capsuleHeight * 0.6f),
            )
        }
    }
}

@Composable
private fun EpisodeJumpSegment(
    onClick: () -> Unit,
    enabled: Boolean,
    contentDescription: String,
    testTag: String,
    width: Dp?,
    minWidth: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    val highlighted = enabled && (hovered || focused || pressed)
    val sizeModifier = if (width != null) {
        Modifier.width(width).fillMaxHeight().clipToBounds()
    } else {
        Modifier
            .widthIn(min = minWidth)
            .fillMaxHeight()
            .padding(horizontal = spacingXS)
    }
    Box(
        modifier = sizeModifier
            .background(
                if (highlighted) {
                    MaterialTheme.colorScheme.focusHighlight
                } else {
                    Color.Transparent
                },
            )
            .hoverable(interactionSource, enabled = enabled)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .testTag(testTag)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun EpisodeJumpPopupContent(
    episodes: List<EpisodeSummary>,
    selectedIndex: Int,
    currentNumber: Int,
    mode: EpisodeJumpMode,
    inputValue: TextFieldValue,
    onInputChange: (TextFieldValue) -> Unit,
    onSelectEpisode: (EpisodeSummary) -> Unit,
    onFirstClick: () -> Unit,
    onLastClick: () -> Unit,
    onEnterInput: () -> Unit,
    onSubmitInput: () -> Unit,
    onDismiss: () -> Unit,
    strings: EpisodeJumpStrings,
    visibleState: MutableTransitionState<Boolean>,
    capsuleSize: IntSize,
    capsuleHeight: Dp,
) {
    val density = LocalDensity.current
    val minCapsuleWidth = capsuleHeight * 2 + EpisodeJumpMiddleMinWidth + EpisodeJumpDividerWidth * 2
    val capsuleWidth = with(density) {
        if (capsuleSize.width > 0) capsuleSize.width.toDp() else minCapsuleWidth
    }
    val itemHeight = episodeJumpScaledItemHeight()
    val pickerHeight = itemHeight * EpisodeJumpVisibleCount
    val gap = spacingS
    val dismissLabel = appStringResource(AppStrings.a11y_episode_jump_dismiss)
    Box(
        modifier = Modifier
            .width(capsuleWidth + gap + EpisodeJumpPickerWidth)
            .height(pickerHeight),
    ) {
        Box(
            modifier = Modifier
                .width(capsuleWidth)
                .fillMaxHeight()
                .align(Alignment.CenterStart)
                .clickable(
                    role = Role.Button,
                    onClickLabel = dismissLabel,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .semantics { contentDescription = dismissLabel },
        )
        // 不透明胶囊副本盖住原胶囊：Desktop Popup 对全透明像素会把点击穿透到下层，
        // 展开后再点集号必须打在这块实心副本上才能进入输入。
        EpisodeJumpCapsuleRow(
            currentNumber = currentNumber,
            mode = mode,
            capsuleHeight = capsuleHeight,
            onFirstClick = onFirstClick,
            onLastClick = onLastClick,
            onMiddleClick = onEnterInput,
            strings = strings,
            segmentsEnabled = true,
            firstTag = EpisodeJumpTags.OverlayFirst,
            middleTag = EpisodeJumpTags.OverlayMiddle,
            lastTag = EpisodeJumpTags.OverlayLast,
            showInputField = mode == EpisodeJumpMode.Input,
            inputValue = inputValue,
            onInputChange = onInputChange,
            onSubmitInput = onSubmitInput,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(capsuleWidth),
        )
        AnimatedVisibility(
            visibleState = visibleState,
            modifier = Modifier.align(Alignment.CenterEnd),
            enter = fadeIn(tween(EpisodeJumpPopupEnterMillis, easing = FastOutSlowInEasing)) +
                scaleIn(
                    initialScale = 0.92f,
                    transformOrigin = TransformOrigin(0f, 0.5f),
                    animationSpec = tween(EpisodeJumpPopupEnterMillis, easing = FastOutSlowInEasing),
                ) +
                slideInHorizontally(
                    animationSpec = tween(EpisodeJumpPopupEnterMillis, easing = FastOutSlowInEasing),
                ) { -it / 5 },
            exit = fadeOut(tween(EpisodeJumpPopupExitMillis, easing = FastOutSlowInEasing)) +
                scaleOut(
                    targetScale = 0.92f,
                    transformOrigin = TransformOrigin(0f, 0.5f),
                    animationSpec = tween(EpisodeJumpPopupExitMillis, easing = FastOutSlowInEasing),
                ) +
                slideOutHorizontally(
                    animationSpec = tween(EpisodeJumpPopupExitMillis, easing = FastOutSlowInEasing),
                ) { -it / 5 },
        ) {
            Box(
                modifier = Modifier.size(width = EpisodeJumpPickerWidth, height = pickerHeight),
            ) {
                EpisodeJumpPicker(
                    episodes = episodes,
                    selectedIndex = selectedIndex,
                    onConfirmEpisode = onSelectEpisode,
                    strings = strings,
                    itemHeight = itemHeight,
                )
            }
        }
    }
}

@Composable
private fun EpisodeJumpPicker(
    episodes: List<EpisodeSummary>,
    selectedIndex: Int,
    onConfirmEpisode: (EpisodeSummary) -> Unit,
    strings: EpisodeJumpStrings,
    itemHeight: Dp = episodeJumpScaledItemHeight(),
) {
    val safeIndex = selectedIndex.coerceIn(0, episodes.lastIndex)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = safeIndex)
    val flingBehavior = rememberSnapFlingBehavior(listState)
    val shape = RoundedCornerShape(cornerRadiusL)

    val centeredIndex by remember {
        derivedStateOf {
            val first = listState.firstVisibleItemIndex
            val itemPx = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0
            val advance = if (itemPx > 0 && listState.firstVisibleItemScrollOffset > itemPx / 2) 1 else 0
            (first + advance).coerceIn(0, episodes.lastIndex)
        }
    }

    LaunchedEffect(safeIndex) {
        if (listState.isScrollInProgress) return@LaunchedEffect
        if (centeredIndex == safeIndex) return@LaunchedEffect
        listState.animateScrollToItem(safeIndex)
    }

    val edgePadding = itemHeight * (EpisodeJumpVisibleCount / 2)
    Surface(
        modifier = Modifier
            .size(width = EpisodeJumpPickerWidth, height = itemHeight * EpisodeJumpVisibleCount)
            .testTag(EpisodeJumpTags.Picker)
            .semantics { contentDescription = strings.picker },
        shape = shape,
        color = capsuleContainerColor(),
        shadowElevation = cardElevation,
        border = BorderStroke(1.dp, capsuleOutlineColor()),
    ) {
        Box {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .height(itemHeight)
                    .clip(RoundedCornerShape(cornerRadiusS))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = EpisodeJumpHighlightAlpha))
                    .testTag(EpisodeJumpTags.Highlight),
            )
            LazyColumn(
                state = listState,
                flingBehavior = flingBehavior,
                contentPadding = PaddingValues(vertical = edgePadding),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(episodes.size, key = { episodes[it].id.value }) { index ->
                    val episode = episodes[index]
                    val number = episodeJumpNumber(episode, index)
                    val title = episode.episodeTitle()
                    val isCentered = index == centeredIndex
                    val itemDescription = appStringResource(AppStrings.details_episode_jump_item, number, title)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(itemHeight)
                            .clickable(role = Role.Button) { onConfirmEpisode(episode) }
                            .padding(horizontal = spacingS)
                            .testTag(EpisodeJumpTags.item(number))
                            .semantics {
                                contentDescription = itemDescription
                                selected = index == selectedIndex
                            },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = title,
                            color = if (isCentered) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            style = if (isCentered) {
                                MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            } else {
                                MaterialTheme.typography.bodyMedium
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeJumpInputField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onSubmit: () -> Unit,
    textStyle: TextStyle,
    contentDescription: String,
    autoFocus: Boolean = false,
) {
    val focusRequester = remember { FocusRequester() }
    if (autoFocus) {
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }
    }
    BasicTextField(
        value = value,
        onValueChange = { incoming ->
            val filtered = filterEpisodeJumpInput(incoming.text)
            onValueChange(
                if (filtered == incoming.text) {
                    incoming
                } else {
                    incoming.copy(text = filtered, selection = TextRange(filtered.length))
                },
            )
        },
        singleLine = true,
        textStyle = textStyle,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .desktopTextInputShortcutGuard()
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp &&
                    (event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.DirectionCenter)
                ) {
                    onSubmit()
                    true
                } else {
                    false
                }
            }
            .testTag(EpisodeJumpTags.Input)
            .semantics { this.contentDescription = contentDescription },
    )
}

/**
 * 把选择器放到胶囊右侧，并让选择器垂直中心与胶囊垂直中心对齐。
 *
 * Popup 内容左侧含与胶囊同宽的不透明副本，因此锚点取胶囊左上，Y 再按内容高度相对胶囊居中。
 */
private class EpisodeJumpPopupPositionProvider : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = if (layoutDirection == LayoutDirection.Ltr) {
            anchorBounds.left
        } else {
            anchorBounds.right - popupContentSize.width
        }
        val y = anchorBounds.top + (anchorBounds.height - popupContentSize.height) / 2
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        return IntOffset(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
    }
}

internal object EpisodeJumpTags {
    const val First = "episode-jump-first"
    const val Middle = "episode-jump-middle"
    const val Last = "episode-jump-last"
    const val OverlayFirst = "episode-jump-overlay-first"
    const val OverlayMiddle = "episode-jump-overlay-middle"
    const val OverlayLast = "episode-jump-overlay-last"
    const val Picker = "episode-jump-picker"
    const val Highlight = "episode-jump-highlight"
    const val Input = "episode-jump-input"
    fun item(number: Int): String = "episode-jump-item-$number"
}

private val EpisodeJumpMiddleMinWidth = 28.dp
private val EpisodeJumpDividerWidth = 1.dp
internal val EpisodeJumpItemHeight = 36.dp
private val EpisodeJumpItemVerticalPadding = 12.dp
private val EpisodeJumpPickerWidth = 240.dp

@Composable
internal fun episodeJumpScaledItemHeight(): Dp {
    val density = LocalDensity.current
    val titleSmallLineHeight = MaterialTheme.typography.titleSmall.lineHeight
    val bodyMediumLineHeight = MaterialTheme.typography.bodyMedium.lineHeight
    val maxLineHeightDp = with(density) {
        maxOf(
            if (titleSmallLineHeight.isSp) titleSmallLineHeight.toDp() else 0.dp,
            if (bodyMediumLineHeight.isSp) bodyMediumLineHeight.toDp() else 0.dp,
        )
    }
    return maxOf(EpisodeJumpItemHeight, maxLineHeightDp + EpisodeJumpItemVerticalPadding)
}
private const val EpisodeJumpHighlightAlpha = 0.16f
private const val EpisodeJumpPopupEnterMillis = 220
private const val EpisodeJumpPopupExitMillis = 180

private data class EpisodeJumpStrings(
    val capsule: String,
    val first: String,
    val last: String,
    val picker: String,
    val input: String,
)

@Composable
private fun episodeJumpStrings(): EpisodeJumpStrings = EpisodeJumpStrings(
    capsule = appStringResource(AppStrings.details_episode_jump_capsule),
    first = appStringResource(AppStrings.details_episode_jump_first),
    last = appStringResource(AppStrings.details_episode_jump_last),
    picker = appStringResource(AppStrings.details_episode_jump_picker),
    input = appStringResource(AppStrings.details_episode_jump_input),
)

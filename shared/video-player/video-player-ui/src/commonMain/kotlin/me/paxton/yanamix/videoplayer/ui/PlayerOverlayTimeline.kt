package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

// 缓冲段透明度：需低于 slider 的 active track（已播放）、高于其 inactive track（未缓冲），
// 形成「已播放 > 已缓冲 > 未缓冲」三段递减的观感。
private const val BufferedTrackAlpha = 0.38f

// 进度条轨道几何：取自 M3 SliderTokens 的实测值（material3 1.11.0-alpha07，反编译静态初始化段读出）。
// 为什么必须在此定义而不是复用 M3：这三个量在 androidx.compose.material3.SliderKt 中全部是 private
// —— ThumbTrackGapSize 来自 SliderTokens.ActiveHandleLeadingSpace(6dp)，TrackInsideCornerSize 是
// 字面量 2dp，TrackHeight 来自 SliderTokens.InactiveTrackHeight(16dp)，外部无法取得。
// 而缓冲段必须与 thumb 让开同样的间隙才不会从空隙中穿过（这正是自绘 track 的原因，见 TimelineTrack）。
// 这些值由 TimelineBufferedTrackRenderTest 的像素断言守住：M3 规格变化导致不符时测试失败。
private val TimelineTrackHeight = 16.dp
private val TimelineThumbTrackGap = 6.dp
private val TimelineTrackInsideCorner = 2.dp
// thumb 尺寸同样取自 SliderTokens（HandleWidth=4dp / HandleHeight=44dp）。thumb 由本文件自绘
// （见 TimelineControl 的 thumb 插槽说明），故需要显式声明这两个量。
private val TimelineThumbWidth = 4.dp
private val TimelineThumbHeight = 44.dp
private val TimelineFocusRingPadding = 4.dp
private val TimelineFocusRingStrokeWidth = 2.dp
private val TimelineFocusThumbHaloPadding = 4.dp
private const val TimelineFocusRingAlpha = 0.92f
private const val TimelineFocusThumbHaloAlpha = 0.28f

internal const val PlayerTimelineTestTag = "player_timeline_slider"

// 进度条悬停预览卡：缩略图宽 160dp（16:9 下高约 90dp，够看清画面又不遮挡视频主体）。
// Lift 是元素底边与其下方参照物之间的间距：时间抬离轨道用一份，缩略图叠在时间之上再用一份。
// 取 10dp —— thumb 高 44dp、以轨道中线为基准向上伸出 22dp，故需大于 22dp 才不压住 thumb 顶端；
// 但悬停元素的 y 偏移基准是 Slider 容器顶边而非中线，容器顶边已在 thumb 顶端之上，10dp 即足够。
private val SeekPreviewCardWidth = 160.dp
private val SeekPreviewCardLift = 10.dp
private val SeekPreviewCornerRadius = 6.dp
private const val SeekPreviewAspectRatio = 16f / 9f
private const val SeekPreviewTimeBackgroundAlpha = 0.72f

// 缩略图取图的 debounce。依据：鼠标移动事件频率极高（实测 mpv 位置上报约 13ms 一次，
// 指针事件同量级），逐事件发请求会产生请求风暴——这是用户明确要求避免的。
// 只作用于**缩略图**：悬停时间提示是纯计算、立即更新，不经过这里。
// 取 120ms —— 低于人对「图跟手」的感知阈值，又足以让快速扫动途经的位置全部被取消。
private val SeekPreviewDebounce = 120.milliseconds

/**
 * 仅供测试使用的入口：离屏渲染进度条，验证缓冲段真实可见（见 desktopTest 的
 * TimelineBufferedTrackRenderTest）。产品代码不应调用。
 *
 * @param dragFraction 非 null 时模拟「正在拖动到该比例」，用于验证拖动期间的实时遮盖行为
 * （真实拖动依赖手势，离屏渲染无法产生）。
 */
@Composable
internal fun TimelineControlForTest(
    position: PlayerPosition,
    cachedRanges: List<CachedRange>?,
    contentColor: Color,
    dragFraction: Float? = null,
) {
    TimelineControl(
        positionProvider = { position },
        cachedRanges = cachedRanges,
        onSeek = {},
        contentColor = contentColor,
        overrideBoundaryFraction = dragFraction,
    )
}

@Composable
internal fun TimelineControl(
    positionProvider: () -> PlayerPosition,
    cachedRanges: List<CachedRange>?,
    onSeek: (Duration) -> Unit,
    contentColor: Color,
    overrideBoundaryFraction: Float? = null,
    // 悬停预览缩略图取图入口：给定悬停位置返回图片 URL，不可用时返回 null。
    // 用函数类型而非具体类型：video-player-ui 不依赖 shared:data，也不理解 ThumbnailSet / ImageTag。
    seekPreviewImageUrl: (suspend (Duration) -> String?)? = null,
    showSeekPreviewThumbnails: Boolean = false,
    onInteraction: () -> Unit = {},
) {
    PlayerPositionReadScope(positionProvider) { position ->
        val duration = position.duration
        val reportedPositionMillis = position.position.inWholeMilliseconds
        val durationMillis = duration?.inWholeMilliseconds ?: 0L

        // 已缓存区间归一化为 [0,1] 比例。数据来自后端上报的 PlayerBufferingState.cachedRanges
        // （BufferingChanged 事件），不是 PlayerPosition——位置事件不携带缓存信息。
        // 后端未上报（本地文件 / 该端无此指标）即不画，不臆造空列表——「没有缓存」与「不知道有没有
        // 缓存」是两回事（与缓冲速度同一「能力缺席即隐藏」口径）。
        val cachedFractions = remember(cachedRanges, durationMillis) {
            cachedRanges
                ?.takeIf { durationMillis > 0 }
                ?.mapNotNull { range ->
                    val start = range.start.inWholeMilliseconds.coerceIn(0L, durationMillis)
                    val end = range.end.inWholeMilliseconds.coerceIn(0L, durationMillis)
                    if (end > start) {
                        (start.toFloat() / durationMillis)..(end.toFloat() / durationMillis)
                    } else {
                        null
                    }
                }
        }

        // SliderState 的 valueRange 是构造期固定的，时长确定后需重建一次；用 key 让它随时长变化重建。
        val sliderState = remember(durationMillis) {
            SliderState(value = reportedPositionMillis.toFloat(), valueRange = 0f..durationMillis.coerceAtLeast(1L).toFloat())
        }
        // 遥控器方向键步进寻址预览位置：在播放器尚未回报新位置前保持预览值，使连续按左/右键按步长累加，
        // 一旦播放器回报新位置或焦点离开进度条即清空恢复跟随。
        var keyScrubPreviewMillis by remember(durationMillis) { mutableStateOf<Long?>(null) }
        var lastObservedPositionMillis by remember(durationMillis) { mutableStateOf(reportedPositionMillis) }
        if (reportedPositionMillis != lastObservedPositionMillis) {
            lastObservedPositionMillis = reportedPositionMillis
            keyScrubPreviewMillis = null
        }
        val positionMillis = keyScrubPreviewMillis ?: reportedPositionMillis
        // 拖拽期间进来的位置事件不得把滑块拉回（拖动手感），松手后恢复跟随。
        // 直接赋值而非在 LaunchedEffect 里赋值：LaunchedEffect 的 body 在 composition 之后才执行，
        // 会让 thumb 比同一帧算出的分界慢一帧——表现为竖线先动、间隙隔一帧才跟上。
        if (!sliderState.isDragging && sliderState.value != positionMillis.toFloat()) {
            sliderState.value = positionMillis.toFloat()
        }
        // 松手即发一次绝对精确 seek（mpv 会取消在途 seek 并跳到该点）。
        sliderState.onValueChangeFinished = {
            keyScrubPreviewMillis = null
            onSeek(sliderState.value.toLong().milliseconds)
        }

        // 已播放 / 未播放的分界。**必须与 thumb 取自同一个源**（sliderState.coercedValueAsFraction），
        // 否则两者相差一帧：竖线先动、间隙随后跟上。拖动期间该值即手指位置，因此拖动会实时遮盖
        // 缓存段；非拖动期间它等于上面刚同步进去的播放位置。
        val boundaryFraction = overrideBoundaryFraction ?: sliderState.coercedValueAsFraction

        // —— 悬停预览状态 ——
        // hoverFraction 非 null 即「指针正悬停在进度条上」。仅指针环境有意义：触摸端没有悬停态
        // （按下即拖动），下面的 onPointerEvent 也只在指针环境挂载。
        var hoverFraction by remember { mutableStateOf<Float?>(null) }
        var trackWidthPx by remember { mutableStateOf(0f) }
        var isFocused by remember { mutableStateOf(false) }
        var swallowedDirectionKey by remember { mutableStateOf<Key?>(null) }
        val inputProfile = LocalInputProfile.current
        val hoverEnabled = inputProfile == InputProfile.Pointer && durationMillis > 0
        // 时间提示立即跟随，不做任何 debounce：它只是一次纯计算，没有 IO。
        val hoverPosition = hoverFraction
            ?.takeIf { durationMillis > 0 }
            ?.let { fraction -> (durationMillis * fraction.toDouble()).toLong().milliseconds }

        val timelineLabel = appStringResource(AppStrings.a11y_player_timeline_label)
        val timelineState = appStringResource(
            AppStrings.a11y_player_timeline_state,
            position.position.formatClock(),
            duration?.formatClock() ?: "--:--",
        )

        Column {
            Box {
                Slider(
                    state = sliderState,
                    enabled = durationMillis > 0,
                    modifier = Modifier
                        .testTag(PlayerTimelineTestTag)
                        .semantics {
                            contentDescription = timelineLabel
                            stateDescription = timelineState
                        }
                        .onSizeChanged { trackWidthPx = it.width.toFloat() }
                        .onFocusChanged { focusState ->
                            isFocused = focusState.isFocused
                            if (focusState.isFocused) {
                                onInteraction()
                            } else {
                                keyScrubPreviewMillis = null
                            }
                        }
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyUp && event.key == swallowedDirectionKey) {
                                swallowedDirectionKey = null
                                return@onPreviewKeyEvent true
                            }
                            if (
                                event.type != KeyEventType.KeyDown ||
                                event.isAltPressed ||
                                event.isCtrlPressed ||
                                event.isMetaPressed ||
                                durationMillis <= 0L
                            ) {
                                return@onPreviewKeyEvent false
                            }
                            val delta = when (event.key) {
                                Key.DirectionLeft -> -PlayerKeySeekStep
                                Key.DirectionRight -> PlayerKeySeekStep
                                else -> null
                            } ?: return@onPreviewKeyEvent false

                            val currentPosition = (keyScrubPreviewMillis ?: sliderState.value.toLong()).milliseconds
                            val target = computeStepSeekTarget(
                                position = PlayerPosition(position = currentPosition, duration = duration),
                                delta = delta,
                            )
                            keyScrubPreviewMillis = target.inWholeMilliseconds
                            sliderState.value = target.inWholeMilliseconds.toFloat()
                            onInteraction()
                            onSeek(target)
                            swallowedDirectionKey = event.key
                            true
                        }
                        .then(
                            if (hoverEnabled) {
                                Modifier.timelineHoverTracking(
                                    thumbWidthPx = with(LocalDensity.current) { TimelineThumbWidth.toPx() },
                                    trackWidthPx = { trackWidthPx },
                                    onHoverFractionChange = { hoverFraction = it },
                                )
                            } else {
                                Modifier
                            },
                        ),
                    // thumb 交给 track 插槽内的 Canvas 一起画，这里给一个空 thumb。
                    //
                    // 为什么不能用 M3 的默认 thumb：它是 Slider 布局的一个子组件，落位经整数像素取整——
                    // 实测其重心恒为 299.5 / 300.5 / 301.5，delta 只会是 0 或 1。25 分钟的片长配约 1500px
                    // 宽的进度条时，播放 1 秒 thumb 才移动约 1px，取整后就是「每秒跳一格」；而同一时刻自绘
                    // 轨道的抗锯齿已在做亚像素过渡（同样条件下 +200ms 就有 36 个像素在变）。
                    // 把 thumb 画进 Canvas 后，它与轨道共用一套浮点坐标，亚像素精度一致。
                    //
                    // 仍保留 Slider 的 thumb 插槽（给一个不可见的占位）：thumb 的尺寸参与 Slider 的布局与
                    // 手势命中区域计算，直接传空会让可拖动区域塌陷。
                    thumb = { Spacer(Modifier.size(TimelineThumbWidth, TimelineThumbHeight)) },
                    track = {
                        TimelineTrack(
                            boundaryFraction = boundaryFraction,
                            cachedFractions = cachedFractions,
                            isFocused = isFocused,
                        )
                    },
                )
                if (hoverPosition != null) {
                    SeekPreviewHoverCard(
                        position = hoverPosition,
                        hoverFraction = hoverFraction ?: 0f,
                        trackWidthPx = trackWidthPx,
                        seekPreviewImageUrl = seekPreviewImageUrl.takeIf { showSeekPreviewThumbnails },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = positionMillis.milliseconds.formatClock(),
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor,
                )
                Text(
                    text = duration?.formatClock() ?: "--:--",
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor,
                )
            }
        }
    }
}

/**
 * 悬停跟踪：指针在进度条上移动即上报归一化位置，离开即上报 null。
 *
 * 不消费任何事件——Slider 的拖动手势、以及 overlay 根层「移动即唤醒控件」的监听都必须继续收到
 * 同一批指针事件，因此这里只读不吞。
 *
 * 为什么不用 `Modifier.onPointerEvent`：那是 desktop-only API，本文件在 commonMain。
 * `pointerInput` + `awaitPointerEventScope` 是同等能力的跨端写法（与 overlay 根层唤醒逻辑同一范式）。
 *
 * 按下期间继续跟随：用户按住拖动时预览卡应跟着走（与拖动 seek 的目标位置一致），
 * 因此 Move 与 Press 都更新，只在 Exit / 取消时清空。
 */
private fun Modifier.timelineHoverTracking(
    thumbWidthPx: Float,
    trackWidthPx: () -> Float,
    onHoverFractionChange: (Float?) -> Unit,
): Modifier = pointerInput(thumbWidthPx) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            when (event.type) {
                PointerEventType.Move,
                PointerEventType.Enter,
                PointerEventType.Press,
                -> {
                    val x = event.changes.lastOrNull()?.position?.x
                    val width = trackWidthPx()
                    if (x != null && width > 0f) {
                        onHoverFractionChange(trackFractionAtX(x, width, thumbWidthPx))
                    }
                }
                // 指针离开进度条：时间与缩略图一起隐藏。
                PointerEventType.Exit -> onHoverFractionChange(null)
                else -> Unit
            }
        }
    }
}

/**
 * 悬停预览卡：缩略图在上、时间在下，整体位于进度条**上方**，以指针横向位置为锚点。
 *
 * 三条布局约束，以及为什么两个元素**各自独立落位**而不是塞进一个 Column：
 *
 * 1. **贴边 clamp 必须按各自宽度算**。时间胶囊只有几十 dp，缩略图有 160dp。若把两者当成一个
 *    160dp 宽的整体去 clamp，时间就会在距轨道两端约半个卡片宽（80dp）处提前"卡住"不再跟随指针
 *    ——实测表现为 21:38 的片子在约 1:10 / 20:30 处时间停止移动（80dp / 轨道宽 × 总时长）。
 *    因此这里让时间按自身宽度 clamp，缩略图按自身宽度 clamp：时间能一路走到轨道最左最右，
 *    缩略图仍不出界。两者都用 [alignmentLineOffset] 式的自测宽逻辑（onSizeChanged）。
 *
 * 2. **必须真正位于进度条之上**。Column 是向下生长的，`TopStart` + 负 y 偏移只会把顶边抬起、
 *    内容仍压在轨道上。故改为按**底边**对齐：每个元素测得自身高度后再上移
 *    `自身高度 + 间距`，使其底边落在轨道上沿之上。
 *
 * 3. **时间立即显示、不等图，且图到达后时间不位移**。时间的纵向落位只与轨道有关、与图无关，
 *    因此缩略图异步出现时时间纹丝不动；缩略图叠在时间之上（再上移一个时间行的高度），
 *    表现为卡片向上生长。加载中 / 失败都不占位、不显示空白框。
 */
@Composable
private fun BoxScope.SeekPreviewHoverCard(
    position: Duration,
    hoverFraction: Float,
    trackWidthPx: Float,
    seekPreviewImageUrl: (suspend (Duration) -> String?)?,
) {
    val density = LocalDensity.current
    val thumbWidthPx = with(density) { TimelineThumbWidth.toPx() }
    val liftPx = with(density) { SeekPreviewCardLift.toPx() }

    // 指针在轨道上的实际像素位置（与 thumb 落位同一套映射）。
    val anchorPx = thumbWidthPx / 2f + hoverFraction * (trackWidthPx - thumbWidthPx)

    // 各元素自测尺寸：clamp 与上移量都依赖自身宽高，测到之后才能算。
    var timeSize by remember { mutableStateOf(IntSize.Zero) }
    var imageHeightPx by remember { mutableStateOf(0) }

    val imageUrl = rememberSeekPreviewImageUrl(position, seekPreviewImageUrl)

    // 缩略图：宽度固定，按自身宽度 clamp；上移到时间行之上。
    if (imageUrl != null) {
        val imageWidthPx = with(density) { SeekPreviewCardWidth.toPx() }
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset {
                    IntOffset(
                        x = centeredOffsetX(anchorPx, imageWidthPx, trackWidthPx).roundToInt(),
                        // 上移：自身高度 + 时间行高度 + 两段间距，使其落在时间之上、轨道之外。
                        y = -(imageHeightPx + timeSize.height + liftPx * 2f).roundToInt(),
                    )
                }
                .width(SeekPreviewCardWidth)
                .onSizeChanged { imageHeightPx = it.height },
        ) {
            AsyncMediaImage(
                url = imageUrl,
                contentDescription = appStringResource(AppStrings.player_seek_preview_frame),
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(SeekPreviewAspectRatio)
                    .clip(RoundedCornerShape(SeekPreviewCornerRadius)),
                // 预览帧是「该位置的画面」，加载中 / 失败都不占位、不显示空白框（按需求）。
                loadingContent = {},
                errorContent = {},
            )
        }
    }

    // 时间：按自身（较窄的）宽度 clamp，故可一路跟随指针到轨道最左 / 最右端。
    Text(
        text = position.formatClock(),
        style = MaterialTheme.typography.labelLarge,
        color = Color.White,
        modifier = Modifier
            .align(Alignment.TopStart)
            .offset {
                IntOffset(
                    x = centeredOffsetX(anchorPx, timeSize.width.toFloat(), trackWidthPx).roundToInt(),
                    // 上移自身高度 + 间距：底边落在轨道上沿之上，不与进度条重叠。
                    y = -(timeSize.height + liftPx).roundToInt(),
                )
            }
            .onSizeChanged { timeSize = it }
            .background(
                color = Color.Black.copy(alpha = SeekPreviewTimeBackgroundAlpha),
                shape = RoundedCornerShape(SeekPreviewCornerRadius),
            )
            .padding(horizontal = spacingS, vertical = spacingXS),
    )
}

/**
 * 按悬停位置异步取预览图 URL，并保证**只显示最新目标的结果**。
 *
 * 乱序与风暴的处理都落在这一个 [LaunchedEffect] 上：
 * - `key = position` 让位置一变就取消上一个协程，因此在途的旧请求不会再写回状态——
 *   这就是乱序保护（旧响应即便先到也已被取消，不存在覆盖新目标的可能）。
 * - 进入 body 先 `delay` 再取图，即 debounce：快速扫动时每个中间位置的协程都会在 delay 期间被
 *   下一次位置变更取消，只有指针停下（或明显放慢）的那个位置真正发出请求。
 * - 时间提示不经过本函数，故不受 debounce 影响。
 *
 * 保留上一张图直到新图 URL 就绪（`url` 不在位置变化时立刻清空），避免扫动过程中卡片反复闪空。
 */
@Composable
private fun rememberSeekPreviewImageUrl(
    position: Duration,
    seekPreviewImageUrl: (suspend (Duration) -> String?)?,
): String? {
    if (seekPreviewImageUrl == null) return null
    var url by remember(seekPreviewImageUrl) { mutableStateOf<String?>(null) }
    LaunchedEffect(position, seekPreviewImageUrl) {
        delay(SeekPreviewDebounce)
        // 同一采样帧会返回同一个 URL，图片层据此命中缓存、不重复下载。
        url = seekPreviewImageUrl(position)
    }
    return url
}

/**
 * 进度条轨道与 thumb：已播放 / 未播放已缓存 / 未播放三段，thumb 两侧留出与 M3 一致的间隙。
 *
 * 为什么完全自绘而不复用 [SliderDefaults.Track] 与默认 thumb，有两个各自独立的原因：
 *
 * 1. **间隙对齐**：M3 的 default track 在 thumb 两侧留 6dp 间隙并给内侧端点加 2dp 圆角，但这两个
 *    量在 SliderKt 中均为 private，外部无法对齐——把缓冲段叠加在 default track 之上时，缓冲段
 *    必然从 thumb 两侧的空隙中穿过。
 * 2. **亚像素精度**：M3 的默认 thumb 是 Slider 布局的子组件，落位经整数像素取整（实测其重心恒为
 *    299.5/300.5/301.5，delta 只有 0 或 1）。长片配窄进度条时，播放 1 秒 thumb 才移动约 1px，
 *    取整后表现为「每秒跳一格」。把 thumb 画进本 Canvas 后，它与轨道共用同一套浮点坐标，
 *    与轨道的抗锯齿亚像素过渡一致。
 *
 * 交互仍由 [Slider] + [SliderState] 负责，这里只画像素，不自造手势。
 *
 * 分段方式是一次区间差集而非逐段特判（见 [subtractGap]）：无论未来缓存是一段还是多段不连续区间，
 * 落在间隙内的部分统一被减掉，跨越间隙的段自然裂开。
 */
@Composable
private fun TimelineTrack(
    boundaryFraction: Float,
    cachedFractions: List<ClosedFloatingPointRange<Float>>?,
    isFocused: Boolean = false,
) {
    // 三段配色直接取自 M3 SliderColors，不自定义色值：这是「与 Material 3 保持一致」的落点，
    // 主题换色时三段一起跟随。已缓存段介于两者之间——用 active 色降透明度，从而在
    // active（实心）与 inactive（暗）之间形成「已播放 > 已缓存 > 未缓存」的递减层次。
    val sliderColors = SliderDefaults.colors()
    val activeColor = sliderColors.activeTrackColor
    val inactiveColor = sliderColors.inactiveTrackColor
    val cachedColor = activeColor.copy(alpha = BufferedTrackAlpha)
    val thumbColor = sliderColors.thumbColor

    Canvas(
        // 高度取 thumb 高（44dp）而非轨道高（16dp）：thumb 与轨道画在同一个 Canvas 里，
        // 画布必须容得下更高的那个，否则 thumb 会被裁切。轨道在其中垂直居中。
        modifier = Modifier
            .fillMaxWidth()
            .height(TimelineThumbHeight),
    ) {
        val trackHeight = TimelineTrackHeight.toPx()
        val trackTop = (size.height - trackHeight) / 2f
        val outerRadius = trackHeight / 2f
        val innerRadius = TimelineTrackInsideCorner.toPx()
        val thumbWidth = TimelineThumbWidth.toPx()
        // 分界的**像素**位置：与 thumb 同一套映射（内缩半个 thumb 宽），否则两者在轨道两端会分离。
        val boundary = boundaryFraction.coerceIn(0f, 1f)
        val boundaryPx = thumbWidth / 2f + boundary * (size.width - thumbWidth)
        // 间隙与分界均换算成归一化坐标供区间差集使用；间隙是固定物理尺寸（dp），不随时长缩放。
        val boundaryFractionPx = if (size.width > 0f) boundaryPx / size.width else 0f
        val gapHalf = if (size.width > 0f) TimelineThumbTrackGap.toPx() / size.width else 0f
        val gapStart = (boundaryFractionPx - gapHalf).coerceIn(0f, 1f)
        val gapEnd = (boundaryFractionPx + gapHalf).coerceIn(0f, 1f)

        fun drawSegments(segments: List<TrackSegment>, color: Color) {
            segments.forEach { segment ->
                val left = segment.start * size.width
                val right = segment.end * size.width
                // 极短段撑到 1px：缓存了却因不足 1px 而看不见，会造成「没缓存」的错觉。
                val width = maxOf(right - left, 1f)
                drawTrackSegment(
                    color = color,
                    left = left,
                    top = trackTop,
                    width = width,
                    height = trackHeight,
                    startRadius = if (segment.startIsInner) innerRadius else outerRadius,
                    endRadius = if (segment.endIsInner) innerRadius else outerRadius,
                )
            }
        }

        // 底层：整条未缓冲轨道，被上面两层逐段覆盖。
        drawSegments(
            listOf(TrackSegment(0f, 1f, startIsInner = false, endIsInner = false))
                .subtractGap(gapStart, gapEnd),
            inactiveColor,
        )
        // 中层：播放头右侧的缓存段。可有多段不连续（跳着看留下的缓存孤岛），
        // 每段各自被 thumb 间隙切割——这一步无需按段特判，见 subtractGap。
        if (cachedFractions != null) {
            drawSegments(
                cachedSegmentsAheadOfPlayhead(cachedFractions, boundaryFractionPx)
                    .subtractGap(gapStart, gapEnd),
                cachedColor,
            )
        }
        // 顶层：已播放段。
        if (boundaryFractionPx > 0f) {
            drawSegments(
                listOf(TrackSegment(0f, boundaryFractionPx, startIsInner = false, endIsInner = true))
                    .subtractGap(gapStart, gapEnd),
                activeColor,
            )
        }

        // thumb：与轨道同一套浮点坐标，落位不取整（这是「逐秒跳格」的修复点，见本函数 KDoc）。
        val thumbHeight = TimelineThumbHeight.toPx()
        val thumbRadius = thumbWidth / 2f
        if (isFocused) {
            val focusPad = TimelineFocusRingPadding.toPx()
            val strokeWidth = TimelineFocusRingStrokeWidth.toPx()
            val ringHeight = (trackHeight + focusPad * 2f).coerceAtMost(size.height - strokeWidth)
            val ringTop = (size.height - ringHeight) / 2f
            val ringRadius = ringHeight / 2f
            drawRoundRect(
                color = Color.White.copy(alpha = TimelineFocusRingAlpha),
                topLeft = Offset(strokeWidth / 2f, ringTop),
                size = Size((size.width - strokeWidth).coerceAtLeast(0f), ringHeight),
                cornerRadius = CornerRadius(ringRadius, ringRadius),
                style = Stroke(width = strokeWidth),
            )
            val haloPad = TimelineFocusThumbHaloPadding.toPx()
            val haloWidth = thumbWidth + haloPad * 2f
            val haloRadius = haloWidth / 2f
            drawRoundRect(
                color = Color.White.copy(alpha = TimelineFocusThumbHaloAlpha),
                topLeft = Offset(boundaryPx - haloRadius, (size.height - thumbHeight) / 2f),
                size = Size(haloWidth, thumbHeight),
                cornerRadius = CornerRadius(haloRadius, haloRadius),
            )
        }
        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(boundaryPx - thumbRadius, (size.height - thumbHeight) / 2f),
            size = Size(thumbWidth, thumbHeight),
            cornerRadius = CornerRadius(thumbRadius, thumbRadius),
        )
    }
}

/** 画一段轨道，左右端可分别使用不同圆角（外端全圆、内端小圆角，与 M3 default track 一致）。 */
private fun DrawScope.drawTrackSegment(
    color: Color,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    startRadius: Float,
    endRadius: Float,
) {
    val path = Path().apply {
        addRoundRect(
            RoundRect(
                rect = Rect(offset = Offset(left, top), size = Size(width, height)),
                topLeft = CornerRadius(startRadius, startRadius),
                bottomLeft = CornerRadius(startRadius, startRadius),
                topRight = CornerRadius(endRadius, endRadius),
                bottomRight = CornerRadius(endRadius, endRadius),
            ),
        )
    }
    drawPath(path, color)
}

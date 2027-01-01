package me.paxton.yanamix.feature.library

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.Image
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImageRequestMode
import me.paxton.yanamix.ui.foundation.image.ImageTransitionPolicy
import me.paxton.yanamix.ui.foundation.theme.HeroEdgeScrim
import me.paxton.yanamix.ui.foundation.theme.PlayerHudScrimColor
import me.paxton.yanamix.ui.foundation.theme.SceneThemeTransitionMillis
import me.paxton.yanamix.ui.foundation.theme.isNeutralPageForegroundLight
import me.paxton.yanamix.ui.foundation.theme.neutralPageForegroundColor
import me.paxton.yanamix.ui.foundation.theme.pageOverlayTextShadow
import me.paxton.yanamix.ui.foundation.theme.readableOnOverlayBackground
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.foundation.theme.spacingXXL
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/** 驱动协程待消费的翻页意图：圆点绝对跳转优先于按钮相对步进。 */
private sealed interface RecommendationPageNav {
    data class Jump(val index: Int) : RecommendationPageNav
    data class Step(val direction: Int) : RecommendationPageNav
}

// 一次按钮/吸附过渡的定义。direction：+1=去下一页（内容左移、入场自右），-1=去上一页。
private data class RecommendationTransition(
    val fromIndex: Int,
    val toIndex: Int,
    val direction: Int,
)

// 手指按下期间的实时拖动比例（有符号 [-1,1]；<0 向左拖=前往下一页）。
private data class RecommendationDragState(val fraction: Float)

// 推荐区空态占位（用户要求：推荐区恒存在）。仅当端点无数据且本地合成也为空（可见分区无可推荐 Movie/Series）
// 时出现：不造数据，渲染与推荐区同尺寸的占位卡 + 本地化文案。文案经 AppDisplayLanguage 分支（i18n）。
// 背景层仍做纵向 50% 视差，文案与页面内容同滚动层级。
@Composable
internal fun RecommendationEmptyPlaceholder(
    modifier: Modifier = Modifier,
    verticalParallaxScrollPx: () -> Float = { 0f },
    frostedPageBackgroundEnabled: Boolean = true,
) {
    val message = appStringResource(AppStrings.library_recommendations_empty)
    val gradientColor = MaterialTheme.colorScheme.background
    Box(modifier = modifier.clip(RectangleShape)) {
        // 仅背景淡出（毛玻璃模式）或实心渐变（纯色模式）；文案全不透明。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (frostedPageBackgroundEnabled) {
                        Modifier.recommendationHeroBottomFadeModifier()
                    } else {
                        Modifier
                    },
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = recommendationBackgroundParallaxTranslationY(verticalParallaxScrollPx())
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            RecommendationHeroEdgeGradient(
                gradientColor = gradientColor,
                frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = spacingL),
            )
        }
    }
}

@Composable
internal fun RecommendationPager(
    items: List<MediaItem>,
    onMediaClick: (MediaRef) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 进入组合时的起始页。LazyColumn 滚走会 dispose 本组件，滚回时用外层保存的页码恢复；
     * 进子页 / 切标签使整个 NavEntry 离开组合时，外层页码经 `rememberSaveable` 保存并在返回时恢复。
     * 两种情形都避免重置到第 0 页。仅用于首次 remember 初始化，挂载期间由内部 state 驱动。
     */
    initialIndex: Int = 0,
    /** 推荐 hero 已被列表滚过的像素（≥0）；背景层按 [RecommendationVerticalParallaxFactor] 错位。 */
    verticalParallaxScrollPx: () -> Float = { 0f },
    /** 与外观「毛玻璃页面背景」同步：影响 hero 底边淡出/实心渐变。 */
    frostedPageBackgroundEnabled: Boolean = true,
    onCurrentIndexChanged: (Int) -> Unit = {},
    /**
     * 视觉主导页变化（[recommendationDominantIndex]：过渡 progress≥0.5 切目标页，含拖动）。
     * 与动态主题取色同拍；整页毛玻璃背景图切换走此回调，勿用 [onCurrentIndexChanged]（仅最终提交页）。
     */
    onDominantIndexChanged: (Int) -> Unit = {},
    onCurrentPagePrimaryLoaded: ((Image) -> Unit)? = null,
    onCurrentVisibleResourcesReadyChanged: (Boolean) -> Unit = {},
) {
    val safeInitial = initialIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    var currentIndex by remember { mutableIntStateOf(safeInitial) }
    // 记录当前页 mediaId（随 currentIndex 稳定变化更新），供 items 按可见性过滤重组后重定位（ADR-0035）：
    // items 变化后不能再用旧 currentIndex 反查新列表（索引可能错位/越界），必须提前记住当前项标识。
    var currentMediaId by remember {
        mutableStateOf(items.getOrNull(safeInitial)?.ref?.mediaId?.value)
    }
    var pendingDelta by remember { mutableIntStateOf(0) }                              // 按钮请求累加的净翻页步数（§八 合并/排队）
    // Pointer 模式点击圆点：绝对页跳转目标；与 pendingDelta 互斥，优先消费。非相邻页单次过渡直达。
    var pendingJumpTo by remember { mutableStateOf<Int?>(null) }
    var dragState by remember { mutableStateOf<RecommendationDragState?>(null) }       // 手指按下期间的实时拖动
    var animTransition by remember { mutableStateOf<RecommendationTransition?>(null) } // 按钮/吸附/圆点跳转对应的过渡
    val animProgress = remember { Animatable(0f) }                                     // 唯一过渡进度（仅驱动/吸附协程触碰）
    var settleJob by remember { mutableStateOf<Job?>(null) }
    var pageWidthPx by remember { mutableStateOf(0f) }
    val inputMode = LocalInputMode.current

    // 预加载/可见性/取色的按索引状态（渲染路径回填；items 变化即随 remember(items) 重置）。
    val imageLoadIndexes = remember(items) { mutableStateListOf<Int>() }
    val primaryImageTerminalIndexes = remember(items) { mutableStateListOf<Int>() }
    val logoImageTerminalIndexes = remember(items) { mutableStateListOf<Int>() }
    val preloadTerminalSlots = remember(items) { mutableStateListOf<RecommendationPreloadSlot>() }
    // P-T8 动态主题取色：按页索引缓存已加载成功的 primary backdrop Image。取色对「视觉主导页」触发
    // （图片滑过推荐区一半即为主导页，含手动拖动）；非主导页仅缓存 Image，待其成为主导页时复用（不重复网络/解码）。
    val loadedPrimaryByIndex = remember(items) { mutableStateMapOf<Int, Image>() }

    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    var hasFocusWithin by remember { mutableStateOf(false) }
    val arrowAlpha by animateFloatAsState(
        targetValue = if (
            isHovered ||
            hasFocusWithin ||
            inputMode == InputMode.Touch ||
            inputMode == InputMode.Remote
        ) {
            1f
        } else {
            0f
        },
        label = "carouselArrowAlpha",
    )
    val coroutineScope = rememberCoroutineScope()

    fun shiftIndex(index: Int, delta: Int): Int = (index + delta).floorMod(items.size)

    // 当前渲染舞台：拖动优先于按钮/吸附动画；都没有则静止。items<=1 恒静止。
    val stage: RecommendationStage = run {
        val drag = dragState
        val anim = animTransition
        when {
            items.size <= 1 -> RecommendationStage.Rest(currentIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
            drag != null && drag.fraction != 0f && pageWidthPx > 0f -> RecommendationStage.Transition(
                fromIndex = currentIndex,
                toIndex = shiftIndex(currentIndex, if (drag.fraction < 0f) 1 else -1),
                direction = if (drag.fraction < 0f) 1 else -1,
                progress = abs(drag.fraction).coerceIn(0f, 1f),
            )
            anim != null -> RecommendationStage.Transition(
                fromIndex = anim.fromIndex,
                toIndex = anim.toIndex,
                direction = anim.direction,
                progress = animProgress.value.coerceIn(0f, 1f),
            )
            else -> RecommendationStage.Rest(currentIndex)
        }
    }
    val placements = recommendationStagePlacements(stage)
    // 视觉主导页（ADR-0031 §4.3 v1.10）：过渡进度过半即切到目标页，用于动态主题取色时机（含拖动跟手）。
    val dominantIndex = recommendationDominantIndex(stage)

    fun allowImageLoad(index: Int) {
        if (index in items.indices && index !in imageLoadIndexes) imageLoadIndexes += index
    }
    fun markPrimaryTerminal(index: Int) {
        if (index !in primaryImageTerminalIndexes) primaryImageTerminalIndexes += index
    }
    fun markLogoTerminal(index: Int) {
        if (index !in logoImageTerminalIndexes) logoImageTerminalIndexes += index
    }
    fun markPreloadTerminal(slot: RecommendationPreloadSlot) {
        if (slot !in preloadTerminalSlots) preloadTerminalSlots += slot
    }
    fun onPrimaryImageLoaded(index: Int, image: Image) {
        loadedPrimaryByIndex[index] = image
        // 取色跟随「视觉主导页」，覆盖「图片在成为主导页之后才加载完成」的时序（ADR-0031 §4.3 v1.10）。
        if (index == recommendationDominantIndex(stage)) onCurrentPagePrimaryLoaded?.invoke(image)
    }

    // 当前页始终允许加载（可见渲染路径的主加载起点）。
    LaunchedEffect(items, currentIndex) { allowImageLoad(currentIndex) }
    // 入场页（拖动/按钮目标页）一旦确定即允许加载，使其能立即渲染（未就绪则显示占位，§四）。仅按目标索引为 key，
    // 不随过渡进度每帧重启。
    val incomingIndex = (stage as? RecommendationStage.Transition)?.toIndex
    LaunchedEffect(incomingIndex) { incomingIndex?.let { allowImageLoad(it) } }

    // 取色时机（ADR-0031 §4.3 v1.10）：主导页变化时允许其加载并立即用已缓存 Image 取色，
    // 覆盖「先加载成功、后才成为主导页」的时序。
    // 同时上报主导页索引：整页毛玻璃背景与主题色切换同拍（过半即换，含拖动）。
    LaunchedEffect(dominantIndex) {
        allowImageLoad(dominantIndex)
        loadedPrimaryByIndex[dominantIndex]?.let { onCurrentPagePrimaryLoaded?.invoke(it) }
        onDominantIndexChanged(dominantIndex)
    }

    // 上报当前页索引给路由，并记录当前项 mediaId 供过滤重组重定位（仅按 currentIndex 为 key，理由见 ADR-0035）。
    LaunchedEffect(currentIndex) {
        currentMediaId = items.getOrNull(currentIndex)?.ref?.mediaId?.value
        onCurrentIndexChanged(currentIndex)
    }

    // items 按可见性过滤重组后（ADR-0035）重定位当前页并重置一切在途过渡（§八 列表刷新）：
    // 当前项仍在则跟随其新索引，否则回到第 0 页（经取色链路对新首页重新取色）。
    LaunchedEffect(items) {
        pendingDelta = 0
        dragState = null
        animTransition = null
        settleJob?.cancel()
        settleJob = null
        animProgress.snapTo(0f)
        val previousId = currentMediaId
        val newIndex = if (previousId != null) items.indexOfFirst { it.ref.mediaId.value == previousId } else -1
        val resolved = if (newIndex >= 0) newIndex else 0
        if (resolved != currentIndex) currentIndex = resolved
    }

    // 当前页资源就绪（bg+logo 均终态）→ 门控下游竖向 rail 预加载（务必保留此回调，否则 rail 预热不启动）。
    val currentVisibleResourcesReady = recommendationVisibleResourcesReady(
        primaryTerminal = currentIndex in primaryImageTerminalIndexes,
        logoTerminal = currentIndex in logoImageTerminalIndexes,
    )
    LaunchedEffect(currentIndex, currentVisibleResourcesReady) {
        onCurrentVisibleResourcesReadyChanged(currentVisibleResourcesReady)
    }

    // 手指按下时停掉在跑的按钮/吸附动画，让拖动接管（§八 加载中翻页 / 动画中再触发）。
    LaunchedEffect(Unit) {
        snapshotFlow { dragState != null }.distinctUntilChanged().collect { dragging ->
            if (dragging) {
                settleJob?.cancel()
                settleJob = null
                animProgress.stop() // 打断驱动协程的 animateTo；其 commit 有 animTransition 归属校验，不会误提交
            }
        }
    }

    // 唯一翻页驱动协程：串行消费圆点跳转 pendingJumpTo 或按钮 pendingDelta（仅当无拖动、无在途过渡时启动），
    // 保证「同一时刻至多一个过渡」，且最终停在最后一次用户意图对应的页（§八 合并/排队/最终态）。
    // 圆点跳转优先：非相邻页以最短环向方向一次过渡直达，避免连跳多步。
    LaunchedEffect(items) {
        while (isActive) {
            val work = snapshotFlow {
                when {
                    dragState != null || animTransition != null -> null
                    pendingJumpTo != null -> RecommendationPageNav.Jump(pendingJumpTo!!)
                    pendingDelta != 0 -> RecommendationPageNav.Step(pendingDelta.sign)
                    else -> null
                }
            }.first { it != null }
            if (items.size <= 1) {
                pendingDelta = 0
                pendingJumpTo = null
                continue
            }
            val from = currentIndex
            val to: Int
            val direction: Int
            when (val nav = work!!) {
                is RecommendationPageNav.Jump -> {
                    pendingJumpTo = null
                    val target = nav.index
                    if (target !in items.indices || target == from) continue
                    to = target
                    direction = recommendationShortestPageDirection(from, target, items.size)
                }
                is RecommendationPageNav.Step -> {
                    pendingDelta -= nav.direction
                    to = shiftIndex(from, nav.direction)
                    direction = nav.direction
                }
            }
            val myTransition = RecommendationTransition(fromIndex = from, toIndex = to, direction = direction)
            Snapshot.withMutableSnapshot { animTransition = myTransition }
            allowImageLoad(to)
            animProgress.snapTo(0f)
            try {
                animProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(RecommendationTransitionDurationMillis, easing = LinearEasing),
                )
            } catch (cancellation: CancellationException) {
                if (!isActive) throw cancellation
                // 被拖动/新圆点跳转打断：放弃本次过渡提交，交由后续意图接管。
            }
            Snapshot.withMutableSnapshot {
                if (animTransition == myTransition) {
                    currentIndex = to
                    animTransition = null
                }
            }
            if (animTransition == null && dragState == null) animProgress.snapTo(0f)
        }
    }

    // 松手吸附：从手指离开处把过渡补完（提交到相邻页）或回弹（回当前页），复用同一 animProgress（§八 归位）。
    fun settleFromDrag(fraction: Float) {
        dragState = null
        if (items.size <= 1 || pageWidthPx <= 0f || fraction == 0f) return
        val direction = if (fraction < 0f) 1 else -1
        val magnitude = abs(fraction).coerceIn(0f, 1f)
        val complete = magnitude >= RecommendationDragCommitFraction
        val from = currentIndex
        val to = shiftIndex(from, direction)
        val myTransition = RecommendationTransition(fromIndex = from, toIndex = to, direction = direction)
        animTransition = myTransition
        allowImageLoad(to)
        settleJob?.cancel()
        settleJob = coroutineScope.launch {
            animProgress.snapTo(magnitude)
            animProgress.animateTo(
                targetValue = if (complete) 1f else 0f,
                animationSpec = tween(
                    durationMillis = recommendationSettleDurationMillis(
                        magnitude = magnitude,
                        complete = complete,
                        fullDurationMillis = RecommendationTransitionDurationMillis,
                    ),
                    easing = LinearEasing,
                ),
            )
            Snapshot.withMutableSnapshot {
                if (animTransition == myTransition) {
                    if (complete) currentIndex = to
                    animTransition = null
                }
            }
            if (animTransition == null && dragState == null) animProgress.snapTo(0f)
            settleJob = null
        }
    }

    fun requestStep(delta: Int) {
        if (items.size > 1) pendingDelta += delta
    }

    /**
     * Pointer 模式点击圆点：最短环向一次过渡跳到目标页（复用两段速动画，非硬切）。
     * 必须先 stop 在途动画再入队 pendingJumpTo，避免异步 stop 把新开的 animateTo 立刻掐掉导致无动画。
     */
    fun requestJumpTo(target: Int) {
        if (items.size <= 1 || target !in items.indices) return
        settleJob?.cancel()
        settleJob = null
        coroutineScope.launch {
            val anim = animTransition
            if (anim != null && animProgress.value >= 0.5f) {
                currentIndex = anim.toIndex
            }
            Snapshot.withMutableSnapshot {
                animTransition = null
                dragState = null
                pendingDelta = 0
                // 先清空旧跳转，等 stop 完成后再写入目标，防止被旧 cancel 路径清掉。
                pendingJumpTo = null
            }
            try {
                animProgress.stop()
            } catch (_: CancellationException) {
                // stop 在部分状态下以取消形式结束，属预期。
            }
            if (animProgress.value != 0f) {
                animProgress.snapTo(0f)
            }
            if (target in items.indices && target != currentIndex) {
                pendingJumpTo = target
            }
        }
    }

    val currentMedia = items.getOrNull(currentIndex)

    Box(
        modifier = modifier
            .clip(RectangleShape)
            .hoverable(interactionSource)
            .onFocusChanged { hasFocusWithin = it.hasFocus }
            .onPreviewKeyEvent { event ->
                if (items.size <= 1 || event.type != KeyEventType.KeyDown) {
                    false
                } else {
                    when (event.key) {
                        Key.DirectionLeft -> {
                            requestStep(-1)
                            true
                        }
                        Key.DirectionRight -> {
                            requestStep(1)
                            true
                        }
                        else -> false
                    }
                }
            }
            .onSizeChanged { pageWidthPx = it.width.toFloat() }
            .pointerInput(items.size) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        // 交出在途按钮动画：进度过半先提交近页，避免松手视觉回跳（§八 动画中再触发）。
                        val anim = animTransition
                        if (anim != null && animProgress.value >= 0.5f) currentIndex = anim.toIndex
                        animTransition = null
                        dragState = RecommendationDragState(0f)
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        if (items.size > 1 && pageWidthPx > 0f) {
                            val base = dragState ?: RecommendationDragState(0f)
                            val next = (base.fraction + dragAmount / pageWidthPx).coerceIn(-1f, 1f)
                            dragState = RecommendationDragState(next)
                        }
                    },
                    onDragEnd = { settleFromDrag(dragState?.fraction ?: 0f) },
                    onDragCancel = { settleFromDrag(0f) },
                )
            },
    ) {
        // ── 背景层（单独滚动层级）：横向两段速 + 纵向页面视差 50% ─────────────────
        // 毛玻璃模式：底边 alpha 淡出溶入页底；纯色模式：实心渐变接到 background。信息前景不受影响。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RectangleShape)
                .then(
                    if (frostedPageBackgroundEnabled) {
                        Modifier.recommendationHeroBottomFadeModifier()
                    } else {
                        Modifier
                    },
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = recommendationBackgroundParallaxTranslationY(verticalParallaxScrollPx())
                    },
            ) {
                placements.forEach { placement ->
                    val media = items[placement.index]
                    key(media.ref, "bg") {
                        RecommendationStageBackgroundLayer(
                            media = media,
                            role = placement.role,
                            direction = placement.direction,
                            progress = placement.progress,
                            pageWidthPx = pageWidthPx,
                            loadImages = placement.index in imageLoadIndexes,
                            frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                            onPrimaryImageTerminal = { markPrimaryTerminal(placement.index) },
                            onPrimaryImageLoaded = if (onCurrentPagePrimaryLoaded != null) {
                                { image -> onPrimaryImageLoaded(placement.index, image) }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
            RecommendationHeroEdgeGradient(
                gradientColor = MaterialTheme.colorScheme.background,
                frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // ── 前景层（与下方 rails 同一滚动层级）：信息区 + 指示器 + 箭头 + 点击 ──
        // 无 bottomFade：Logo/信息行/简介/指示器全程清晰。
        if (currentMedia != null) {
            YanamixActionSurface(
                onClick = { onMediaClick(currentMedia.ref) },
                contentDescription = currentMedia.title,
                color = Color.Transparent,
                shape = RectangleShape,
                contentPadding = PaddingValues(0.dp),
                interactionSource = remember { NoHoverInteractionSource() },
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(Modifier.fillMaxSize()) {
                    placements.forEach { placement ->
                        val media = items[placement.index]
                        key(media.ref, "fg") {
                            RecommendationStageContentLayer(
                                media = media,
                                role = placement.role,
                                direction = placement.direction,
                                progress = placement.progress,
                                loadImages = placement.index in imageLoadIndexes,
                                onLogoImageTerminal = { markLogoTerminal(placement.index) },
                            )
                        }
                    }
                }
            }
        }

        // 背景优先离屏预热：按 [当前bg,当前logo,下页bg,下页logo,其余bg...,其余logo...] 顺序，跳过已渲染页，
        // 受并发窗口约束（§三）。可见页自身走渲染路径加载，不在此重复。
        RecommendationBackgroundFirstPreloader(
            items = items,
            currentIndex = currentIndex,
            renderedIndexes = placements.mapTo(mutableSetOf()) { it.index },
            terminalSlots = preloadTerminalSlots,
            onSlotTerminal = ::markPreloadTerminal,
        )

        // 翻页按钮在多页时始终挂载，确保键盘焦点与触控/遥控单点操作可达；透明度按悬停/焦点/输入模式缓动。
        if (items.size > 1) {
            CarouselArrowButton(
                direction = CarouselDirection.LEFT,
                onClick = { requestStep(-1) },
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .graphicsLayer { alpha = arrowAlpha },
            )
            CarouselArrowButton(
                direction = CarouselDirection.RIGHT,
                onClick = { requestStep(1) },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .graphicsLayer { alpha = arrowAlpha },
            )
        }

        // Dot indicators — 与信息区同属内容滚动层；全输入模式均支持单点跳页。
        if (items.size > 1) {
            PagerIndicator(
                total = items.size,
                current = currentIndex,
                onDotClick = { index -> requestJumpTo(index) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 4.dp)
                    .zIndex(2f),
            )
        }
    }
}

// ── 舞台背景层：横向两段速视差 + 揭示裁剪（§五）；纵向页面视差由外层 graphicsLayer 统一施加 ──
@Composable
private fun RecommendationStageBackgroundLayer(
    media: MediaItem,
    role: RecommendationStageRole,
    direction: Int,
    progress: Float,
    pageWidthPx: Float,
    loadImages: Boolean,
    frostedPageBackgroundEnabled: Boolean,
    onPrimaryImageTerminal: () -> Unit,
    onPrimaryImageLoaded: ((Image) -> Unit)? = null,
) {
    val bgTranslationX = recommendationImageTranslationPx(role, direction, progress, pageWidthPx)
    val revealBounds = if (role == RecommendationStageRole.Incoming) {
        recommendationIncomingRevealBounds(direction, progress)
    } else {
        RecommendationRevealBounds(leftFraction = 0f, rightFraction = 1f)
    }
    // 图片未就绪时占位底是否必须不透明。
    //
    // 只有**入场层**需要：它要盖住下层离场页，以及离场页视差左移在右侧露出的容器缝——这正是 §四
    // 「reveal(p) ≥ imageShift(p) ⇒ 无穿帮」不变量的前提（入场层透明会退回旧实现那种「上一页仍占大部分
    // + 右侧露缝 + 闪现铺满」）。静止页与离场层下方没有需要遮挡的东西。
    //
    // 故毛玻璃开启时，静止页与离场层改用透明占位：其下方就是导航壳铺满整窗的毛玻璃底，图片未就绪时
    // 直接透出，切库 / 切服务器不再闪一块纯色 surfaceVariant。毛玻璃关闭时页面自绘纯色 background，
    // 占位与之同色本就不突兀，保持原行为不变。
    val opaquePlaceholder =
        !frostedPageBackgroundEnabled || role == RecommendationStageRole.Incoming
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { translationX = bgTranslationX }
            .then(
                if (role == RecommendationStageRole.Incoming) {
                    Modifier.drawWithContent {
                        clipRect(
                            left = revealBounds.leftFraction * size.width,
                            top = 0f,
                            right = revealBounds.rightFraction * size.width,
                            bottom = size.height,
                        ) { this@drawWithContent.drawContent() }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        // 底边渐变不在此绘制：改由 hero 裁剪框上的 RecommendationHeroEdgeGradient 固定层承担，
        // 避免随纵向视差被裁出下沿。
        RecommendationPageBackground(
            media = media,
            loadImages = loadImages,
            opaquePlaceholder = opaquePlaceholder,
            onPrimaryImageTerminal = onPrimaryImageTerminal,
            onPrimaryImageLoaded = onPrimaryImageLoaded,
        )
    }
}

// ── 舞台内容层：左下三层错峰滑入/滑出（§六）；与下方 rails 同一列表滚动速度 ──
@Composable
private fun RecommendationStageContentLayer(
    media: MediaItem,
    role: RecommendationStageRole,
    direction: Int,
    progress: Float,
    loadImages: Boolean,
    onLogoImageTerminal: () -> Unit,
) {
    val contentTravelPx = with(LocalDensity.current) { RecommendationContentEnterTravel.toPx() }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val heroHeight = maxHeight
        val heroWidth = maxWidth
        // hero 底边在毛玻璃态会淡出溶入整页毛玻璃底（见 recommendationHeroBottomFadeModifier），
        // 而 logo / 信息行正落在该淡出带内，故明暗判定走「真实页面背景」而非主题 background（ADR-0050）。
        // logo 素材变体是「换一张图」，只能阶跃（且必须与预热侧同判据），故用原始布尔；
        // hero 前景文字色可缓动，走与顶部按钮同节奏的 neutralPageForegroundColor（ADR-0050 v1.3）。
        val useLightLogo = isNeutralPageForegroundLight()
        val onHeroColor = neutralPageForegroundColor()

        RecommendationPageContent(
            media = media,
            role = role,
            direction = direction,
            progress = progress,
            loadImages = loadImages,
            heroWidth = heroWidth,
            heroHeight = heroHeight,
            useLightLogo = useLightLogo,
            onHeroColor = onHeroColor,
            contentTravelPx = contentTravelPx,
            onLogoImageTerminal = onLogoImageTerminal,
            modifier = Modifier.align(Alignment.BottomStart),
        )
    }
}

/**
 * Hero 底边渐变：贴在裁剪框上，不随背景 50% 视差。
 * - 毛玻璃模式：末端透明，配合 bottomFade 溶入页底。
 * - 纯色模式：收到实心 [gradientColor]，与页面纯色底衔接（恢复毛玻璃前行为）。
 */
@Composable
private fun RecommendationHeroEdgeGradient(
    gradientColor: Color,
    frostedPageBackgroundEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    HeroEdgeScrim(
        gradientColor = gradientColor,
        frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
        modifier = modifier,
    )
}

/**
 * 仅施加于**背景层**（图 + 底边 scrim）：下半 alpha 淡出溶入整页毛玻璃。
 * 不得包在含 Logo/信息行/指示器的前景上——否则会冲淡推荐信息。
 * Offscreen + DstIn 纵向 mask。
 */
private fun Modifier.recommendationHeroBottomFadeModifier(): Modifier =
    this
        // 离屏 layer（整个内容面板）：显式 Offscreen，与上方 blur 层叠加。
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.White,
                        RecommendationHeroBottomFadeStart to Color.White,
                        1.0f to Color.Transparent,
                    ),
                ),
                blendMode = BlendMode.DstIn,
            )
        }

@Composable
private fun RecommendationPageBackground(
    media: MediaItem,
    loadImages: Boolean,
    /** 见 [RecommendationStageBackgroundLayer] 内的同名说明：仅入场层与纯色页需要不透明占位底。 */
    opaquePlaceholder: Boolean,
    onPrimaryImageTerminal: () -> Unit,
    onPrimaryImageLoaded: ((Image) -> Unit)?,
) {
    // 与整页毛玻璃 [recommendationPageBackdropUrl] 同源优先级；Primary 无 backdrop/thumb 时另走模糊+居中海报分支。
    // hero 全幅大图用 fullSizeUrl（原图），由 AsyncMediaImage fullSize=true 走 ORIGINAL 解码 + 绘制期高质量缩小。
    val backdropUrl = media.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.fullSizeUrl
    val thumbUrl = media.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.fullSizeUrl
    val primaryUrl = media.images.firstOrNull { it.kind == MediaImageKind.Primary }?.fullSizeUrl

    // 不透明占位底（[opaquePlaceholder] 为真时）：页背景铺不透明 surfaceVariant（与 AsyncMediaImage 内部
    // ImagePlaceholder 同色），亮色模式下即「浅色占位」。图片未加载 / 未允许加载 / 成功后 alpha 由 0 淡入
    // 期间，避免入场层半透明而透出下层旧页，并覆盖离场页视差左移在右侧露出的容器缝——使
    // 「reveal(p) ≥ imageShift(p) ⇒ 无穿帮」不变量在入场层图片未就绪时也成立（§四 无缝切换此前提原本依赖
    // 入场层不透明，旧实现未保证，故出现「上一页仍占大部分 + 右侧纯深色 + 闪现铺满」）。
    //
    // 为假时（毛玻璃态的静止页 / 离场层）整层不画底：外层不铺 surfaceVariant，内层图片的加载 / 错误占位
    // 也换成空槽——AsyncMediaImage 默认占位同样是不透明 surfaceVariant，只改外层会被它盖住，等于没改。
    // 底边渐变见 [RecommendationHeroEdgeGradient]（固定层，不随纵向视差位移）。
    val imageSlot: (@Composable () -> Unit)? = if (opaquePlaceholder) null else TransparentImageSlot
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (opaquePlaceholder) {
                    Modifier.background(MaterialTheme.colorScheme.surfaceVariant)
                } else {
                    Modifier
                },
            ),
    ) {
        if (loadImages && backdropUrl == null && thumbUrl == null && primaryUrl == null) {
            // 无任何背景图 URL：仍把 primary 标记为终态，避免可见资源就绪门控永远挂起（§二 安全降级 / §八）。
            LaunchedEffect(media.ref) { onPrimaryImageTerminal() }
        }
        when {
            !loadImages -> Unit
            backdropUrl != null -> RecommendationBackdropImage(
                // 有横版剧照：hero 本就不模糊，P1 与本页无关。实验期记录以免误读数据。
                url = backdropUrl,
                contentDescription = media.title,
                blurred = false,
                imageSlot = imageSlot,
                onPrimaryImageTerminal = onPrimaryImageTerminal,
                onPrimaryImageLoaded = onPrimaryImageLoaded,
            )
            thumbUrl != null -> RecommendationBackdropImage(
                url = thumbUrl,
                contentDescription = media.title,
                blurred = false,
                imageSlot = imageSlot,
                onPrimaryImageTerminal = onPrimaryImageTerminal,
                onPrimaryImageLoaded = onPrimaryImageLoaded,
            )
            primaryUrl != null -> {
                // 竖版海报兜底（无 Backdrop 也无 Thumbnail）：拉满 hero 作模糊铺底 + 清晰海报居中。
                //
                // 曾尝试「毛玻璃态下跳过这层模糊、直接透出整窗那层」以避开「一帧内两个整页级
                // RenderEffect 层共存」，**已回退**（ADR-0050 v1.5 → v1.6 Superseded）：它引入了 UI 缺陷，
                // 且真机实测收益不足以让那条路径进入帧预算（p50 47.55 → 16.31ms，仍 89% 掉帧），
                // 也完全不改善用户主诉的媒体库↔详情路径（那条路的动画期本就贴地板，停顿属缺陷 C）。
                // 不要重新引入该改动；如需重接这个方向，先读
                // docs/fix-reports/stage-8-page-transition-jank-ledger.md 的 P1 小节。
                RecommendationBackdropImage(
                    url = primaryUrl,
                    contentDescription = "",
                    blurred = true,
                    imageSlot = imageSlot,
                    onPrimaryImageTerminal = onPrimaryImageTerminal,
                    onPrimaryImageLoaded = onPrimaryImageLoaded,
                )
                AsyncMediaImage(
                    url = primaryUrl,
                    contentDescription = media.title,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxSize(0.4f),
                    contentScale = ContentScale.Fit,
                    placeholderLabel = null,
                    loadingContent = imageSlot,
                    errorContent = imageSlot,
                    transitionPolicy = ImageTransitionPolicy.PendingWhenVisible,
                    fullSize = true,
                )
            }
        }
    }
}

/**
 * 透明占位槽：交给 [AsyncMediaImage] 的 loading / error 内容，使其在图片未就绪时**什么都不画**。
 * 默认占位是不透明 `surfaceVariant`，在整窗毛玻璃态下会盖住毛玻璃底、切库时闪成一块纯色。
 */
private val TransparentImageSlot: @Composable () -> Unit = {}

@Composable
private fun RecommendationBackdropImage(
    url: String,
    contentDescription: String,
    blurred: Boolean,
    /** 非空时替换 [AsyncMediaImage] 的默认不透明占位；为 null 保留默认占位。 */
    imageSlot: (@Composable () -> Unit)?,
    onPrimaryImageTerminal: () -> Unit,
    onPrimaryImageLoaded: ((Image) -> Unit)?,
) {
    AsyncMediaImage(
        url = url,
        contentDescription = contentDescription,
        modifier = Modifier
            .fillMaxSize()
            // 离屏 layer #2（整个内容面板：hero 高度 = maxHeight）：BlurEffect。
            .then(if (blurred) Modifier.blur(RecommendationBackdropBlurDp.dp) else Modifier),
        contentScale = ContentScale.Crop,
        placeholderLabel = null,
        loadingContent = imageSlot,
        errorContent = imageSlot,
        transitionPolicy = ImageTransitionPolicy.PendingWhenVisible,
        fullSize = true,
        // 仅在真正成功或重试彻底失败时标终态；瞬时错误交由 FailedImageRegistry 重试，不提前放行门控（§三/§八）。
        onSuccess = onPrimaryImageTerminal,
        onTerminalError = onPrimaryImageTerminal,
        onImageLoaded = onPrimaryImageLoaded ?: {},
    )
}

@Composable
private fun RecommendationPageContent(
    media: MediaItem,
    role: RecommendationStageRole,
    direction: Int,
    progress: Float,
    loadImages: Boolean,
    heroWidth: Dp,
    heroHeight: Dp,
    useLightLogo: Boolean,
    onHeroColor: Color,
    contentTravelPx: Float,
    onLogoImageTerminal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val logoUrl = media.images.firstOrNull { it.kind == MediaImageKind.Logo }?.fullSizeUrl
    val lightLogoUrl = media.images.firstOrNull { it.kind == MediaImageKind.LogoLight }?.fullSizeUrl
    val resolvedLogoUrl = if (useLightLogo) (lightLogoUrl ?: logoUrl) else (logoUrl ?: lightLogoUrl)
    val logoBounds = recommendationLogoBounds(heroWidth = heroWidth, heroHeight = heroHeight)
    val metaText = recommendationMetaLine(media)
    // 简介恒占 3 行槽位：有文案时 ellipsis 截断，无文案时以空串 + minLines 保留等高空行，翻页不跳动。
    val overviewText = media.overview?.trim().orEmpty()

    Column(
        modifier = modifier
            .padding(start = spacingL, end = spacingL, top = spacingL, bottom = spacingXXL)
            .widthIn(max = heroWidth * 0.7f),
    ) {
        // 第 0 层：Logo/标题
        RecommendationContentRow(
            role = role,
            direction = direction,
            progress = progress,
            layerIndex = 0,
            contentTravelPx = contentTravelPx,
        ) {
            RecommendationLogoOrText(
                title = media.title,
                logoUrl = resolvedLogoUrl,
                loadImages = loadImages,
                onHeroColor = onHeroColor,
                logoMaxHeight = logoBounds.maxHeight,
                logoMaxWidth = logoBounds.maxWidth,
                onLogoImageTerminal = onLogoImageTerminal,
            )
        }

        // 第 1 层：信息行（评分 · 年份 · 类型 · 流派 · 分级；缺失字段不产生分隔符，见 recommendationMetaLine）
        if (metaText.isNotEmpty()) {
            RecommendationContentRow(
                role = role,
                direction = direction,
                progress = progress,
                layerIndex = 1,
                contentTravelPx = contentTravelPx,
            ) {
                Text(
                    text = metaText,
                    // 字号与阴影与详情页 hero 文本同口径（bodyMedium + pageOverlayTextShadow）：
                    // 两页的顶部大图文本本是同一类元素，此前媒体库用 bodySmall 且无 halo，压在明度不定的
                    // 封面上偏小偏糊。halo 色与 onHeroColor 共用同一明暗结论与缓动，不会互相抵消。
                    // 字重在 bodyMedium 的 Normal(400) 之上提到 SemiBold(600)：halo + 对比度校正只解决
                    // 「整体明暗」，笔画本身在高频花纹封面上仍会被背景细节切断，加粗是直接加厚笔画。
                    // MiSans 四个字重均有原生字形文件（见 Typography.kt），不会触发合成加粗变形。
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        shadow = pageOverlayTextShadow(),
                    ),
                    color = onHeroColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = spacingXS),
                )
            }
        }

        // 第 2 层：简介（固定 3 行：超出省略，缺失保留空行）
        RecommendationContentRow(
            role = role,
            direction = direction,
            progress = progress,
            layerIndex = 2,
            contentTravelPx = contentTravelPx,
        ) {
            Text(
                text = overviewText,
                // 同信息行：bodyMedium + 与详情页共享的 halo。lineHeight 16sp→20sp 使本行三行槽位
                // 由 48dp 增至 60dp，整个内容列在推荐区底部对齐、向上生长；推荐区高度下限 480dp
                // （LibraryRecommendationAbsoluteMinHeight）下内容列约 318dp，仍有余量，故不加高度守卫。
                // 字重取 Medium(500) 而非信息行的 SemiBold：这里是三行成段的正文，整段 600 会显糊成一块、
                // 反而更难扫读；只需比 Normal 厚一档即可在花纹封面上稳住笔画。字重不改变字号与行高，
                // 三行槽位高度不变。
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.Medium,
                    shadow = pageOverlayTextShadow(),
                ),
                color = onHeroColor.copy(alpha = 0.92f),
                minLines = RecommendationOverviewLines,
                maxLines = RecommendationOverviewLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacingXS),
            )
        }
    }
}

@Composable
private fun RecommendationContentRow(
    role: RecommendationStageRole,
    direction: Int,
    progress: Float,
    layerIndex: Int,
    contentTravelPx: Float,
    content: @Composable () -> Unit,
) {
    val translationXPx = recommendationContentTranslationPx(role, direction, progress, layerIndex, contentTravelPx)
    val contentAlpha = recommendationContentAlpha(role, progress, layerIndex)
    Box(
        modifier = Modifier.graphicsLayer {
            translationX = translationXPx
            alpha = contentAlpha
        },
    ) {
        content()
    }
}

@Composable
private fun RecommendationLogoOrText(
    title: String,
    logoUrl: String?,
    loadImages: Boolean,
    onHeroColor: Color,
    logoMaxHeight: Dp,
    logoMaxWidth: Dp,
    onLogoImageTerminal: () -> Unit,
) {
    if (logoUrl == null || !loadImages) {
        // 无 Logo 或尚未允许加载：显示标题文本。已允许加载但无 Logo → 标记 Logo 终态放行门控（§七 缺失保留文本）。
        RecommendationLogoText(title, onHeroColor)
        if (loadImages && logoUrl == null) {
            LaunchedEffect(title) { onLogoImageTerminal() }
        }
        return
    }
    // 稳定高度槽位 + sizeIn(max) 内容自适配：不 fillMaxSize，避免横条被撑满宽框后过大、居中显得不靠左。
    // Fit + BottomStart：在 maxW×maxH 内按原比例缩放，竖条贴高、横条贴宽（受 maxW 约束）、方形贴较短边；
    // 绘制原点左下，与信息列左对齐。文本→Logo 切换时高度槽稳定（§七）。
    Box(
        modifier = Modifier.height(logoMaxHeight),
        contentAlignment = Alignment.BottomStart,
    ) {
        AsyncMediaImage(
            url = logoUrl,
            contentDescription = title,
            modifier = Modifier.sizeIn(maxWidth = logoMaxWidth, maxHeight = logoMaxHeight),
            contentScale = ContentScale.Fit,
            alignment = Alignment.BottomStart,
            // 与离屏预热同键（fullSize=true→ORIGINAL）：预热命中后渲染直接出图、无额外淡入（§七）。
            fullSize = true,
            loadingContent = { RecommendationLogoText(title, onHeroColor) },
            errorContent = { RecommendationLogoText(title, onHeroColor) },
            onSuccess = onLogoImageTerminal,
            onTerminalError = onLogoImageTerminal,
        )
    }
}

@Composable
private fun RecommendationLogoText(title: String, color: Color) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = color,
        // 无 logo 素材时本文本就是推荐位的主标题，压在整张封面上。字重与详情页 DetailsLogoText
        // 同口径取 Bold（titleLarge 自带 Medium 不足以在花纹封面上立住），使两页的「标题回退」一致。
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun PagerIndicator(
    total: Int,
    current: Int,
    modifier: Modifier = Modifier,
    /** 非空时圆点可点跳页并启用悬浮选中动画（Pointer 模式）；Touch 传 null 避免误触。静止态尺寸/间距不变。 */
    onDotClick: ((Int) -> Unit)? = null,
) {
    // 指示器落在 hero 底部渐变到页面背景的区域，与该处文本共用同一明暗结论（ADR-0050）：
    // 需要白点时用白，否则黑点并略提高未选中对比。
    val isDarkChrome = isNeutralPageForegroundLight()
    val activeColor = if (isDarkChrome) Color.White else Color.Black
    val pillBackground = if (isDarkChrome) {
        PlayerHudScrimColor
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)
    }
    val pillBorder = if (isDarkChrome) {
        Color.White.copy(alpha = 0.28f)
    } else {
        MaterialTheme.colorScheme.outline
    }
    val inactiveAlpha = 0.68f
    Row(
        modifier = modifier
            .selectableGroup()
            .clip(CircleShape)
            .background(pillBackground)
            .border(width = 1.dp, color = pillBorder, shape = CircleShape)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until total) {
            PagerIndicatorDot(
                selected = i == current,
                activeColor = activeColor,
                inactiveAlpha = inactiveAlpha,
                contentDescription = appStringResource(AppStrings.library_carousel_go_to_page, i + 1),
                onClick = onDotClick?.let { handler -> { handler(i) } },
            )
        }
    }
}

/**
 * 单枚指示圆点。静止：选中 8dp / 未选中 6dp（与历史样式一致）。
 * Pointer（[onClick] 非空）悬浮：未选中抬升到接近选中尺寸与不透明度，选中略放大，带缓动。
 */
@Composable
private fun PagerIndicatorDot(
    selected: Boolean,
    activeColor: Color,
    inactiveAlpha: Float,
    contentDescription: String,
    onClick: (() -> Unit)?,
) {
    val interactive = onClick != null
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val highlight = interactive && (hovered || focused)

    // 视觉圆点保持 8/6dp，外层命中区 24dp 满足触控目标尺寸；悬停或聚焦用 scale 做选中感。
    val targetScale = when {
        selected && highlight -> 1.15f
        !selected && highlight -> 8f / 6f
        else -> 1f
    }
    val targetAlpha = when {
        selected -> 1f
        highlight -> 0.85f
        else -> inactiveAlpha
    }
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "pagerDotScale",
    )
    val alpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "pagerDotAlpha",
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(24.dp)
            .then(
                if (focused) {
                    Modifier.border(width = 2.dp, color = activeColor, shape = CircleShape)
                } else {
                    Modifier
                },
            )
            .semantics {
                this.contentDescription = contentDescription
                this.selected = selected
            }
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Tab,
                        onClickLabel = contentDescription,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Box(
            modifier = Modifier
                .size(if (selected) 8.dp else 6.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape)
                .background(activeColor.copy(alpha = alpha)),
        )
    }
}

private enum class CarouselDirection { LEFT, RIGHT }

@Composable
private fun CarouselArrowButton(
    direction: CarouselDirection,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val icon = when (direction) {
        CarouselDirection.LEFT -> Icons.Filled.ChevronLeft
        CarouselDirection.RIGHT -> Icons.Filled.ChevronRight
    }
    val contentDesc = when (direction) {
        CarouselDirection.LEFT -> appStringResource(AppStrings.library_carousel_previous_page)
        CarouselDirection.RIGHT -> appStringResource(AppStrings.library_carousel_next_page)
    }

    Box(
        modifier = modifier
            .padding(horizontal = spacingS)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.5f)),
    ) {
        YanamixIconButton(
            onClick = onClick,
            contentDescription = contentDesc,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
            )
        }
    }
}

private class NoHoverInteractionSource : MutableInteractionSource {
    override val interactions = kotlinx.coroutines.flow.MutableSharedFlow<androidx.compose.foundation.interaction.Interaction>()
    override suspend fun emit(interaction: androidx.compose.foundation.interaction.Interaction) {
        if (interaction is androidx.compose.foundation.interaction.HoverInteraction.Enter ||
            interaction is androidx.compose.foundation.interaction.HoverInteraction.Exit
        ) return
        interactions.emit(interaction)
    }
    override fun tryEmit(interaction: androidx.compose.foundation.interaction.Interaction): Boolean {
        if (interaction is androidx.compose.foundation.interaction.HoverInteraction.Enter ||
            interaction is androidx.compose.foundation.interaction.HoverInteraction.Exit
        ) return true
        return interactions.tryEmit(interaction)
    }
}

package me.paxton.yanamix.feature.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import coil3.Image
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManager
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManagerItem
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.SectionHeader
import me.paxton.yanamix.ui.foundation.component.ServerLogo
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.component.serverCardIconSource
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.YanamixCenteredPanel
import me.paxton.yanamix.ui.foundation.component.YanamixPanelHeader
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingXXL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding

@Composable
fun LibraryScreen(
    state: LibraryUiState,
    server: ServerProfile,
    categories: List<LibraryCategoryUi>,
    topStartInset: Dp = 0.dp,
    topAnchor: Dp = 0.dp,
    onRetry: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    onLibraryClick: (LibrarySummary) -> Unit,
    onCategoryVisibleChange: (LibraryId, Boolean) -> Unit,
    onCategoryReorder: (List<LibraryId>) -> Unit,
    onCategorySheetOpen: () -> Unit = {},
    onCategorySheetDismiss: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onCurrentIndexChanged: (Int) -> Unit = {},
    onCurrentPagePrimaryLoaded: ((Image) -> Unit)? = null,
) {
    var showCategorySheet by remember { mutableStateOf(false) }

    // 服务器标识悬浮定位：横向先避让左上角导航/返回按钮（topStartInset）再留边距；
    // 纵向竖屏（topAnchor > 0）对齐悬浮按钮顶部，横屏取 topInset + spacingS 避开标题栏。
    val topInset = contentPadding.calculateTopPadding()
    val badgeTopPadding = if (topAnchor > 0.dp) topAnchor else topInset + spacingS

    Box(modifier = Modifier.fillMaxSize()) {
        when (state) {
            is LibraryUiState.Loading -> LoadingState(message = "正在加载媒体库…")
            is LibraryUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
            is LibraryUiState.Empty -> EmptyState(message = "媒体库为空")
            is LibraryUiState.Content -> LibraryContent(
                latestItems = state.latestItems,
                watchHistoryItems = state.watchHistoryItems,
                sections = state.sections,
                onMediaClick = onMediaClick,
                onWatchHistoryClick = onWatchHistoryClick,
                onLibraryClick = onLibraryClick,
                contentPadding = contentPadding,
                onCurrentIndexChanged = onCurrentIndexChanged,
                onCurrentPagePrimaryLoaded = onCurrentPagePrimaryLoaded,
            )
        }

        // 胶囊悬浮在内容区左上角，点击打开分类管理弹窗。
        // Content 与 Empty 两态都展示：即使用户隐藏了全部分类使页面落到 Empty，
        // 仍能通过胶囊重新打开管理器勾选恢复分类（避免无出口的死角）。
        if (state is LibraryUiState.Content || state is LibraryUiState.Empty) {
            ServerBadge(
                server = server,
                onClick = {
                    onCategorySheetOpen()
                    showCategorySheet = true
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = topStartInset + spacingS, top = badgeTopPadding)
                    .zIndex(1f),
            )
        }
    }

    if (showCategorySheet) {
        LibraryCategorySheet(
            categories = categories,
            onVisibleChange = onCategoryVisibleChange,
            onReorder = onCategoryReorder,
            onDismiss = {
                showCategorySheet = false
                // ADR-0035：退出弹窗触发一次性应用（有净变化才持久化 + 本地重组页面）。
                onCategorySheetDismiss()
            },
        )
    }
}

@Composable
private fun LibraryContent(
    latestItems: List<MediaItem>,
    watchHistoryItems: List<MediaItem>,
    sections: List<LibrarySection>,
    onMediaClick: (MediaRef) -> Unit,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    onLibraryClick: (LibrarySummary) -> Unit,
    contentPadding: PaddingValues,
    onCurrentIndexChanged: (Int) -> Unit,
    onCurrentPagePrimaryLoaded: ((Image) -> Unit)?,
) {
    val layoutDirection = LocalLayoutDirection.current
    // 推荐轮播为全幅 hero：横向铺满非侧边栏区域、纵向顶到应用边框。其余内容（标题、
    // 分区）仍保留来自 scaffold 的左右安全内边距，避免贴边或落入侧边栏圆角缺口。
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val bottomInset = contentPadding.calculateBottomPadding()

    // BoxWithConstraints outside LazyColumn to get the real viewport height
    // (inside a lazy item, maxHeight is unbounded).
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // Pager occupies 45% of the available content-area height.
        val pagerHeight = maxHeight * 0.45f

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            // 顶部不留内边距，让 hero 直达应用边框上边界；底部沿用 scaffold 安全区。
            contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
            verticalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            if (latestItems.isNotEmpty()) {
                item {
                    RecommendationPager(
                        items = latestItems,
                        onMediaClick = onMediaClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(pagerHeight),
                        onCurrentIndexChanged = onCurrentIndexChanged,
                        onCurrentPagePrimaryLoaded = onCurrentPagePrimaryLoaded,
                    )
                }
            }

        item {
            Text(
                text = "媒体库",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(
                    start = startInset + spacingL,
                    end = endInset + spacingL,
                    top = 12.dp,
                    bottom = 12.dp,
                ),
            )
        }

        if (sections.isNotEmpty()) {
            item {
                CategoryRail(
                    sections = sections,
                    onLibraryClick = onLibraryClick,
                    contentPadding = PaddingValues(
                        start = startInset + spacingL,
                        end = endInset + spacingL,
                    ),
                )
            }
        }

        // 继续观看：整块（标题 + 横向 rail）包一个 keyed item 并施加 Modifier.animateItem()（ADR-0035）。
        // 退出分类管理弹窗、偏好净变化时，状态持有方一次性本地重组 watchHistoryItems；当隐藏某库使继续观看
        // 由「有内容」变为「空」（或反之），LazyColumn 据稳定 key 识别本项的增删，animateItem 驱动整块淡入淡出，
        // 而非硬切。header+row 合并进同一 keyed item，确保二者作为整体一起过渡、不被拆散。
        if (watchHistoryItems.isNotEmpty()) {
            item(key = "watch-history") {
                Column(modifier = Modifier.animateItem()) {
                    SectionHeader(
                        title = watchHistorySectionTitle(),
                        modifier = Modifier.padding(
                            start = startInset + spacingL,
                            top = 8.dp,
                            end = endInset + spacingL,
                        ),
                    )
                    Spacer(modifier = Modifier.height(spacingS))
                    WatchHistoryRow(
                        items = watchHistoryItems,
                        onWatchHistoryClick = onWatchHistoryClick,
                        contentPadding = PaddingValues(
                            start = startInset + spacingL,
                            end = endInset + spacingL,
                        ),
                    )
                }
            }
        }

        // 各媒体库分区：以 library.id 为 key、整块（标题 + 横向 rail）包一个 keyed item，
        // 施加 Modifier.animateItem() —— 退出分类管理弹窗、偏好发生净变化时（ADR-0035），状态持有方
        // 一次性本地重组 sections（过滤 + 排序），LazyColumn 据 key 识别项的增删与位移，animateItem
        // 驱动一次连续的重排 / 淡入淡出过渡（而非硬切）。header+row 合并进同一 keyed item，确保二者作为
        // 整体一起位移，不会在重排中被拆散。
        items(
            count = sections.size,
            key = { sections[it].library.id.value },
        ) { index ->
            val section = sections[index]
            Column(modifier = Modifier.animateItem()) {
                SectionHeader(
                    title = section.library.name,
                    modifier = Modifier.padding(
                        start = startInset + spacingL,
                        top = 8.dp,
                        end = endInset + spacingL,
                    ),
                )
                Spacer(modifier = Modifier.height(spacingS))
                MediaRow(
                    items = section.items,
                    onMediaClick = onMediaClick,
                    contentPadding = PaddingValues(
                        start = startInset + spacingL,
                        end = endInset + spacingL,
                    ),
                )
            }
        }
    }
    }
}

@Composable
private fun ServerBadge(
    server: ServerProfile,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val iconSource = serverCardIconSource(server)
    val strings = libraryCategoryEntryStrings()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // 胶囊背景采用 surfaceContainerHigh（较页面背景 surface 更高一档色调抬升），
        // 与页面背景形成区分（用户显式要求「胶囊背景色应当与页面背景色不同」）。
        modifier = modifier
            .widthIn(max = 280.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(
                onClick = onClick,
                onClickLabel = strings.openManager,
            )
            .padding(horizontal = spacingM, vertical = spacingS),
    ) {
        if (iconSource != null) {
            ServerLogo(
                icon = iconSource,
                modifier = Modifier.size(32.dp),
            )
            Spacer(modifier = Modifier.width(spacingS))
        }
        Text(
            text = server.name,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 媒体库分类管理弹窗（ADR-0034）：屏幕中部固定尺寸面板，列出本服务器全部分类，
 * 复选框控制显隐、长按拖动 / 上下移动按钮调整顺序，改动经回调即时上报由状态持有方持久化。
 *
 * 采用居中固定面板而非底部 sheet：底部 sheet 的下拉关闭手势会与列表内的长按拖拽排序
 * 争抢手势，导致拖拽抖动 / 中断，故此类含自身手势的面板改用 [YanamixCenteredPanel] 承载。
 */
@Composable
private fun LibraryCategorySheet(
    categories: List<LibraryCategoryUi>,
    onVisibleChange: (LibraryId, Boolean) -> Unit,
    onReorder: (List<LibraryId>) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = libraryCategoryEntryStrings()
    YanamixCenteredPanel(onDismissRequest = onDismiss, maxWidth = 360.dp) {
        YanamixPanelHeader(
            title = strings.managerTitle,
            onClose = onDismiss,
            closeContentDescription = strings.close,
        )
        if (categories.isEmpty()) {
            Text(
                text = strings.emptyCategories,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    start = spacingL,
                    end = spacingL,
                    top = spacingL,
                    bottom = spacingL,
                ),
            )
        } else {
            LibraryCategoryManager(
                items = categories.map {
                    LibraryCategoryManagerItem(library = it.library, visible = it.visible)
                },
                onVisibilityChanged = onVisibleChange,
                onOrderChanged = onReorder,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(
                    start = spacingL,
                    end = spacingL,
                    top = spacingS,
                    bottom = spacingL,
                ),
            )
        }
    }
}

private data class LibraryCategoryEntryStrings(
    val openManager: String,
    val managerTitle: String,
    val emptyCategories: String,
    val close: String,
)

@Composable
private fun libraryCategoryEntryStrings(): LibraryCategoryEntryStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> LibraryCategoryEntryStrings(
            openManager = "管理媒体库分类",
            managerTitle = "媒体库管理",
            emptyCategories = "暂无可管理的分类",
            close = "关闭",
        )
        else -> LibraryCategoryEntryStrings(
            openManager = "Manage library categories",
            managerTitle = "Manage libraries",
            emptyCategories = "No categories to manage",
            close = "Close",
        )
    }


// 推荐区吸附 / 翻页滑动动画时长（毫秒）。原 180ms 偏快，用户要求「减缓一点滑动动画速度」，
// 上调至 260ms；纯 UI 呈现参数、非功能限制（与 ImageTransitionSpec 同属「UI 呈现参数」定性）。
private const val RecommendationSettleDurationMillis: Int = 260

@Composable
private fun RecommendationPager(
    items: List<MediaItem>,
    onMediaClick: (MediaRef) -> Unit,
    modifier: Modifier = Modifier,
    onCurrentIndexChanged: (Int) -> Unit = {},
    onCurrentPagePrimaryLoaded: ((Image) -> Unit)? = null,
) {
    var currentIndex by remember { mutableIntStateOf(0) }
    // 记录当前页 mediaId（随 currentIndex 稳定变化更新），供 items 按可见性过滤重组后重定位（ADR-0035）：
    // items 变化后不能再用旧 currentIndex 反查新列表（索引可能错位/越界），必须提前记住当前项标识。
    var currentMediaId by remember { mutableStateOf<String?>(null) }
    var dragOffsetPx by remember { mutableStateOf(0f) }
    var pageWidthPx by remember { mutableStateOf(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    val imageLoadIndexes = remember(items) { mutableStateListOf<Int>() }
    val primaryImageAttemptedIndexes = remember(items) { mutableStateListOf<Int>() }
    val density = LocalDensity.current
    val dragThresholdPx = with(density) { 60.dp.toPx() }
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val coroutineScope = rememberCoroutineScope()

    // P-T8 动态主题取色：按页索引缓存已加载成功的 primary backdrop Image。取色对「视觉主导页」触发
    // （图片滑过推荐区一半即为主导页，含手动拖动）；非主导页仅缓存 Image，待其成为主导页时复用（不重复发起网络/解码）。
    val loadedPrimaryByIndex = remember(items) { mutableStateMapOf<Int, Image>() }

    // 循环翻页：到首页再往前回到末页、到末页再往后回到首页。
    fun previousIndex(index: Int): Int = (index - 1 + items.size) % items.size
    fun nextIndex(index: Int): Int = (index + 1) % items.size
    fun shiftIndex(index: Int, delta: Int): Int = (index + delta).floorMod(items.size)

    // 视觉主导页索引（ADR-0031 §4.3 v1.10）：拖拽 / 吸附时某相邻页在推荐区可见宽度过半即成为主导页；
    // 取色时机跟随它——图片滑过推荐区一半即换色（含手动拖动），而非等松手吸附稳定。
    val colorIndex = shiftIndex(
        currentIndex,
        recommendationPagerDominantIndexDelta(dragOffsetPx = dragOffsetPx, pageWidthPx = pageWidthPx),
    )

    fun allowImageLoad(index: Int) {
        if (index !in imageLoadIndexes) {
            imageLoadIndexes += index
        }
    }

    fun onPrimaryImageLoaded(index: Int, image: Image) {
        loadedPrimaryByIndex[index] = image
        // 取色跟随「视觉主导页」（图片滑过推荐区一半即换色，含手动拖动）——ADR-0031 §4.3 v1.10。
        // 用实时快照（dragOffsetPx/pageWidthPx/currentIndex）判定，覆盖「图片在成为主导页之后才加载完成」的时序。
        val dominantIndex = shiftIndex(
            currentIndex,
            recommendationPagerDominantIndexDelta(dragOffsetPx = dragOffsetPx, pageWidthPx = pageWidthPx),
        )
        if (index == dominantIndex) {
            onCurrentPagePrimaryLoaded?.invoke(image)
        }
    }

    // 当前页始终允许加载，作为逐页预加载链的起点。
    LaunchedEffect(items, currentIndex) {
        allowImageLoad(currentIndex)
    }

    // 取色时机（ADR-0031 §4.3 v1.10）：主导页变化（拖拽/吸附越过半屏、或翻页 currentIndex 变化）时，
    // 允许主导页加载并立即用已缓存 Image 取色，覆盖「先加载成功、后才成为主导页」的时序——无需等待新一轮 onSuccess。
    LaunchedEffect(items, colorIndex) {
        allowImageLoad(colorIndex)
        loadedPrimaryByIndex[colorIndex]?.let { image ->
            onCurrentPagePrimaryLoaded?.invoke(image)
        }
    }

    // 上报当前页索引给路由（路由侧当前仅记录，取色由子树回调驱动），同步记录当前项 mediaId 供过滤重组重定位。
    // 仅按 currentIndex 为 key（不含 items）：items 因可见性过滤重组时本 effect 不重启，currentMediaId 保留
    // 过滤前的当前项标识，供下方重定位 effect 读取；待重定位改动 currentIndex 后本 effect 才重启，用新 items
    // + 新 currentIndex 刷新为新当前项标识。若含 items 为 key，会在重定位前用旧 currentIndex 反查新列表覆盖
    // currentMediaId（索引错位），破坏重定位依据。
    LaunchedEffect(currentIndex) {
        currentMediaId = items.getOrNull(currentIndex)?.ref?.mediaId?.value
        onCurrentIndexChanged(currentIndex)
    }

    // items 按可见性过滤重组后（ADR-0035：退出分类管理弹窗、当前推荐项所属库被隐藏）重定位当前页：
    // 若当前项仍在新列表中，跟随其新索引（不换色、不打断）；若被过滤掉，回到第 0 页——
    // 这会经上面的取色链路重新对新首页取色（重新触发封面取色），符合锁定设计。
    LaunchedEffect(items) {
        val previousId = currentMediaId
        val newIndex = if (previousId != null) {
            items.indexOfFirst { it.ref.mediaId.value == previousId }
        } else {
            -1
        }
        val resolved = if (newIndex >= 0) newIndex else 0
        if (resolved != currentIndex) {
            currentIndex = resolved
            dragOffsetPx = 0f
        }
    }

    fun onPagePrimaryImageAttempted(index: Int) {
        if (index !in primaryImageAttemptedIndexes) {
            primaryImageAttemptedIndexes += index
        }
        // 主视觉图加载尝试结束（成功或失败）后逐页推进预加载链，失败不阻塞后续页预加载。
        recommendationNextImageLoadIndex(
            loadedIndex = index,
            currentIndex = currentIndex,
            itemCount = items.size,
        )?.let(::allowImageLoad)
    }

    fun stopSettling() {
        settleJob?.cancel()
        settleJob = null
    }

    fun settleTo(targetOffsetPx: Float) {
        if (items.size <= 1) {
            dragOffsetPx = 0f
            return
        }
        stopSettling()
        if (pageWidthPx <= 0f) {
            dragOffsetPx = 0f
            return
        }
        settleJob = coroutineScope.launch {
            animate(
                initialValue = dragOffsetPx,
                targetValue = targetOffsetPx,
                animationSpec = tween(RecommendationSettleDurationMillis),
            ) { value, _ ->
                dragOffsetPx = value
            }
            when {
                targetOffsetPx < 0f -> currentIndex = nextIndex(currentIndex)
                targetOffsetPx > 0f -> currentIndex = previousIndex(currentIndex)
            }
            dragOffsetPx = 0f
            settleJob = null
        }
    }

    fun settleDrag() {
        val targetOffsetPx = recommendationPagerSettleTargetOffset(
            dragOffsetPx = dragOffsetPx,
            dragThresholdPx = dragThresholdPx,
            pageWidthPx = pageWidthPx,
        )
        settleTo(targetOffsetPx)
    }

    fun goPrev() {
        settleTo(pageWidthPx)
    }
    fun goNext() {
        settleTo(-pageWidthPx)
    }

    Box(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.85f))
            .hoverable(interactionSource)
            .onSizeChanged { pageWidthPx = it.width.toFloat() }
            .pointerInput(items.size) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        stopSettling()
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        if (items.size > 1) {
                            val step = recommendationPagerStepDrag(
                                dragOffsetPx = dragOffsetPx,
                                dragAmountPx = dragAmount,
                                pageWidthPx = pageWidthPx,
                            )
                            if (step.indexDelta != 0) {
                                currentIndex = shiftIndex(currentIndex, step.indexDelta)
                            }
                            dragOffsetPx = step.dragOffsetPx
                        }
                    },
                    onDragEnd = {
                        settleDrag()
                    },
                    onDragCancel = {
                        settleTo(0f)
                    },
                )
            },
    ) {
        val pageOffsets = recommendationPagerPageOffsets(
            dragOffsetPx = dragOffsetPx,
            pageWidthPx = pageWidthPx,
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RectangleShape),
        ) {
            // P-T8 动态主题取色修复：三层页槽按 media.ref 显式 key，翻页时强制 remount。
            // 不加 key 时 Compose 把翻页当「同节点 media 参数更新」——旳确 remember(url)/LaunchedEffect(url)
            // 的 key 会随 url 变化，但页槽在预加载链下新页图已在内存缓存、走 AsyncMediaImage 内存命中分支，
            // 该分支的 LaunchedEffect(url){ onImageLoaded(cached.image) } 在 positional 复用语义下未按预期
            // 以新 url 重启，导致新页不回调取色、不换色（仅首次未命中加载的 onSuccess 直接触发，故首张生效）。
            // key(media.ref) 让「换页=换节点」，内存命中分支同步直接渲染（Image+asPainter），remount 无加载闪烁。
            pageOffsets.previousOffsetPx?.let { offsetPx ->
                val index = previousIndex(currentIndex)
                val media = items[index]
                key(media.ref) {
                    RecommendationPageLayer(
                        media = media,
                        offsetPx = offsetPx,
                        loadImages = index in imageLoadIndexes,
                        onPrimaryImageAttempted = { onPagePrimaryImageAttempted(index) },
                        onPrimaryImageLoaded = if (onCurrentPagePrimaryLoaded != null) {
                            { image -> onPrimaryImageLoaded(index, image) }
                        } else null,
                        onClick = { onMediaClick(media.ref) },
                    )
                }
            }
            pageOffsets.nextOffsetPx?.let { offsetPx ->
                val index = nextIndex(currentIndex)
                val media = items[index]
                key(media.ref) {
                    RecommendationPageLayer(
                        media = media,
                        offsetPx = offsetPx,
                        loadImages = index in imageLoadIndexes,
                        onPrimaryImageAttempted = { onPagePrimaryImageAttempted(index) },
                        onPrimaryImageLoaded = if (onCurrentPagePrimaryLoaded != null) {
                            { image -> onPrimaryImageLoaded(index, image) }
                        } else null,
                        onClick = { onMediaClick(media.ref) },
                    )
                }
            }
            val index = currentIndex
            val media = items[currentIndex]
            key(media.ref) {
                RecommendationPageLayer(
                    media = media,
                    offsetPx = pageOffsets.currentOffsetPx,
                    loadImages = index in imageLoadIndexes,
                    onPrimaryImageAttempted = { onPagePrimaryImageAttempted(index) },
                    onPrimaryImageLoaded = if (onCurrentPagePrimaryLoaded != null) {
                        { image -> onPrimaryImageLoaded(index, image) }
                    } else null,
                    onClick = { onMediaClick(media.ref) },
                )
            }
        }

        RecommendationImagePreloadLayers(
            items = items,
            loadIndexes = imageLoadIndexes,
            attemptedIndexes = primaryImageAttemptedIndexes,
            currentIndex = currentIndex,
            onPrimaryImageAttempted = ::onPagePrimaryImageAttempted,
        )

        // 翻页按钮仅在悬停推荐区域时显示；循环翻页下两个方向始终可用。
        AnimatedVisibility(
            visible = items.size > 1 && isHovered,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            CarouselArrowButton(
                direction = CarouselDirection.LEFT,
                onClick = { goPrev() },
            )
        }

        AnimatedVisibility(
            visible = items.size > 1 && isHovered,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            CarouselArrowButton(
                direction = CarouselDirection.RIGHT,
                onClick = { goNext() },
            )
        }

        // Dot indicators — always visible when more than one item
        if (items.size > 1) {
            PagerIndicator(
                total = items.size,
                current = currentIndex,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp),
            )
        }
    }
}

@Composable
private fun RecommendationImagePreloadLayers(
    items: List<MediaItem>,
    loadIndexes: List<Int>,
    attemptedIndexes: List<Int>,
    currentIndex: Int,
    onPrimaryImageAttempted: (Int) -> Unit,
) {
    val preloadIndex = loadIndexes.firstOrNull { index ->
        index != currentIndex && index !in attemptedIndexes
    } ?: return

    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(0f),
    ) {
        RecommendationPageImagePreloader(
            media = items[preloadIndex],
            onPrimaryImageAttempted = { onPrimaryImageAttempted(preloadIndex) },
        )
    }
}

@Composable
private fun RecommendationPageImagePreloader(
    media: MediaItem,
    onPrimaryImageAttempted: () -> Unit,
) {
    val primaryVisualUrl = media.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.url
        ?: media.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
        ?: media.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
    val logoUrl = media.images.firstOrNull { it.kind == MediaImageKind.Logo }?.url
    val lightLogoUrl = media.images.firstOrNull { it.kind == MediaImageKind.LogoLight }?.url

    if (primaryVisualUrl != null) {
        AsyncMediaImage(
            url = primaryVisualUrl,
            contentDescription = "",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            placeholderLabel = null,
            onSuccess = onPrimaryImageAttempted,
            onError = onPrimaryImageAttempted,
        )
    } else {
        LaunchedEffect(media.ref) {
            onPrimaryImageAttempted()
        }
    }

    val resolvedLogoUrl = logoUrl ?: lightLogoUrl
    if (resolvedLogoUrl != null) {
        AsyncMediaImage(
            url = resolvedLogoUrl,
            contentDescription = "",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            placeholderLabel = null,
        )
    }
}

@Composable
private fun RecommendationPageLayer(
    media: MediaItem,
    offsetPx: Float,
    loadImages: Boolean,
    onPrimaryImageAttempted: () -> Unit,
    onPrimaryImageLoaded: ((Image) -> Unit)? = null,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .offset { IntOffset(offsetPx.roundToInt(), 0) },
    ) {
        RecommendationPage(
            media = media,
            loadImages = loadImages,
            onPrimaryImageAttempted = onPrimaryImageAttempted,
            onPrimaryImageLoaded = onPrimaryImageLoaded,
            onClick = onClick,
        )
    }
}

internal data class RecommendationPagerPageOffsets(
    val currentOffsetPx: Float,
    val previousOffsetPx: Float?,
    val nextOffsetPx: Float?,
)

internal data class RecommendationPagerDragStep(
    val indexDelta: Int,
    val dragOffsetPx: Float,
)

internal fun recommendationPagerPageOffsets(
    dragOffsetPx: Float,
    pageWidthPx: Float,
): RecommendationPagerPageOffsets {
    if (pageWidthPx <= 0f) {
        return RecommendationPagerPageOffsets(
            currentOffsetPx = 0f,
            previousOffsetPx = null,
            nextOffsetPx = null,
        )
    }

    return RecommendationPagerPageOffsets(
        currentOffsetPx = dragOffsetPx,
        previousOffsetPx = if (dragOffsetPx > 0f) dragOffsetPx - pageWidthPx else null,
        nextOffsetPx = if (dragOffsetPx < 0f) dragOffsetPx + pageWidthPx else null,
    )
}

internal fun recommendationPagerStepDrag(
    dragOffsetPx: Float,
    dragAmountPx: Float,
    pageWidthPx: Float,
): RecommendationPagerDragStep {
    if (pageWidthPx <= 0f) {
        return RecommendationPagerDragStep(
            indexDelta = 0,
            dragOffsetPx = 0f,
        )
    }

    var indexDelta = 0
    var nextOffsetPx = dragOffsetPx + dragAmountPx
    while (nextOffsetPx <= -pageWidthPx) {
        indexDelta += 1
        nextOffsetPx += pageWidthPx
    }
    while (nextOffsetPx >= pageWidthPx) {
        indexDelta -= 1
        nextOffsetPx -= pageWidthPx
    }
    return RecommendationPagerDragStep(
        indexDelta = indexDelta,
        dragOffsetPx = nextOffsetPx,
    )
}

internal fun recommendationPagerSettleTargetOffset(
    dragOffsetPx: Float,
    dragThresholdPx: Float,
    pageWidthPx: Float,
): Float {
    if (pageWidthPx <= 0f) {
        return 0f
    }
    return when {
        dragOffsetPx < -dragThresholdPx -> -pageWidthPx
        dragOffsetPx > dragThresholdPx -> pageWidthPx
        else -> 0f
    }
}

/**
 * 推荐区「视觉主导页」相对当前页的索引偏移（ADR-0031 §4.3 v1.10）。
 *
 * 拖拽 / 吸附过程中，当相邻页在推荐区的可见宽度超过一半（`|dragOffsetPx| >= pageWidthPx / 2`）时，
 * 该相邻页即视觉主导页。返回：`+1`=下一页主导（向左滑过半），`-1`=上一页主导（向右滑过半），`0`=当前页仍主导。
 *
 * 用于动态主题取色时机：图片滑过推荐区一半即换色（含手动拖动跟手），取代旧「松手吸附稳定后才换色」。
 * 越过半屏才离散切一次（而非跟手连续插值），色板本身再由 `animateColorSchemeAsState` 缓动——
 * 既满足「滑过一半即换色」诉求，又避免整页色调随手指连续抖动。`pageWidthPx <= 0`（未测量）返回 `0`。
 */
internal fun recommendationPagerDominantIndexDelta(
    dragOffsetPx: Float,
    pageWidthPx: Float,
): Int {
    if (pageWidthPx <= 0f) {
        return 0
    }
    val halfPageWidthPx = pageWidthPx / 2f
    return when {
        dragOffsetPx <= -halfPageWidthPx -> 1
        dragOffsetPx >= halfPageWidthPx -> -1
        else -> 0
    }
}

internal fun recommendationNextImageLoadIndex(
    loadedIndex: Int,
    currentIndex: Int,
    itemCount: Int,
): Int? {
    if (itemCount <= 1) return null
    val lastIndex = (currentIndex + itemCount - 1).floorMod(itemCount)
    if (loadedIndex == lastIndex) return null
    return (loadedIndex + 1).floorMod(itemCount)
}

private fun Int.floorMod(modulus: Int): Int = ((this % modulus) + modulus) % modulus

@Composable
private fun RecommendationPage(
    media: MediaItem,
    loadImages: Boolean,
    onPrimaryImageAttempted: () -> Unit,
    onPrimaryImageLoaded: ((Image) -> Unit)? = null,
    onClick: () -> Unit,
) {
    val backdropUrl = media.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.url
    val thumbUrl = media.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
    val primaryUrl = media.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
    val logoUrl = media.images.firstOrNull { it.kind == MediaImageKind.Logo }?.url
    val lightLogoUrl = media.images.firstOrNull { it.kind == MediaImageKind.LogoLight }?.url

    YanamixActionSurface(
        onClick = onClick,
        contentDescription = media.title,
        color = Color.Transparent,
        shape = RectangleShape,
        contentPadding = PaddingValues(0.dp),
        interactionSource = remember { NoHoverInteractionSource() },
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
        ) {
            val heroHeight = maxHeight
            val heroWidth = maxWidth
            if (loadImages && backdropUrl == null && thumbUrl == null && primaryUrl == null) {
                LaunchedEffect(media.ref) {
                    onPrimaryImageAttempted()
                }
            }
            when {
                !loadImages -> Unit
                backdropUrl != null -> {
                    AsyncMediaImage(
                        url = backdropUrl,
                        contentDescription = media.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        placeholderLabel = null,
                        onSuccess = onPrimaryImageAttempted,
                        onError = onPrimaryImageAttempted,
                        onImageLoaded = onPrimaryImageLoaded ?: {},
                    )
                }
                thumbUrl != null -> {
                    AsyncMediaImage(
                        url = thumbUrl,
                        contentDescription = media.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        placeholderLabel = null,
                        onSuccess = onPrimaryImageAttempted,
                        onError = onPrimaryImageAttempted,
                        onImageLoaded = onPrimaryImageLoaded ?: {},
                    )
                }
                primaryUrl != null -> {
                    AsyncMediaImage(
                        url = primaryUrl,
                        contentDescription = "",
                        modifier = Modifier
                            .fillMaxSize()
                            .blur(32.dp),
                        contentScale = ContentScale.Crop,
                        placeholderLabel = null,
                        onSuccess = onPrimaryImageAttempted,
                        onError = onPrimaryImageAttempted,
                        onImageLoaded = onPrimaryImageLoaded ?: {},
                    )
                    AsyncMediaImage(
                        url = primaryUrl,
                        contentDescription = media.title,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxSize(0.4f),
                        contentScale = ContentScale.Fit,
                        placeholderLabel = null,
                    )
                }
            }

            val gradientColor = MaterialTheme.colorScheme.background
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val brush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, gradientColor),
                            startY = size.height * 0.5f,
                        )
                        onDrawBehind { drawRect(brush) }
                    },
            )

            val useLightLogo = gradientColor.luminance() < 0.5f
            val resolvedLogoUrl = if (useLightLogo) (lightLogoUrl ?: logoUrl) else (logoUrl ?: lightLogoUrl)
            // 推荐区文本浮于「渐隐至页面背景」的渐变之上，其可读前景色随背景明暗切换：
            // 背景偏暗（深色模式）用白字、背景偏亮（浅色模式）用黑字，与上方 useLightLogo 同一判据。
            val onHeroColor = if (useLightLogo) Color.White else Color.Black
            val logoMaxHeight = heroHeight * 0.22f
            val logoMaxWidth = heroWidth * 0.62f

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = spacingL, end = spacingL, top = spacingL, bottom = spacingXXL)
                    .widthIn(max = heroWidth * 0.7f),
            ) {
                if (resolvedLogoUrl != null && loadImages) {
                    AsyncMediaImage(
                        url = resolvedLogoUrl,
                        contentDescription = media.title,
                        modifier = Modifier
                            .heightIn(min = 40.dp, max = logoMaxHeight)
                            .widthIn(max = logoMaxWidth),
                        contentScale = ContentScale.Fit,
                        loadingContent = { RecommendationLogoText(media.title, onHeroColor) },
                        errorContent = { RecommendationLogoText(media.title, onHeroColor) },
                    )
                } else {
                    RecommendationLogoText(media.title, onHeroColor)
                }

                val metaParts = buildList {
                    val lang = AppLanguageSettings.lockedDisplayLanguage
                    media.communityRating?.let { add("★ ${formatRating(it)}") }
                    media.productionYear?.let { add(it.toString()) }
                    if (media.type != MediaType.Unknown) add(media.type.toDisplayLabel(lang))
                    media.genres.firstOrNull()?.let { add(it) }
                    media.contentRating?.let { add(it) }
                }
                Text(
                    text = metaParts.joinToString("  ·  "),
                    style = MaterialTheme.typography.bodySmall,
                    color = onHeroColor.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = spacingXS),
                )

                media.overview?.takeIf { it.isNotBlank() }?.let { overview ->
                    Text(
                        text = overview,
                        style = MaterialTheme.typography.bodySmall,
                        color = onHeroColor.copy(alpha = 0.7f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = spacingXS),
                    )
                }
            }
        }
    }
}

@Composable
private fun RecommendationLogoText(title: String, color: Color) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun PagerIndicator(
    total: Int,
    current: Int,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until total) {
            Box(
                modifier = Modifier
                    .size(if (i == current) 8.dp else 6.dp)
                    .clip(CircleShape)
                    .background(
                        if (i == current) Color.White
                        else Color.White.copy(alpha = 0.4f),
                    ),
            )
        }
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
        CarouselDirection.LEFT -> "上一页"
        CarouselDirection.RIGHT -> "下一页"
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

@Composable
private fun WatchHistoryRow(
    items: List<MediaItem>,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    contentPadding: PaddingValues,
) {
    val railState = rememberLazyListState()
    val loadState = rememberRailImageLoadState(
        items = items,
        state = railState,
        keyOf = { it.ref.mediaId.value },
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        YanamixMediaRail(
            state = railState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(spacingM),
        ) {
            items(items.size, key = { items[it].ref.mediaId.value }) { index ->
                val media = items[index]
                val imageLoadKey = media.ref.mediaId.value
                val display = media.toWatchHistoryCardDisplay()
                val navigation = media.toWatchHistoryNavigation()
                YanamixHighlightableCard(
                    onClick = { onWatchHistoryClick(navigation.detailsRef, navigation.playbackTargetRef) },
                    contentDescription = display.title,
                    color = MaterialTheme.colorScheme.surface,
                    contentPadding = PaddingValues(cardHighlightPadding),
                    // 行内单卡过渡（ADR-0035）：按可见性重组使继续观看增删单条时，LazyRow 据 key 识别，
                    // animateItem 驱动该卡淡入淡出 + 相邻卡位移，而非整行硬跳。
                    modifier = Modifier.animateItem(),
                ) {
                    WatchHistoryLandscapeCard(
                        media = media,
                        display = display,
                        loadImage = imageLoadKey in loadState.imageLoadKeys,
                        onImageSuccess = { loadState.markAttempted(index) },
                        onImageError = { loadState.markAttempted(index) },
                    )
                }
            }
        }
        RailImagePreloadLayers(
            itemCount = items.size,
            visibleIndexes = loadState.visibleIndexes,
            attemptedIndexes = loadState.attemptedIndexes,
            preloadImageUrl = { idx -> watchHistoryImageUrl(items[idx]) },
            onPreloadAttempted = loadState.markAttempted,
        )
    }
}

@Composable
private fun WatchHistoryLandscapeCard(
    media: MediaItem,
    display: WatchHistoryCardDisplay,
    loadImage: Boolean = true,
    onImageSuccess: () -> Unit = {},
    onImageError: () -> Unit = {},
) {
    val isHighlighted = LocalCardHighlighted.current
    val imageScale by animateFloatAsState(
        targetValue = if (isHighlighted) 1.06f else 1f,
        animationSpec = spring(),
        label = "watchHistoryImageScale",
    )
    val imageUrl = watchHistoryImageUrl(media)

    Column(
        modifier = Modifier.width(200.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(112.dp)
                .graphicsLayer(scaleX = imageScale, scaleY = imageScale)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (imageUrl != null) {
                AsyncMediaImage(
                    url = imageUrl,
                    contentDescription = display.title,
                    modifier = Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop,
                    loadImage = loadImage,
                    onSuccess = onImageSuccess,
                    onError = onImageError,
                )
            } else if (loadImage) {
                LaunchedEffect(imageUrl) {
                    onImageSuccess()
                }
            }
            display.remainingLabel?.let { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = spacingXS, bottom = spacingXS + 3.dp)
                        .background(
                            color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.86f),
                            shape = RoundedCornerShape(cornerRadiusM),
                        )
                        .padding(horizontal = spacingXS, vertical = 1.dp),
                )
            }
            display.progressFraction?.let { fraction ->
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth(fraction)
                        .height(3.dp)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
        Text(
            text = display.title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacingXS).fillMaxWidth(),
        )
        display.subtitle?.let { subtitle ->
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun MediaRow(
    items: List<MediaItem>,
    onMediaClick: (MediaRef) -> Unit,
    contentPadding: PaddingValues,
) {
    if (items.isEmpty()) {
        Text(
            text = "此媒体库中没有内容",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(contentPadding).padding(vertical = 8.dp),
        )
        return
    }

    val railState = rememberLazyListState()
    val loadState = rememberRailImageLoadState(
        items = items,
        state = railState,
        keyOf = { it.ref.mediaId.value },
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        YanamixMediaRail(
            state = railState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            items(items.size, key = { items[it].ref.mediaId.value }) { index ->
                val media = items[index]
                val imageLoadKey = media.ref.mediaId.value
                YanamixHighlightableCard(
                    onClick = { onMediaClick(media.ref) },
                    contentDescription = media.title,
                    color = MaterialTheme.colorScheme.surface,
                    contentPadding = PaddingValues(cardHighlightPadding),
                ) {
                    val isHighlighted = LocalCardHighlighted.current
                    val imageScale by animateFloatAsState(
                        targetValue = if (isHighlighted) 1.06f else 1f,
                        animationSpec = spring(),
                        label = "mediaRowImageScale",
                    )
                    MediaPoster(
                        images = media.images,
                        title = media.title,
                        subtitle = media.libraryMediaCardSubtitle(),
                        loadImage = imageLoadKey in loadState.imageLoadKeys,
                        imageScale = imageScale,
                        // 集数角标仅剧集（电影不传 episodeCount）；评分角标有评分即显示。
                        episodeCount = media.episodeCountIfSeries(),
                        communityRating = media.communityRating,
                        onImageSuccess = { loadState.markAttempted(index) },
                        onImageError = { loadState.markAttempted(index) },
                    )
                }
            }
        }
        RailImagePreloadLayers(
            itemCount = items.size,
            visibleIndexes = loadState.visibleIndexes,
            attemptedIndexes = loadState.attemptedIndexes,
            preloadImageUrl = { idx -> mediaPrimaryImageUrl(items[idx]) },
            onPreloadAttempted = loadState.markAttempted,
        )
    }
}

@Composable
private fun CategoryRail(
    sections: List<LibrarySection>,
    onLibraryClick: (LibrarySummary) -> Unit,
    contentPadding: PaddingValues,
) {
    val railState = rememberLazyListState()
    val loadState = rememberRailImageLoadState(
        items = sections,
        state = railState,
        keyOf = { it.library.id.value },
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        YanamixMediaRail(
            state = railState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            items(sections.size, key = { sections[it].library.id.value }) { index ->
                val library = sections[index].library
                val imageLoadKey = library.id.value
                val imageUrl = libraryPrimaryImageUrl(library)
                YanamixHighlightableCard(
                    onClick = { onLibraryClick(library) },
                    contentDescription = library.name,
                    color = MaterialTheme.colorScheme.surface,
                    contentPadding = PaddingValues(cardHighlightPadding),
                ) {
                    val isHighlighted = LocalCardHighlighted.current
                    val imageScale by animateFloatAsState(
                        targetValue = if (isHighlighted) 1.06f else 1f,
                        animationSpec = spring(),
                        label = "categoryRailImageScale",
                    )
                    Column(
                        modifier = Modifier.width(180.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(100.dp)
                                .graphicsLayer(scaleX = imageScale, scaleY = imageScale)
                                .clip(MaterialTheme.shapes.medium)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (imageUrl != null) {
                                AsyncMediaImage(
                                    url = imageUrl,
                                    contentDescription = library.name,
                                    modifier = Modifier.matchParentSize(),
                                    contentScale = ContentScale.Crop,
                                    loadImage = imageLoadKey in loadState.imageLoadKeys,
                                    onSuccess = { loadState.markAttempted(index) },
                                    onError = { loadState.markAttempted(index) },
                                )
                            } else if (imageLoadKey in loadState.imageLoadKeys) {
                                LaunchedEffect(imageUrl) {
                                    loadState.markAttempted(index)
                                }
                            }
                        }
                        Text(
                            text = library.name,
                            style = MaterialTheme.typography.titleSmall,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = spacingS),
                        )
                    }
                }
            }
        }
        RailImagePreloadLayers(
            itemCount = sections.size,
            visibleIndexes = loadState.visibleIndexes,
            attemptedIndexes = loadState.attemptedIndexes,
            preloadImageUrl = { idx -> libraryPrimaryImageUrl(sections[idx].library) },
            onPreloadAttempted = loadState.markAttempted,
        )
    }
}

@Composable
private fun <T> rememberRailImageLoadState(
    items: List<T>,
    state: LazyListState,
    keyOf: (T) -> String,
): RailImageLoadState {
    val imageLoadKeys = remember(items) { mutableStateListOf<String>() }
    val visibleIndexes = remember(items) { mutableStateListOf<Int>() }
    val attemptedIndexes = remember(items) { mutableStateListOf<Int>() }

    LaunchedEffect(items, state) {
        snapshotFlow {
            state.layoutInfo.visibleItemsInfo.map { it.index }
        }
            .distinctUntilChanged()
            .collect { indexes ->
                val visibleKeys = indexes.mapNotNull { index ->
                    items.getOrNull(index)?.let(keyOf)
                }
                val nextKeys = appendVisibleImageLoadKeys(
                    loadedKeys = imageLoadKeys,
                    visibleKeys = visibleKeys,
                )
                if (nextKeys.size != imageLoadKeys.size) {
                    imageLoadKeys.clear()
                    imageLoadKeys.addAll(nextKeys)
                }
                if (indexes != visibleIndexes.toList()) {
                    visibleIndexes.clear()
                    visibleIndexes.addAll(indexes)
                }
            }
    }

    return RailImageLoadState(
        imageLoadKeys = imageLoadKeys,
        visibleIndexes = visibleIndexes,
        attemptedIndexes = attemptedIndexes,
        markAttempted = { index ->
            if (index in 0 until items.size && index !in attemptedIndexes) {
                attemptedIndexes += index
            }
        },
    )
}

private class RailImageLoadState(
    val imageLoadKeys: List<String>,
    val visibleIndexes: List<Int>,
    val attemptedIndexes: List<Int>,
    val markAttempted: (Int) -> Unit,
)

/**
 * 计算当前应预加载的视口外索引：在可见区间两侧各向外扩展最多 [maxPerSide] 个
 * 「未尝试结束且不在可见区间内」的索引。
 *
 * 依据（写入 ADR-0030）：覆盖 2 次滚动步进，让用户滚动一步即命中内存缓存。
 */
internal fun railPreloadIndexes(
    itemCount: Int,
    visibleIndexes: List<Int>,
    attemptedIndexes: List<Int>,
    maxPerSide: Int = 3,
    preloadable: (Int) -> Boolean = { true },
): List<Int> {
    if (itemCount == 0 || visibleIndexes.isEmpty()) return emptyList()
    val visible = visibleIndexes.toSet()
    val attempted = attemptedIndexes.toSet()
    val minVisible = visibleIndexes.min()
    val maxVisible = visibleIndexes.max()
    val result = mutableListOf<Int>()

    var left = minVisible - 1
    var added = 0
    while (left >= 0 && added < maxPerSide) {
        if (left !in visible && left !in attempted && preloadable(left)) {
            result += left
            added++
        }
        left--
    }

    var right = maxVisible + 1
    added = 0
    while (right < itemCount && added < maxPerSide) {
        if (right !in visible && right !in attempted && preloadable(right)) {
            result += right
            added++
        }
        right++
    }
    return result
}

/**
 * 当前可见项是否全部「已尝试结束」（成功或失败）。只有可见项全部完成后才预加载窗口外，
 * 以此天然实现「视口内优先」——滚动带来新可见项时本判定变为 false，预加载层自动停止。
 */
internal fun isRailContentLoaded(
    visibleIndexes: List<Int>,
    attemptedIndexes: List<Int>,
): Boolean {
    if (visibleIndexes.isEmpty()) return false
    val attempted = attemptedIndexes.toSet()
    return visibleIndexes.all { it in attempted }
}

internal fun <T> appendVisibleImageLoadKeys(
    loadedKeys: List<T>,
    visibleKeys: List<T>,
): List<T> {
    val nextKeys = loadedKeys.toMutableList()
    visibleKeys.forEach { key ->
        if (key !in nextKeys) {
            nextKeys += key
        }
    }
    return nextKeys
}

/**
 * 隐形预加载层：仅在当前可见项全部加载尝试结束后挂载，按 [railPreloadIndexes] 渲染视口外项的
 * 隐形 [AsyncMediaImage]（alpha=0），把位图喂入内存缓存，使后续滚动一步即命中、直接显示无动画。
 *
 * 「可见项未完成时不挂载」天然实现视口内优先：滚动带来新可见项时 [isRailContentLoaded] 变 false，
 * 本层自动卸载，让出带宽给视口内项（对应 grilling 5b/13c 的抢占语义）。
 */
@Composable
private fun RailImagePreloadLayers(
    itemCount: Int,
    visibleIndexes: List<Int>,
    attemptedIndexes: List<Int>,
    preloadImageUrl: (Int) -> String?,
    onPreloadAttempted: (Int) -> Unit,
) {
    if (!isRailContentLoaded(visibleIndexes, attemptedIndexes)) return
    val preloadable: (Int) -> Boolean = { idx -> preloadImageUrl(idx) != null }
    val preloadIndexes = railPreloadIndexes(itemCount, visibleIndexes, attemptedIndexes, 3, preloadable)
    for (index in preloadIndexes) {
        val url = preloadImageUrl(index) ?: continue
        key(url) {
            // 0 尺寸隐形层：预加载只需把位图喂入内存缓存，不参与布局测量，
            // 避免 fillMaxSize 与 rail 内容争夺空间导致滚动时整页 reflow 白屏/黑屏闪。
            // preload=true 时命中分支不绘制（0 尺寸下 Crop 会算出负 inset 崩溃），只触发 onSuccess。
            Box(
                modifier = Modifier
                    .size(0.dp)
                    .alpha(0f),
            ) {
                AsyncMediaImage(
                    url = url,
                    contentDescription = "",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    placeholderLabel = null,
                    loadImage = true,
                    preload = true,
                    onSuccess = { onPreloadAttempted(index) },
                    onError = { onPreloadAttempted(index) },
                )
            }
        }
    }
}

private fun mediaPrimaryImageUrl(media: MediaItem): String? =
    media.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
        ?: media.images.firstOrNull()?.url

private fun watchHistoryImageUrl(media: MediaItem): String? =
    media.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
        ?: media.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
        ?: media.images.firstOrNull()?.url

private fun libraryPrimaryImageUrl(library: LibrarySummary): String? =
    library.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
        ?: library.images.firstOrNull()?.url

internal fun MediaItem.libraryMediaCardSubtitle(): String {
    val lang = AppLanguageSettings.lockedDisplayLanguage
    val typeName = type.toDisplayLabel(lang)
    val yearLabel = productionYearRangeLabel(lang)
    return yearLabel?.let { "$typeName · $it" } ?: typeName
}

// 集数角标仅剧集显示（电影不需要集数）；季在详情页/收藏页单独处理。
internal fun MediaItem.episodeCountIfSeries(): Int? =
    if (type == MediaType.Series) episodeCount else null

private fun MediaItem.productionYearRangeLabel(language: AppDisplayLanguage): String? {
    val startYear = productionYear ?: return productionEndYear?.toString()
    val endYear = productionEndYear
    return when {
        endYear != null && endYear != startYear -> "$startYear-$endYear"
        endYear == null && type == MediaType.Series -> "$startYear-${language.ongoingYearLabel()}"
        else -> startYear.toString()
    }
}

private fun AppDisplayLanguage.ongoingYearLabel(): String = when (this) {
    AppDisplayLanguage.SimplifiedChinese -> "至今"
    else -> "Present"
}

private fun MediaType.toDisplayLabel(language: AppDisplayLanguage): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> when (this) {
        MediaType.Movie -> "电影"
        MediaType.Series -> "剧集"
        MediaType.Episode -> "单集"
        MediaType.Season -> "季"
        MediaType.Collection -> "合集"
        MediaType.Folder -> "文件夹"
        MediaType.Unknown -> "未知"
    }
    else -> name
}

private fun formatRating(value: Double): String {
    val rounded = (value * 10).toLong() / 10.0
    return rounded.toString()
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

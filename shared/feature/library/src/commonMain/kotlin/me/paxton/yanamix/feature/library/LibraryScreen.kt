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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
import me.paxton.yanamix.ui.foundation.component.ContinueWatchingCard
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManager
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManagerItem
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.rememberRailImageLoadState
import me.paxton.yanamix.ui.foundation.component.SectionHeader
import me.paxton.yanamix.ui.foundation.component.ServerLogo
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.component.serverCardIconSource
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.component.YanamixCenteredPanel
import me.paxton.yanamix.ui.foundation.component.YanamixPanelHeader
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRequest
import me.paxton.yanamix.ui.foundation.image.ImagePreloadResult
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRole
import me.paxton.yanamix.ui.foundation.image.ImageRequestMode
import me.paxton.yanamix.ui.foundation.image.LocalImageIdentityRevision
import me.paxton.yanamix.ui.foundation.image.rememberImagePreloadExecutor
import me.paxton.yanamix.ui.foundation.image.ImageTransitionPolicy
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryCardDisplay
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryNavigation
import me.paxton.yanamix.ui.foundation.media.watchHistoryImageUrl
import me.paxton.yanamix.ui.foundation.media.watchHistorySectionTitle
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardImageHeight
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardWidth
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.posterHeight
import me.paxton.yanamix.ui.foundation.theme.posterWidth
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
    onRefresh: () -> Unit,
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
            is LibraryUiState.Content -> YanamixRefreshablePage(
                isRefreshing = state.isRefreshing,
                onRefresh = onRefresh,
                // 刷新按钮改由 ServerBadge 内嵌为胶囊右侧分区（ADR-0043 v1.1），抑制默认右上角浮层。
                showOverlayButton = false,
            ) {
                LibraryContent(
                    latestItems = state.latestItems,
                    watchHistoryItems = state.watchHistoryItems,
                    sections = state.sections,
                    onMediaClick = onMediaClick,
                    onWatchHistoryClick = onWatchHistoryClick,
                    onLibraryClick = onLibraryClick,
                    contentPadding = contentPadding,
                    onCurrentIndexChanged = onCurrentIndexChanged,
                    onCurrentPagePrimaryLoaded = onCurrentPagePrimaryLoaded,
                    isRefreshing = state.isRefreshing,
                )
            }
        }

        // 胶囊悬浮在内容区左上角，点击打开分类管理弹窗。
        // Content 与 Empty 两态都展示：即使用户隐藏了全部分类使页面落到 Empty，
        // 仍能通过胶囊重新打开管理器勾选恢复分类（避免无出口的死角）。
        if (state is LibraryUiState.Content || state is LibraryUiState.Empty) {
            ServerBadge(
                server = server,
                // 刷新态仅 Content 携带；Empty 态无内容可刷新叠加，取 false（刷新入口仍可用）。
                isRefreshing = (state as? LibraryUiState.Content)?.isRefreshing == true,
                onManageClick = {
                    onCategorySheetOpen()
                    showCategorySheet = true
                },
                onRefresh = onRefresh,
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
    isRefreshing: Boolean,
) {
    val layoutDirection = LocalLayoutDirection.current
    // 推荐轮播为全幅 hero：横向铺满非侧边栏区域、纵向顶到应用边框。其余内容（标题、
    // 分区）仍保留来自 scaffold 的左右安全内边距，避免贴边或落入侧边栏圆角缺口。
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val bottomInset = contentPadding.calculateBottomPadding()
    val density = LocalDensity.current
    val identityRevision = LocalImageIdentityRevision.current
    val preloadExecutor = rememberImagePreloadExecutor()
    val verticalListState = rememberLazyListState()
    val visibleRequestsByUnit = remember { mutableStateMapOf<String, Set<String>>() }
    var visibleRailUnitKeys by remember { mutableStateOf(emptySet<String>()) }
    var recommendationVisibleReady by remember(latestItems) { mutableStateOf(latestItems.isEmpty()) }
    var warmLedger by remember(identityRevision) { mutableStateOf(LibraryWarmLedger()) }

    val mediaWidthPx = with(density) { posterWidth.roundToPx() }
    val mediaHeightPx = with(density) { posterHeight.roundToPx() }
    val historyWidthPx = with(density) { continueWatchingCardWidth.roundToPx() }
    val historyHeightPx = with(density) { continueWatchingCardImageHeight.roundToPx() }
    val categoryWidthPx = with(density) { 180.dp.roundToPx() }
    val categoryHeightPx = with(density) { 100.dp.roundToPx() }
    val warmUnits = remember(sections, watchHistoryItems, mediaWidthPx, mediaHeightPx, historyWidthPx, historyHeightPx, categoryWidthPx, categoryHeightPx) {
        buildList {
            if (sections.isNotEmpty()) add(LibraryWarmUnit(CATEGORY_RAIL_UNIT_KEY, sections.mapNotNull { section ->
                libraryPrimaryImageUrl(section.library)?.let { libraryWarmRequest(it, categoryWidthPx, categoryHeightPx) }
            }))
            if (watchHistoryItems.isNotEmpty()) add(LibraryWarmUnit(WATCH_HISTORY_RAIL_UNIT_KEY, watchHistoryItems.mapNotNull { media ->
                media.watchHistoryImageUrl()?.let { libraryWarmRequest(it, historyWidthPx, historyHeightPx) }
            }))
            sections.forEach { section ->
                add(LibraryWarmUnit(mediaRailUnitKey(section.library.id.value), section.items.mapNotNull { media ->
                    mediaPrimaryImageUrl(media)?.let { libraryWarmRequest(it, mediaWidthPx, mediaHeightPx) }
                }))
            }
        }
    }
    val warmRequestKeys = remember(warmUnits) { warmUnits.flatMapTo(mutableSetOf()) { it.requests.map { request -> request.key } } }
    val warmGenerationSignature = remember(warmUnits) {
        warmUnits.map { unit -> unit.key to unit.requests.map { it.key } }
    }
    val visibleRequestKeys = visibleRailUnitKeys.flatMapTo(mutableSetOf()) { visibleRequestsByUnit[it].orEmpty() }
    val anchorUnitKey = warmUnits.lastOrNull { it.key in visibleRailUnitKeys }?.key ?: warmUnits.firstOrNull()?.key
    val visibleReportsReady = visibleRailUnitKeys.all { it in visibleRequestsByUnit }
    val warmPlan = libraryWholePageWarmPlan(warmUnits, anchorUnitKey, visibleRequestKeys, warmLedger)
    val activeBackgroundUnit = warmPlan.backgroundUnits.firstOrNull().takeIf { recommendationVisibleReady && visibleReportsReady }

    LaunchedEffect(verticalListState, warmUnits) {
        val unitKeys = warmUnits.mapTo(mutableSetOf()) { it.key }
        snapshotFlow { verticalListState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.filterTo(mutableSetOf()) { it in unitKeys } }
            .distinctUntilChanged()
            .collect { visibleRailUnitKeys = it }
    }
    LaunchedEffect(warmRequestKeys) {
        warmLedger = warmLedger.reconcile(warmRequestKeys, reopenFailures = false)
        visibleRequestsByUnit.keys.retainAll(warmUnits.mapTo(mutableSetOf()) { it.key })
    }
    LaunchedEffect(isRefreshing) {
        if (isRefreshing) warmLedger = warmLedger.reconcile(warmRequestKeys, reopenFailures = true)
    }
    LaunchedEffect(activeBackgroundUnit?.key, identityRevision, warmGenerationSignature) {
        val unit = activeBackgroundUnit ?: return@LaunchedEffect
        try {
            coroutineScope {
                unit.requests.map { request -> async {
                    when (preloadExecutor.execute(ImagePreloadRequest(request.url, request.fullSize, widthPx = request.widthPx, heightPx = request.heightPx, role = ImagePreloadRole.VerticalSpeculative))) {
                        is ImagePreloadResult.Success -> warmLedger = warmLedger.markSuccess(request.key)
                        is ImagePreloadResult.Failure -> warmLedger = warmLedger.markFailure(request.key)
                    }
                } }.awaitAll()
            }
        } catch (error: CancellationException) { throw error }
    }

    fun reportVisibleResult(requestKey: String, successful: Boolean) {
        warmLedger = if (successful) warmLedger.markSuccess(requestKey) else warmLedger.markFailure(requestKey)
    }

    // BoxWithConstraints outside LazyColumn to get the real viewport height
    // (inside a lazy item, maxHeight is unbounded).
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // Pager occupies 45% of the available content-area height.
        val pagerHeight = maxHeight * 0.45f

        LazyColumn(
            state = verticalListState,
            modifier = Modifier.fillMaxSize(),
            // 顶部不留内边距，让 hero 直达应用边框上边界；底部沿用 scaffold 安全区。
            contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
            verticalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            if (latestItems.isNotEmpty()) {
                item(key = RECOMMENDATION_CONTAINER_KEY) {
                    RecommendationPager(
                        items = latestItems,
                        onMediaClick = onMediaClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(pagerHeight),
                        onCurrentIndexChanged = onCurrentIndexChanged,
                        onCurrentPagePrimaryLoaded = onCurrentPagePrimaryLoaded,
                        onCurrentVisibleResourcesReadyChanged = { recommendationVisibleReady = it },
                    )
                }
            }

        item(key = LIBRARY_TITLE_KEY) {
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
            item(key = CATEGORY_RAIL_UNIT_KEY) {
                CategoryRail(
                    sections = sections,
                    onLibraryClick = onLibraryClick,
                    contentPadding = PaddingValues(
                        start = startInset + spacingL,
                        end = endInset + spacingL,
                    ),
                    onVisibleRequestsChanged = { visibleRequestsByUnit[CATEGORY_RAIL_UNIT_KEY] = it },
                    onVisibleRequestResult = ::reportVisibleResult,
                )
            }
        }

        // 继续观看：整块（标题 + 横向 rail）包一个 keyed item 并施加 Modifier.animateItem()（ADR-0035）。
        // 退出分类管理弹窗、偏好净变化时，状态持有方一次性本地重组 watchHistoryItems；当隐藏某库使继续观看
        // 由「有内容」变为「空」（或反之），LazyColumn 据稳定 key 识别本项的增删，animateItem 驱动整块淡入淡出，
        // 而非硬切。header+row 合并进同一 keyed item，确保二者作为整体一起过渡、不被拆散。
        if (watchHistoryItems.isNotEmpty()) {
            item(key = WATCH_HISTORY_RAIL_UNIT_KEY) {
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
                        onVisibleRequestsChanged = { visibleRequestsByUnit[WATCH_HISTORY_RAIL_UNIT_KEY] = it },
                        onVisibleRequestResult = ::reportVisibleResult,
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
            key = { mediaRailUnitKey(sections[it].library.id.value) },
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
                    onVisibleRequestsChanged = { visibleRequestsByUnit[mediaRailUnitKey(section.library.id.value)] = it },
                    onVisibleRequestResult = ::reportVisibleResult,
                )
            }
        }
    }
    }
}

/**
 * 媒体库左上角服务器胶囊（ADR-0043 v1.1）：做成**分区胶囊**——
 * 左分区（logo + 服务器名）点击打开分类管理弹窗，与右分区之间以竖向分隔线划开，
 * 右分区为内嵌刷新按钮（[YanamixRefreshButton]，走与三端键位同一的 [onRefresh]）。
 * 胶囊整体单一背景 + 圆角裁剪，两分区各自持有点击响应，互不干扰。
 */
@Composable
private fun ServerBadge(
    server: ServerProfile,
    isRefreshing: Boolean,
    onManageClick: () -> Unit,
    onRefresh: () -> Unit,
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
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        // 左分区：logo + 服务器名，点击打开分类管理。weight(fill=false) 使其在触达胶囊上限时
        // 收缩并让服务器名省略，同时把右分区（分隔线 + 刷新按钮）留在固定宽度。
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f, fill = false)
                .clickable(
                    onClick = onManageClick,
                    onClickLabel = strings.openManager,
                )
                .padding(start = spacingM, end = spacingS, top = spacingS, bottom = spacingS),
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
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        // 分区分隔线：区分「管理」与「刷新」两个可点区域。
        Box(
            modifier = Modifier
                .height(24.dp)
                .width(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
        // 右分区：刷新按钮（与 F5 / 菜单键位、下拉刷新共用 onRefresh）。
        YanamixRefreshButton(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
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
    onCurrentVisibleResourcesReadyChanged: (Boolean) -> Unit = {},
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
    val primaryImageTerminalIndexes = remember(items) { mutableStateListOf<Int>() }
    val logoImageTerminalIndexes = remember(items) { mutableStateListOf<Int>() }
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
    fun markPrimaryImageTerminal(index: Int) {
        if (index !in primaryImageTerminalIndexes) primaryImageTerminalIndexes += index
    }

    fun markLogoImageTerminal(index: Int) {
        if (index !in logoImageTerminalIndexes) logoImageTerminalIndexes += index
    }

    val currentVisibleResourcesReady = recommendationVisibleResourcesReady(
        primaryTerminal = currentIndex in primaryImageTerminalIndexes,
        logoTerminal = currentIndex in logoImageTerminalIndexes,
    )
    LaunchedEffect(currentIndex, currentVisibleResourcesReady) {
        onCurrentVisibleResourcesReadyChanged(currentVisibleResourcesReady)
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
            val finishedPosition = recommendationPagerFinishedPosition(
                currentIndex = currentIndex,
                targetOffsetPx = targetOffsetPx,
                itemCount = items.size,
            )
            // currentIndex 与 dragOffsetPx 共同定义三层页面在中心显示的媒体；若分两次提交，
            // 新 currentIndex 会短暂继承旧的整页 offset，使下一张之后的页面瞬时出现在中心。
            Snapshot.withMutableSnapshot {
                currentIndex = finishedPosition.currentIndex
                dragOffsetPx = finishedPosition.dragOffsetPx
            }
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
            // 所有可见页必须来自同一个 keyed sibling 集合。同一 pending media 在 settle 前是相邻页、
            // settle 后是当前页；若分散在三个 positional 调用点，即使 key 相同也会 remount 并重绘占位。
            recommendationPagerVisiblePagePlacements(
                currentIndex = currentIndex,
                itemCount = items.size,
                offsets = pageOffsets,
            ).forEach { placement ->
                val index = placement.index
                val media = items[index]
                key(media.ref) {
                    RecommendationPageLayer(
                        media = media,
                        offsetPx = placement.offsetPx,
                        loadImages = index in imageLoadIndexes,
                        onPrimaryImageAttempted = { onPagePrimaryImageAttempted(index) },
                        onPrimaryImageTerminal = { markPrimaryImageTerminal(index) },
                        onLogoImageTerminal = { markLogoImageTerminal(index) },
                        onPrimaryImageLoaded = if (onCurrentPagePrimaryLoaded != null) {
                            { image -> onPrimaryImageLoaded(index, image) }
                        } else null,
                        onClick = { onMediaClick(media.ref) },
                    )
                }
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
    val diskProbeResults = remember(items) { mutableStateMapOf<Int, Boolean?>() }

    recommendationDiskProbeIndexes(
        loadIndexes = loadIndexes,
        currentIndex = currentIndex,
        diskProbeResults = diskProbeResults,
    ).forEach { index ->
        key("recommendation-disk-probe-${items[index].ref}") {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0f),
            ) {
                RecommendationPageImagePreloader(
                    media = items[index],
                    requestMode = ImageRequestMode.CacheOnlyProbe,
                    onItemSuccess = {
                        diskProbeResults[index] = true
                        onPrimaryImageAttempted(index)
                    },
                    onItemError = { diskProbeResults[index] = false },
                )
            }
        }
    }

    val networkPreloadIndex = recommendationNetworkPreloadIndex(
        loadIndexes = loadIndexes,
        currentIndex = currentIndex,
        attemptedIndexes = attemptedIndexes,
        diskProbeResults = diskProbeResults,
    ) ?: return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(0f),
    ) {
        RecommendationPageImagePreloader(
            media = items[networkPreloadIndex],
            requestMode = ImageRequestMode.Standard,
            onItemSuccess = { onPrimaryImageAttempted(networkPreloadIndex) },
            onItemError = { onPrimaryImageAttempted(networkPreloadIndex) },
        )
    }
}

internal fun recommendationDiskProbeIndexes(
    loadIndexes: List<Int>,
    currentIndex: Int,
    diskProbeResults: Map<Int, Boolean?>,
): List<Int> = loadIndexes.filter { index ->
    index != currentIndex && diskProbeResults[index] == null
}

internal fun recommendationNetworkPreloadIndex(
    loadIndexes: List<Int>,
    currentIndex: Int,
    attemptedIndexes: List<Int>,
    diskProbeResults: Map<Int, Boolean?>,
): Int? {
    val candidates = loadIndexes.filter { it != currentIndex }
    if (candidates.any { diskProbeResults[it] == null }) return null
    return candidates.firstOrNull { index ->
        diskProbeResults[index] == false && index !in attemptedIndexes
    }
}

internal fun recommendationVisibleResourcesReady(
    primaryTerminal: Boolean,
    logoTerminal: Boolean,
): Boolean = primaryTerminal && logoTerminal

internal fun recommendationItemPreloadOutcome(
    primarySuccessful: Boolean?,
    logoSuccessful: Boolean?,
): Boolean? = if (primarySuccessful == null || logoSuccessful == null) {
    null
} else {
    primarySuccessful && logoSuccessful
}

@Composable
private fun RecommendationPageImagePreloader(
    media: MediaItem,
    requestMode: ImageRequestMode,
    onItemSuccess: () -> Unit,
    onItemError: () -> Unit,
) {
    val primaryVisualUrl = media.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.url
        ?: media.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
        ?: media.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
    val logoUrl = media.images.firstOrNull { it.kind == MediaImageKind.Logo }?.url
        ?: media.images.firstOrNull { it.kind == MediaImageKind.LogoLight }?.url
    var primarySuccessful by remember(media.ref, primaryVisualUrl, requestMode) {
        mutableStateOf<Boolean?>(if (primaryVisualUrl == null) true else null)
    }
    var logoSuccessful by remember(media.ref, logoUrl, requestMode) {
        mutableStateOf<Boolean?>(if (logoUrl == null) true else null)
    }
    var completionReported by remember(media.ref, primaryVisualUrl, logoUrl, requestMode) { mutableStateOf(false) }

    val itemOutcome = recommendationItemPreloadOutcome(primarySuccessful, logoSuccessful)
    LaunchedEffect(itemOutcome) {
        val successful = itemOutcome ?: return@LaunchedEffect
        if (completionReported) return@LaunchedEffect
        completionReported = true
        if (successful) onItemSuccess() else onItemError()
    }

    if (primaryVisualUrl != null) {
        AsyncMediaImage(
            url = primaryVisualUrl,
            contentDescription = "",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            placeholderLabel = null,
            transitionPolicy = ImageTransitionPolicy.Preload,
            requestMode = requestMode,
            // 与 RecommendationPage 实际渲染同键（full decode），预加载后翻页才能同步命中。
            fullSize = true,
            onSuccess = { primarySuccessful = true },
            onError = { primarySuccessful = false },
        )
    }

    if (logoUrl != null) {
        AsyncMediaImage(
            url = logoUrl,
            contentDescription = "",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            placeholderLabel = null,
            transitionPolicy = ImageTransitionPolicy.Preload,
            requestMode = requestMode,
            fullSize = true,
            onSuccess = { logoSuccessful = true },
            onError = { logoSuccessful = false },
        )
    }
}

@Composable
private fun RecommendationPageLayer(
    media: MediaItem,
    offsetPx: Float,
    loadImages: Boolean,
    onPrimaryImageAttempted: () -> Unit,
    onPrimaryImageTerminal: () -> Unit,
    onLogoImageTerminal: () -> Unit,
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
            onPrimaryImageTerminal = onPrimaryImageTerminal,
            onLogoImageTerminal = onLogoImageTerminal,
            onPrimaryImageLoaded = onPrimaryImageLoaded,
            onClick = onClick,
        )
    }
}

internal data class RecommendationPagerPosition(
    val currentIndex: Int,
    val dragOffsetPx: Float,
)

internal fun recommendationPagerFinishedPosition(
    currentIndex: Int,
    targetOffsetPx: Float,
    itemCount: Int,
): RecommendationPagerPosition {
    if (itemCount <= 0) {
        return RecommendationPagerPosition(currentIndex = 0, dragOffsetPx = 0f)
    }
    val nextIndex = when {
        targetOffsetPx < 0f -> (currentIndex + 1).floorMod(itemCount)
        targetOffsetPx > 0f -> (currentIndex - 1).floorMod(itemCount)
        else -> currentIndex.floorMod(itemCount)
    }
    return RecommendationPagerPosition(currentIndex = nextIndex, dragOffsetPx = 0f)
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

internal data class RecommendationPagerPagePlacement(
    val index: Int,
    val offsetPx: Float,
)

internal fun recommendationPagerVisiblePagePlacements(
    currentIndex: Int,
    itemCount: Int,
    offsets: RecommendationPagerPageOffsets,
): List<RecommendationPagerPagePlacement> {
    if (itemCount <= 0) return emptyList()
    val placements = buildList {
        offsets.previousOffsetPx?.let { offsetPx ->
            add(RecommendationPagerPagePlacement((currentIndex - 1).floorMod(itemCount), offsetPx))
        }
        offsets.nextOffsetPx?.let { offsetPx ->
            add(RecommendationPagerPagePlacement((currentIndex + 1).floorMod(itemCount), offsetPx))
        }
        add(RecommendationPagerPagePlacement(currentIndex.floorMod(itemCount), offsets.currentOffsetPx))
    }
    return placements.distinctBy { it.index }
}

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
    onPrimaryImageTerminal: () -> Unit,
    onLogoImageTerminal: () -> Unit,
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
                    onPrimaryImageTerminal()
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
                        transitionPolicy = ImageTransitionPolicy.PendingWhenVisible,
                        fullSize = true,
                        onSuccess = {
                            onPrimaryImageAttempted()
                            onPrimaryImageTerminal()
                        },
                        onError = onPrimaryImageAttempted,
                        onTerminalError = onPrimaryImageTerminal,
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
                        transitionPolicy = ImageTransitionPolicy.PendingWhenVisible,
                        fullSize = true,
                        onSuccess = {
                            onPrimaryImageAttempted()
                            onPrimaryImageTerminal()
                        },
                        onError = onPrimaryImageAttempted,
                        onTerminalError = onPrimaryImageTerminal,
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
                        transitionPolicy = ImageTransitionPolicy.PendingWhenVisible,
                        fullSize = true,
                        onSuccess = {
                            onPrimaryImageAttempted()
                            onPrimaryImageTerminal()
                        },
                        onError = onPrimaryImageAttempted,
                        onTerminalError = onPrimaryImageTerminal,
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
                        transitionPolicy = ImageTransitionPolicy.PendingWhenVisible,
                        fullSize = true,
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
                        onSuccess = onLogoImageTerminal,
                        onTerminalError = onLogoImageTerminal,
                    )
                } else {
                    RecommendationLogoText(media.title, onHeroColor)
                    if (loadImages) {
                        LaunchedEffect(media.ref, resolvedLogoUrl) { onLogoImageTerminal() }
                    }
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
    onVisibleRequestsChanged: (Set<String>) -> Unit,
    onVisibleRequestResult: (String, Boolean) -> Unit,
) {
    val railState = rememberLazyListState()
    val loadState = rememberRailImageLoadState(
        items = items,
        state = railState,
        keyOf = { it.ref.mediaId.value },
    )
    ReportVisibleWarmRequests(
        requestKeys = loadState.visibleIndexes.mapNotNull { index ->
            items.getOrNull(index)?.watchHistoryImageUrl()?.let(::libraryWarmRequestKey)
        }.toSet(),
        onChanged = onVisibleRequestsChanged,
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
                    ContinueWatchingCard(
                        media = media,
                        display = display,
                        loadImage = imageLoadKey in loadState.imageLoadKeys,
                        onImageSuccess = {
                            loadState.markAttempted(index)
                            items[index].watchHistoryImageUrl()?.let { onVisibleRequestResult(libraryWarmRequestKey(it), true) }
                        },
                        onImageError = { loadState.markAttempted(index) },
                        onImageTerminalError = {
                            items[index].watchHistoryImageUrl()?.let { onVisibleRequestResult(libraryWarmRequestKey(it), false) }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MediaRow(
    items: List<MediaItem>,
    onMediaClick: (MediaRef) -> Unit,
    contentPadding: PaddingValues,
    onVisibleRequestsChanged: (Set<String>) -> Unit,
    onVisibleRequestResult: (String, Boolean) -> Unit,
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
    ReportVisibleWarmRequests(
        requestKeys = loadState.visibleIndexes.mapNotNull { index ->
            items.getOrNull(index)?.let(::mediaPrimaryImageUrl)?.let(::libraryWarmRequestKey)
        }.toSet(),
        onChanged = onVisibleRequestsChanged,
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
                        onImageSuccess = {
                            loadState.markAttempted(index)
                            mediaPrimaryImageUrl(media)?.let { onVisibleRequestResult(libraryWarmRequestKey(it), true) }
                        },
                        onImageError = { loadState.markAttempted(index) },
                        onImageTerminalError = {
                            mediaPrimaryImageUrl(media)?.let { onVisibleRequestResult(libraryWarmRequestKey(it), false) }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryRail(
    sections: List<LibrarySection>,
    onLibraryClick: (LibrarySummary) -> Unit,
    contentPadding: PaddingValues,
    onVisibleRequestsChanged: (Set<String>) -> Unit,
    onVisibleRequestResult: (String, Boolean) -> Unit,
) {
    val railState = rememberLazyListState()
    val loadState = rememberRailImageLoadState(
        items = sections,
        state = railState,
        keyOf = { it.library.id.value },
    )
    ReportVisibleWarmRequests(
        requestKeys = loadState.visibleIndexes.mapNotNull { index ->
            sections.getOrNull(index)?.library?.let(::libraryPrimaryImageUrl)?.let(::libraryWarmRequestKey)
        }.toSet(),
        onChanged = onVisibleRequestsChanged,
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
                                    onSuccess = {
                                        loadState.markAttempted(index)
                                        onVisibleRequestResult(libraryWarmRequestKey(imageUrl), true)
                                    },
                                    onError = { loadState.markAttempted(index) },
                                    onTerminalError = {
                                        onVisibleRequestResult(libraryWarmRequestKey(imageUrl), false)
                                    },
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
    }
}

private const val RECOMMENDATION_CONTAINER_KEY = "library-recommendation"
private const val LIBRARY_TITLE_KEY = "library-title"
private const val CATEGORY_RAIL_UNIT_KEY = "library-categories"
private const val WATCH_HISTORY_RAIL_UNIT_KEY = "watch-history"

private fun mediaRailUnitKey(libraryId: String): String = "library-media:$libraryId"
private fun libraryWarmRequestKey(url: String): String = "constrained:$url"

private fun libraryWarmRequest(url: String, widthPx: Int, heightPx: Int): LibraryWarmRequest = LibraryWarmRequest(
    key = libraryWarmRequestKey(url),
    url = url,
    fullSize = false,
    widthPx = widthPx,
    heightPx = heightPx,
)

@Composable
private fun ReportVisibleWarmRequests(requestKeys: Set<String>, onChanged: (Set<String>) -> Unit) {
    LaunchedEffect(requestKeys) { onChanged(requestKeys) }
    DisposableEffect(Unit) { onDispose { onChanged(emptySet()) } }
}

private fun mediaPrimaryImageUrl(media: MediaItem): String? =
    media.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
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

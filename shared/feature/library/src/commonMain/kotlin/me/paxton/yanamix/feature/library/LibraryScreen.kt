package me.paxton.yanamix.feature.library

import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import coil3.Image
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.AppBannerSeverity
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.resolveAppBannerColors
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.ContinueWatchingCard
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManager
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManagerItem
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCard
import me.paxton.yanamix.ui.foundation.component.rememberRailImageLoadState
import me.paxton.yanamix.ui.foundation.component.SectionHeader
import me.paxton.yanamix.ui.foundation.component.ServerLogo
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.component.navigationOverlaySurface
import me.paxton.yanamix.ui.foundation.component.serverCardIconSource
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImageRequestMode
import me.paxton.yanamix.ui.foundation.image.LocalImageIdentityRevision
import me.paxton.yanamix.ui.foundation.image.rememberImagePreloadExecutor
import me.paxton.yanamix.ui.foundation.image.ImageTransitionPolicy
import me.paxton.yanamix.ui.foundation.media.toMediaCardTypeLabel
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryCardDisplay
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryNavigation
import me.paxton.yanamix.ui.foundation.media.watchHistoryImageUrl
import me.paxton.yanamix.ui.foundation.media.watchHistorySectionTitle
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.HeroEdgeScrim
import me.paxton.yanamix.ui.foundation.theme.PlayerHudScrimColor
import me.paxton.yanamix.ui.foundation.theme.SceneThemeTransitionMillis
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardImageHeight
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardWidth
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.isNeutralPageForegroundLight
import me.paxton.yanamix.ui.foundation.theme.neutralPageForegroundColor
import me.paxton.yanamix.ui.foundation.theme.pageOverlayTextShadow
import me.paxton.yanamix.ui.foundation.theme.posterHeight
import me.paxton.yanamix.ui.foundation.theme.posterWidth
import me.paxton.yanamix.ui.foundation.theme.readableOnOverlayBackground
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.foundation.theme.spacingXXL
import me.paxton.yanamix.ui.strings.asString
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

// 进页面时缓存命中的加载态抑制：Holder `_state` 初值是 Loading 且 load() 是协程，于是即便数据全部
// 命中本地缓存（SQLite，零网络），首帧仍会渲染一次转圈。150ms 内完成的加载不该闪指示器。
// 沿用 ServerManagementScreen 已有的同类约定与同一数值（见 ServerManagementLoadingIndicatorDelay）——
// 这不是新造阈值。**只延迟视觉指示器**：数据加载、错误与超时语义完全不变，慢加载照常显示转圈。
private val PageEntryLoadingIndicatorDelay = 150.milliseconds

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
    /** 整页毛玻璃背景；false 时用纯色 background。 */
    frostedPageBackgroundEnabled: Boolean = true,
    /**
     * 整页毛玻璃背景图源回传（ADR-0031 v1.6 导航壳上提同思路）：开启毛玻璃时上报当前主导页背景图 URL，
     * 由 app-shell 在导航壳层级铺满整窗（含侧边栏区域）；关闭时上报 null。本页不再自绘整页毛玻璃底。
     */
    onPageBackdropChange: (String?) -> Unit = {},
    onCurrentIndexChanged: (Int) -> Unit = {},
    onCurrentPagePrimaryLoaded: ((Image) -> Unit)? = null,
) {
    var showCategorySheet by remember { mutableStateOf(false) }
    val snackbarManager = LocalAppSnackbarManager.current
    val partialFailureNotice = libraryPartialFailureNotice()
    val retryLabel = appStringResource(AppStrings.common_retry)
    val hasPartialFailure = state is LibraryUiState.Partial
    LaunchedEffect(snackbarManager, hasPartialFailure, server.id) {
        if (hasPartialFailure && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = partialFailureNotice,
                    severity = AppSnackbarSeverity.Warning,
                    actionLabel = retryLabel,
                    dedupeKey = "library-partial-refresh:${server.id.value}",
                    onAction = onRefresh,
                ),
            )
        }
    }

    // 非 Content 态（加载 / 错误 / 空）或关闭毛玻璃时无背景图可上报：上报 null，导航壳回退纯色底。
    // Content 态由 LibraryContent 依主导页上报当前背景图 URL。
    if (!frostedPageBackgroundEnabled || (state !is LibraryUiState.Content && state !is LibraryUiState.Partial)) {
        LaunchedEffect(frostedPageBackgroundEnabled, state::class) {
            onPageBackdropChange(null)
        }
    }

    // 服务器标识悬浮定位：横向先避让左上角导航/返回按钮（topStartInset）再留边距；
    // 纵向竖屏（topAnchor > 0）对齐悬浮按钮顶部，横屏取 topInset + spacingS 避开标题栏。
    val topInset = contentPadding.calculateTopPadding()
    val badgeTopPadding = if (topAnchor > 0.dp) topAnchor else topInset + spacingS

    // ADR-0062 v1.1（缺陷二）：Content 与 Partial **必须共用同一个调用点**。
    // 二者原先是 `when` 的两个分支，各自持有独立的 YanamixRefreshablePage + LibraryContent；
    // Compose 按调用位置确定身份，跨分支切换会整棵子树销毁重建——LazyColumn 滚动位置、
    // rememberLazyListState、rail 图片加载态全部丢失重来，这就是「刷新结束整页闪一下」。
    // 刷新成功同样闪，因为 Partial → Content 也是跨分支。归一取出内容字段后单点渲染即可消除。
    val content: LibraryContentSnapshot? = when (state) {
        is LibraryUiState.Content -> LibraryContentSnapshot(
            latestItems = state.latestItems,
            watchHistoryItems = state.watchHistoryItems,
            sections = state.sections,
            errors = emptyList(),
            isRefreshing = state.isRefreshing,
        )
        is LibraryUiState.Partial -> LibraryContentSnapshot(
            latestItems = state.latestItems,
            watchHistoryItems = state.watchHistoryItems,
            sections = state.sections,
            errors = state.errors,
            isRefreshing = state.isRefreshing,
        )
        else -> null
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (content != null) {
            YanamixRefreshablePage(
                isRefreshing = content.isRefreshing,
                onRefresh = onRefresh,
                // 刷新按钮改由 ServerBadge 内嵌为胶囊右侧分区（ADR-0043 v1.1），抑制默认右上角浮层。
                showOverlayButton = false,
            ) {
                LibraryContent(
                    latestItems = content.latestItems,
                    watchHistoryItems = content.watchHistoryItems,
                    sections = content.sections,
                    onMediaClick = onMediaClick,
                    onWatchHistoryClick = onWatchHistoryClick,
                    onLibraryClick = onLibraryClick,
                    onManageCategories = {
                        onCategorySheetOpen()
                        showCategorySheet = true
                    },
                    onSectionRetry = onRefresh,
                    watchHistoryFailed = content.errors.any {
                        it.source == LibraryLoadFailureSource.WatchHistory
                    },
                    contentPadding = contentPadding,
                    frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                    onPageBackdropChange = onPageBackdropChange,
                    onCurrentIndexChanged = onCurrentIndexChanged,
                    onCurrentPagePrimaryLoaded = onCurrentPagePrimaryLoaded,
                    isRefreshing = content.isRefreshing,
                )
            }
        } else {
            when (state) {
                is LibraryUiState.Loading -> LoadingState(
                    message = appStringResource(AppStrings.library_loading),
                    visibilityDelay = PageEntryLoadingIndicatorDelay,
                )
                is LibraryUiState.Error -> ErrorState(message = state.messageText?.asString() ?: state.message, onRetry = onRetry)
                is LibraryUiState.Empty -> EmptyState(message = appStringResource(AppStrings.library_empty))
                // Content / Partial 已由上面的单点分支处理，不会走到这里。
                is LibraryUiState.Content, is LibraryUiState.Partial -> Unit
            }
        }

        // 胶囊悬浮在内容区左上角，点击打开分类管理弹窗。
        // Content 与 Empty 两态都展示：即使用户隐藏了全部分类使页面落到 Empty，
        // 仍能通过胶囊重新打开管理器勾选恢复分类（避免无出口的死角）。
        if (state is LibraryUiState.Content || state is LibraryUiState.Partial || state is LibraryUiState.Empty) {
            ServerBadge(
                server = server,
                // 刷新态仅 Content 携带；Empty 态无内容可刷新叠加，取 false（刷新入口仍可用）。
                isRefreshing = when (state) {
                    is LibraryUiState.Content -> state.isRefreshing
                    is LibraryUiState.Partial -> state.isRefreshing
                    else -> false
                },
                onManageClick = {
                    onCategorySheetOpen()
                    showCategorySheet = true
                },
                onRefresh = onRefresh,
                // ADR-0062：本轮有数据源失败时在胶囊内给一处非侵入提示。Partial 即「本轮有失败」，
                // 不区分是哪个库、也不展开原因——具体失败分区由该分区自己的 SectionStatus 就地表达。
                hasPartialFailure = state is LibraryUiState.Partial,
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

/**
 * [LibraryScreen] 内容态的归一快照（ADR-0062 v1.1，缺陷二）。
 *
 * Content 与 Partial 携带的字段几乎相同，差别只在 Partial 多一个 [errors]。二者原先是 `when` 的
 * 两个分支、各持有独立的 [LibraryContent] 调用点；Compose 据调用位置确定身份，跨分支切换即整棵
 * 子树销毁重建（LazyColumn 滚动位置、rail 图片加载态全部丢失）——那正是「刷新结束整页闪一下」。
 * 归一到本类型后由**单一调用点**渲染，两态互转只是入参变化，子树保持存活。
 *
 * [errors] 为空等价于原 Content 态；非空表示本轮有数据源失败（胶囊据此给一处非侵入提示）。
 */
private data class LibraryContentSnapshot(
    val latestItems: List<MediaItem>,
    val watchHistoryItems: List<MediaItem>,
    val sections: List<LibrarySection>,
    val errors: List<LibraryLoadFailure>,
    val isRefreshing: Boolean,
)

/**
 * 分区/继续观看在「本地也没有内容」时的 rail 占位文案，以及空态文案（ADR-0062）。
 *
 * 刷新失败但本地有旧内容时**不使用**这些文案——那种情况 rail 照常渲染旧内容、位置零提示，
 * 仅由左上角胶囊给一处非侵入提示（[libraryPartialFailureNotice]）。
 */
private data class LibraryRailPlaceholderStrings(
    val sectionEmpty: String,
    val sectionFailed: String,
    val watchHistoryFailed: String,
    val retry: String,
)

@Composable
private fun libraryRailPlaceholderStrings(): LibraryRailPlaceholderStrings =
    LibraryRailPlaceholderStrings(
        sectionEmpty = appStringResource(AppStrings.library_rail_section_empty),
        sectionFailed = appStringResource(AppStrings.library_rail_section_failed),
        watchHistoryFailed = appStringResource(AppStrings.library_rail_watch_history_failed),
        retry = appStringResource(AppStrings.common_retry),
    )

/**
 * 胶囊上的部分失败提示文案（ADR-0062）：只说明「有内容没刷新成功」，
 * **刻意不列**哪个库、也不列错误原因——用户明确要求提示保持非侵入且不展开细节。
 * 具体失败分区由该分区自己的 [SectionStatus] 就地表达。
 */
@Composable
private fun libraryPartialFailureNotice(): String =
    appStringResource(AppStrings.library_partial_failure_notice)

@Composable
private fun LibraryContent(
    modifier: Modifier = Modifier,
    latestItems: List<MediaItem>,
    watchHistoryItems: List<MediaItem>,
    sections: List<LibrarySection>,
    onMediaClick: (MediaRef) -> Unit,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    onLibraryClick: (LibrarySummary) -> Unit,
    // 「媒体库」分类 rail 标题（含 chevron）点击入口：打开分类管理弹窗，与服务器胶囊左分区同路径。
    onManageCategories: () -> Unit,
    /**
     * 分区级重试（ADR-0062 v1.1）：**任一 [SectionStatus.Degraded] 分区**都在 [SectionHeader] 的
     * chevron 之后渲染重试按钮，不要求本地也没有内容——「刷新失败但本地有旧内容」是最常见的场景，
     * 那时按钮既是「是这个库失败了」的定位标记（呼应胶囊那句无处落地的提示），也是就地重试入口。
     * 语义等同整页手动刷新（媒体库的分区加载没有独立的单库重试入口，一次刷新会重读全部分区）。
     * 为空表示调用方不提供重试入口，不渲染任何按钮。
     */
    onSectionRetry: (() -> Unit)? = null,
    /**
     * 本轮继续观看是否加载失败（ADR-0062）。与 [watchHistoryItems] 正交，同 [SectionStatus] 的思路：
     * 失败但仍有旧内容时照常渲染 rail、位置零提示；失败且无内容时渲染等高占位 + 重试。
     *
     * 之所以需要这个独立信号：继续观看「成功但为空」（用户没有在看的内容）与「失败且无内容」
     * 在 UI 上必须区分——前者本就不该出现该区块，后者要显式暴露失败，不能伪造成空。
     */
    watchHistoryFailed: Boolean = false,
    contentPadding: PaddingValues,
    frostedPageBackgroundEnabled: Boolean,
    onPageBackdropChange: (String?) -> Unit,
    onCurrentIndexChanged: (Int) -> Unit,
    onCurrentPagePrimaryLoaded: ((Image) -> Unit)?,
    isRefreshing: Boolean,
) {
    val layoutDirection = LocalLayoutDirection.current
    // 推荐轮播为全幅 hero：横向铺满非侧边栏区域、纵向顶到应用边框。其余内容（分区标题与 rail）
    // 仍保留来自 scaffold 的左右安全内边距，避免贴边或落入侧边栏圆角缺口。无独立页面大标题。
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val bottomInset = contentPadding.calculateBottomPadding()
    val density = LocalDensity.current
    val identityRevision = LocalImageIdentityRevision.current
    val preloadExecutor = rememberImagePreloadExecutor()
    val verticalListState = rememberLazyListState()
    val visibleRequestsByUnit = remember { mutableStateMapOf<String, Set<String>>() }
    val recommendationVisibleReady = remember(latestItems) { mutableStateOf(latestItems.isEmpty()) }
    val warmLedger = remember(identityRevision) { mutableStateOf(LibraryWarmLedger()) }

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
    LibraryWholePageWarmEffects(
        verticalListState = verticalListState,
        warmUnits = warmUnits,
        visibleRequestsByUnit = visibleRequestsByUnit,
        recommendationVisibleReady = recommendationVisibleReady,
        ledger = warmLedger,
        identityRevision = identityRevision,
        isRefreshing = isRefreshing,
        preloadExecutor = preloadExecutor,
    )

    fun reportVisibleResult(requestKey: String, successful: Boolean) {
        warmLedger.value = if (successful) warmLedger.value.markSuccess(requestKey) else warmLedger.value.markFailure(requestKey)
    }

    // 整页毛玻璃图源索引：与主题色切换同一时机——视觉主导页（过渡过半 / 含拖动，ADR-0031 §4.3）。
    // 与页码同用 rememberSaveable：返回本页时首帧即指向恢复页的背景图，不闪一帧第 0 页的毛玻璃底。
    var pageBackdropDominantIndex by rememberSaveable { mutableIntStateOf(0) }
    val pageBackdropUrl = remember(latestItems, pageBackdropDominantIndex) {
        latestItems.getOrNull(pageBackdropDominantIndex)?.let(::recommendationPageBackdropUrl)
    }
    // 整页毛玻璃背景图源上报 app-shell（导航壳层级铺满整窗，含侧边栏区域）：开启毛玻璃时上报当前主导页
    // 背景图 URL，随主导页切换更新；关闭毛玻璃时上报 null。本页不再自绘整页毛玻璃底（改由导航壳统一绘制）。
    LaunchedEffect(pageBackdropUrl, frostedPageBackgroundEnabled) {
        onPageBackdropChange(if (frostedPageBackgroundEnabled) pageBackdropUrl else null)
    }

    // 推荐页索引/mediaId 提升到 LazyColumn 外：滚走回收 item 再滚回时不重置到第 0 页。
    // mediaId 用于 latestItems 过滤重组后重定位（与 ADR-0035 / Pager 内逻辑一致）。
    //
    // 用 rememberSaveable 而非 remember：进子页（详情 / 分区浏览）或切顶层标签时，本页所在 NavEntry
    // 会离开组合，普通 remember 随之丢弃、回来必然重置到第 0 页。壳层已为此备好状态保存通道——
    // NavDisplay 内建 SaveableStateHolder 保存栈内条目、App 侧 tabSaveableStateHolder 按标签保存离屏
    // 子树（ADR-0033 D2）——界面位置只要走 rememberSaveable 就能被保存并在返回时恢复，与同页
    // LazyColumn 滚动位置（rememberLazyListState 本身即 saveable）同一机制。
    var recommendationPageIndex by rememberSaveable { mutableIntStateOf(0) }
    var recommendationPageMediaId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(latestItems) {
        if (latestItems.isEmpty()) {
            recommendationPageIndex = 0
            recommendationPageMediaId = null
            pageBackdropDominantIndex = 0
            return@LaunchedEffect
        }
        val id = recommendationPageMediaId
        val relocated = if (id != null) {
            latestItems.indexOfFirst { it.ref.mediaId.value == id }
        } else {
            -1
        }
        val resolved = if (relocated >= 0) relocated else 0
        recommendationPageIndex = resolved
        recommendationPageMediaId = latestItems[resolved].ref.mediaId.value
        // 列表重组时主导页索引同步钳位，避免毛玻璃指向越界项。
        pageBackdropDominantIndex = pageBackdropDominantIndex.coerceIn(0, latestItems.lastIndex)
    }

    // BoxWithConstraints outside LazyColumn to get the real viewport height
    // (inside a lazy item, maxHeight is unbounded).
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // 顶停布局：推荐区加高，使「推荐 + 分类区版式预留」≈ 视口高度。
        // 预留是常量估算，不测量 / 不绑定 CategoryRail；无分类 sections 时预留为 0，推荐铺满视口。
        // 短窗触底下限后不再压扁推荐区，分类与更下方 rail 随缩放逐渐移出可视区。
        val pagerHeight = libraryTopPinnedRecommendationHeight(
            viewportHeight = maxHeight,
            categoryReserve = if (sections.isNotEmpty()) {
                LibraryCategoryViewportReserve
            } else {
                0.dp
            },
        )
        // 分区标题统一：黑色（onSurface）+ 更大字号；「媒体库」不再作页面标题，
        // 与继续观看 / 各库分区同级，仅作为分类 rail 的区块标题。
        // 毛玻璃开启时标题直接坐在「模糊图 + 用户可调遮罩」的合成背景上，故按真实背景对比度自适应
        // （ADR-0050）；毛玻璃关闭时原样返回 onSurface。
        val sectionTitleStyle = MaterialTheme.typography.titleLarge
        val sectionTitleColor = readableOnPageBackground(MaterialTheme.colorScheme.onSurface)
        // rail 占位与重试按钮的文案（ADR-0062）。在 LazyColumn 外取一次，避免每个 item 各自解析。
        val placeholderStrings = libraryRailPlaceholderStrings()

        // 推荐区纵向视差：hero 被滚过的像素（内容层位移）；背景层用 50% 做错位滚动。
        val pagerHeightPx = with(density) { pagerHeight.roundToPx() }
        val heroScrollPxState = remember(verticalListState, pagerHeightPx) {
            derivedStateOf {
                recommendationHeroScrollPx(
                    visibleItems = verticalListState.layoutInfo.visibleItemsInfo.map { item ->
                        item.key to item.offset
                    },
                    firstVisibleItemIndex = verticalListState.firstVisibleItemIndex,
                    recommendationKey = RECOMMENDATION_CONTAINER_KEY,
                    pagerHeightPx = pagerHeightPx,
                )
            }
        }
        val heroScrollPxProvider: () -> Float = remember(heroScrollPxState) {
            { heroScrollPxState.value }
        }

        // 整页底：
        // - 毛玻璃开启：不在本页自绘背景。整窗毛玻璃底（含侧边栏区域）由 app-shell 经导航壳统一绘制
        //   （见 NavigationFrostedBackdrop），本页内容区透明，露出下方铺满整窗的模糊图 + 遮罩。
        // - 毛玻璃关闭：本页铺纯色 background，恢复毛玻璃前行为。
        if (!frostedPageBackgroundEnabled) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            )
        }

        LazyColumn(
            state = verticalListState,
            modifier = Modifier.fillMaxSize(),
            // 顶部不留内边距，让 hero 直达应用边框上边界；底部沿用 scaffold 安全区。
            contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
            verticalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            // 推荐区恒存在（用户要求）：有推荐条目 → 渲染 RecommendationPager；无（端点无数据 + 本地合成也为空，
            // 即可见分区无可推荐 Movie/Series）→ 渲染空态占位卡。推荐列表的降级合成在状态持有方完成
            // （LibraryStateHolder.buildContentState），UI 只按 latestItems 是否为空分支呈现。
            // 信息区 + 指示器与下方 rails 同滚动层级；背景层在 Pager 内按 50% 速度错位。
            item(key = RECOMMENDATION_CONTAINER_KEY) {
                if (latestItems.isNotEmpty()) {
                    RecommendationPager(
                        items = latestItems,
                        onMediaClick = onMediaClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(pagerHeight),
                        // 从 LazyColumn 外恢复的页码：item 被回收再进入组合时不回到第 0 页。
                        initialIndex = recommendationPageIndex.coerceIn(
                            0,
                            (latestItems.size - 1).coerceAtLeast(0),
                        ),
                        verticalParallaxScrollPx = heroScrollPxProvider,
                        frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                        onCurrentIndexChanged = { index ->
                            recommendationPageIndex = index
                            recommendationPageMediaId =
                                latestItems.getOrNull(index)?.ref?.mediaId?.value
                            onCurrentIndexChanged(index)
                        },
                        // 毛玻璃与主题色同拍：主导页过半即换图（含拖动跟手）。
                        onDominantIndexChanged = { pageBackdropDominantIndex = it },
                        onCurrentPagePrimaryLoaded = onCurrentPagePrimaryLoaded,
                        onCurrentVisibleResourcesReadyChanged = { recommendationVisibleReady.value = it },
                    )
                } else {
                    RecommendationEmptyPlaceholder(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(pagerHeight),
                        verticalParallaxScrollPx = heroScrollPxProvider,
                        frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                    )
                }
            }

        // 分类 rail：标题「媒体库」+ 横向分类卡，与继续观看、各库分区同级（无独立页面大标题）。
        if (sections.isNotEmpty()) {
            item(key = CATEGORY_RAIL_UNIT_KEY) {
                Column {
                    // 分类 rail 标题可点 + `>` chevron 提示：点击打开分类管理弹窗（与服务器胶囊左分区同路径）。
                    SectionHeader(
                        title = appStringResource(AppStrings.library_section_title),
                        titleStyle = sectionTitleStyle,
                        titleColor = sectionTitleColor,
                        onTitleClick = onManageCategories,
                        showChevron = true,
                        modifier = Modifier.padding(
                            start = startInset + spacingL,
                            top = 8.dp,
                            end = endInset + spacingL,
                        ),
                    )
                    Spacer(modifier = Modifier.height(spacingS))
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
        }

        // 继续观看：整块（标题 + 横向 rail）包一个 keyed item 并施加 Modifier.animateItem()（ADR-0035）。
        // 退出分类管理弹窗、偏好净变化时，状态持有方一次性本地重组 watchHistoryItems；当隐藏某库使继续观看
        // 由「有内容」变为「空」（或反之），LazyColumn 据稳定 key 识别本项的增删，animateItem 驱动整块淡入淡出，
        // 而非硬切。header+row 合并进同一 keyed item，确保二者作为整体一起过渡、不被拆散。
        // ADR-0062：失败且无内容时该区块仍须出现（渲染等高占位 + 重试），否则失败被伪造成「没有在看的内容」。
        // 「成功但为空」照旧不出现本区块——那是真的没有在看的内容，不是错误。
        val watchHistoryDegradedWithoutContent = watchHistoryFailed && watchHistoryItems.isEmpty()
        if (watchHistoryItems.isNotEmpty() || watchHistoryDegradedWithoutContent) {
            item(key = WATCH_HISTORY_RAIL_UNIT_KEY) {
                Column(modifier = Modifier.animateItem()) {
                    SectionHeader(
                        title = watchHistorySectionTitle(),
                        titleStyle = sectionTitleStyle,
                        titleColor = sectionTitleColor,
                        // 与分区同一约定（ADR-0062 v1.1 / 缺陷一）：只要本轮继续观看失败就给重试入口，
                        // 不再要求「无内容」。有旧内容时用户看到胶囊提示后，需要知道是哪一块失败并能就地重试。
                        afterTitle = if (watchHistoryFailed && onSectionRetry != null) {
                            {
                                YanamixRefreshButton(
                                    isRefreshing = isRefreshing,
                                    onRefresh = onSectionRetry,
                                    contentDescription = placeholderStrings.retry,
                                )
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.padding(
                            start = startInset + spacingL,
                            top = 8.dp,
                            end = endInset + spacingL,
                        ),
                    )
                    Spacer(modifier = Modifier.height(spacingS))
                    val historyPadding = PaddingValues(
                        start = startInset + spacingL,
                        end = endInset + spacingL,
                    )
                    if (watchHistoryDegradedWithoutContent) {
                        // 占位尺寸走继续观看卡自己的约定（横版 16:9），不能套海报卡的 posterHeight。
                        LibraryRailPlaceholder(
                            message = placeholderStrings.watchHistoryFailed,
                            contentPadding = historyPadding,
                            cardWidth = continueWatchingCardWidth,
                            imageHeight = continueWatchingCardImageHeight,
                            titleStyle = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        WatchHistoryRow(
                            items = watchHistoryItems,
                            onWatchHistoryClick = onWatchHistoryClick,
                            contentPadding = historyPadding,
                            onVisibleRequestsChanged = { visibleRequestsByUnit[WATCH_HISTORY_RAIL_UNIT_KEY] = it },
                            onVisibleRequestResult = ::reportVisibleResult,
                        )
                    }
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
            // ADR-0062：rail 三态。items 与 status 正交，故「有内容」与「失败」可以同时成立——
            // 刷新失败但本地有旧内容时走第一支，rail 照常渲染、位置零提示（提示只在胶囊上）。
            val degradedWithoutContent = section.status is SectionStatus.Degraded && section.items.isEmpty()
            Column(modifier = Modifier.animateItem()) {
                // 分区标题可点：进入对应库全览，与分类 rail 卡片 onLibraryClick 同路径；无 ripple/选中/悬浮动画。
                // showChevron 在标题右侧渲染可点击进入的 `>` 提示，与标题同属点击区。
                SectionHeader(
                    title = section.library.name,
                    titleStyle = sectionTitleStyle,
                    titleColor = sectionTitleColor,
                    onTitleClick = { onLibraryClick(section.library) },
                    showChevron = true,
                    // ADR-0062 v1.1（缺陷一）：**只要该分区 Degraded 就给重试入口**，不再要求本地也没有内容。
                    // 初版把它门控在 degradedWithoutContent 上，于是「刷新失败但本地有旧内容」这一最常见的场景
                    // 反而没有按钮——用户看到胶囊说「部分内容刷新失败」，却无从知道是哪个库、也无法就地重试。
                    // 有旧内容时按钮同样出现：它既是「是这个库失败了」的定位标记，也是该库的重试入口。
                    afterTitle = if (section.status is SectionStatus.Degraded && onSectionRetry != null) {
                        {
                            YanamixRefreshButton(
                                isRefreshing = isRefreshing,
                                onRefresh = onSectionRetry,
                                contentDescription = placeholderStrings.retry,
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.padding(
                        start = startInset + spacingL,
                        top = 8.dp,
                        end = endInset + spacingL,
                    ),
                )
                Spacer(modifier = Modifier.height(spacingS))
                val railPadding = PaddingValues(
                    start = startInset + spacingL,
                    end = endInset + spacingL,
                )
                when {
                    // 失败且本地无内容 / 本就没有内容：两种都用等高占位，与真实卡片行高一致（不跳变）。
                    degradedWithoutContent || section.items.isEmpty() -> LibraryRailPlaceholder(
                        message = if (degradedWithoutContent) {
                            placeholderStrings.sectionFailed
                        } else {
                            placeholderStrings.sectionEmpty
                        },
                        contentPadding = railPadding,
                        cardWidth = posterWidth,
                        imageHeight = posterHeight,
                        titleStyle = MaterialTheme.typography.titleSmall,
                    )
                    else -> MediaRow(
                        items = section.items,
                        onMediaClick = onMediaClick,
                        contentPadding = railPadding,
                        onVisibleRequestsChanged = { visibleRequestsByUnit[mediaRailUnitKey(section.library.id.value)] = it },
                        onVisibleRequestResult = ::reportVisibleResult,
                    )
                }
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
internal fun ServerBadge(
    server: ServerProfile,
    isRefreshing: Boolean,
    onManageClick: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 本轮加载有数据源失败（ADR-0062）。为 true 时在刷新按钮一侧显示一处非侵入提示，
     * **只说明有内容没刷新成功**，不列哪个库、不列错误原因（用户明确要求）。
     *
     * 放在胶囊里而不是页面顶部：顶部文本行会挤压布局、令失败瞬间整页上移；
     * 胶囊是浮层，加了提示也不改变内容区布局。
     */
    hasPartialFailure: Boolean = false,
) {
    val iconSource = serverCardIconSource(server)
    val strings = libraryCategoryEntryStrings()
    // 胶囊内容色：胶囊底在毛玻璃态会淡出为透明 + 叠磨砂遮罩，文字实际压在「内容区合成背景 + 胶囊底 +
    // 侧边栏遮罩」之上，故用浮层版判定（ADR-0050）；非毛玻璃态原样返回 onSurface（不透明胶囊底）。
    val pillContentColor = readableOnOverlayBackground(MaterialTheme.colorScheme.onSurface)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // 胶囊悬浮在推荐区 hero 封面大图 / 整窗毛玻璃背景之上，而非页面纯色背景之上。
        // 背景跟随侧边栏呈现（navigationOverlaySurface，与侧边栏共用同一 frosted 上下文与 sidebarScrimAlpha）：
        // - 非毛玻璃：不透明 surfaceContainerHigh（较页面背景抬升一档、可区分，守住「胶囊背景与页面背景不同」）。
        // - 毛玻璃：底色淡出为透明 + 叠 background 磨砂遮罩，与侧边栏同一玻璃质感、随进出毛玻璃同拍缓动。
        // 动态取色时基色随主题染色、随明暗自适应；四种开关组合下都与侧边栏保持一致，不各自漂移。
        modifier = modifier
            .widthIn(max = if (hasPartialFailure) 420.dp else 320.dp)
            .navigationOverlaySurface(shape = CircleShape),
    ) {
        // 左分区：logo + 服务器名，点击打开分类管理。weight(fill=false) 使其在触达胶囊上限时
        // 收缩并让服务器名省略，同时把右分区（分隔线 + 刷新按钮）留在固定宽度。
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(if (hasPartialFailure) 1.2f else 1f, fill = false)
                .clickable(
                    role = Role.Button,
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
                color = pillContentColor,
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
        // 部分失败提示（ADR-0062）：紧贴刷新按钮左侧，是全页唯一一处失败提示。
        // 放在胶囊内而非页面内容区，使「有几个分区失败」完全不影响页面布局——这正是取代
        // 原先内容区顶部错误文本行的理由（那行会挤压布局、令失败瞬间整页上移）。
        // 刻意不列库名与错误原因：具体失败分区由该分区自己的 SectionStatus 就地表达。
        if (hasPartialFailure) {
            val warningColors = resolveAppBannerColors(
                severity = AppBannerSeverity.Warning,
                colorScheme = MaterialTheme.colorScheme,
            )
            val notice = libraryPartialFailureNotice()
            Surface(
                shape = CircleShape,
                color = warningColors.containerColor,
                contentColor = warningColors.contentColor,
                border = BorderStroke(1.dp, warningColors.borderColor),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(start = spacingS)
                    .statusLiveRegion(StatusLiveRegionRole.Status, mergeDescendants = true),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = warningColors.iconColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.labelSmall,
                        color = warningColors.contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        // 右分区：刷新按钮（与 F5 / 菜单键位、下拉刷新共用 onRefresh）。
        // 图标默认取 LocalContentColor（本胶囊未被 Surface 设置，会固定为黑色，不随动态主题明暗切换）；
        // 显式将内容色设为与胶囊文字一致的色值，使刷新图标随主题明暗切换（与服务器名同步）。
        CompositionLocalProvider(
            LocalContentColor provides pillContentColor,
        ) {
            YanamixRefreshButton(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
            )
        }
    }
}

/**
 * 媒体库分类管理弹窗（ADR-0034）：使用应用标准居中对话框列出本服务器全部分类，
 * 复选框控制显隐、长按拖动 / 上下移动按钮调整顺序，改动经回调即时上报由状态持有方持久化。
 *
 * 标准对话框没有底部 sheet 的下拉关闭手势，不会与列表内的长按拖拽排序争抢手势；因此外层
 * 统一使用 [YanamixDialog]，拖拽与自动滚动仍由 [LibraryCategoryManager] 自身处理。
 */
@Composable
private fun LibraryCategorySheet(
    categories: List<LibraryCategoryUi>,
    onVisibleChange: (LibraryId, Boolean) -> Unit,
    onReorder: (List<LibraryId>) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = libraryCategoryEntryStrings()
    YanamixDialog(
        title = strings.managerTitle,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = strings.close,
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        if (categories.isEmpty()) {
            Text(
                text = strings.emptyCategories,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = spacingM),
            )
        } else {
            LibraryCategoryManager(
                items = categories.map {
                    LibraryCategoryManagerItem(library = it.library, visible = it.visible)
                },
                onVisibilityChanged = onVisibleChange,
                onOrderChanged = onReorder,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(
                    top = spacingS,
                    bottom = spacingS,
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
    LibraryCategoryEntryStrings(
        openManager = appStringResource(AppStrings.library_category_open_manager),
        managerTitle = appStringResource(AppStrings.server_category_manager_title),
        emptyCategories = appStringResource(AppStrings.server_category_manager_empty),
        close = appStringResource(AppStrings.common_close),
    )


// ── 推荐区 Hero：两段速翻页 + 背景优先预加载（§三–§八 全量重构）─────────────────────────────
//
// 渲染模型：静止时只渲染「当前页」；翻页时叠放「离场页 Outgoing」与「入场页 Incoming」两层，二者背景图
// 共存并各自缓慢视差平移（图片慢），入场页由一条从右→左（或左→右）快速扫过的裁剪边界揭示（遮罩快，
// 恒有 reveal(p) ≥ imageShift(p)，见 recommendationRevealFraction / recommendationImageShiftFraction 的
// 不变量单测）；这不是整页平移或硬切，遮罩也不钉在几何缝上，满足 §五「两段速」。左下三层文字（Logo/标题、
// 信息行、简介）跟随揭示边界从侧向错峰滑入、旧内容向反向滑出（§六）。所有动画均由纯函数按进度 p 计算，可单测。

// 两段速翻页时长（毫秒）。纯 UI 呈现参数（非功能限制），沿用旧「减缓滑动」定性。
private const val RecommendationTransitionDurationMillis: Int = 420

// 揭示遮罩相对背景图视差位移的「提前量」指数 k：reveal(p)=1-(1-p)^k，k>1 使遮罩恒领先图片位移（§五）。纯呈现参数。
private const val RecommendationRevealExponent: Float = 2.2f

// 背景图视差位移幅度（占页宽比例）。远小于 1，背景只做小幅缓慢平移，主运动交给揭示遮罩（§五）。纯呈现参数。
// internal：供 recommendationImageTranslationPx 的纯函数单测直接引用同一常量校验视差幅度。
internal const val RecommendationImageParallaxFraction: Float = 0.16f

/**
 * 页面纵向滚动时，推荐区**背景层**相对内容层的速度比（内容层 = 1）。
 * 背景单独一层；信息区 / 指示器 / 下方 rails 同层正常滚动；背景按 50% 错位滚动。
 */
internal const val RecommendationVerticalParallaxFactor: Float = 0.5f

/**
 * 推荐区底部 alpha 淡出起点（占 hero 高度比例）。此高度以下逐渐透明，透出固定毛玻璃页背景，
 * 避免实心渐变与下方通透区形成硬分界。纯呈现参数。
 */
internal const val RecommendationHeroBottomFadeStart: Float = 0.62f

// 左下内容三层滑入/滑出的水平行程。跟随揭示边界的错峰滑动（§六）。纯呈现参数。
private val RecommendationContentEnterTravel: Dp = 56.dp

// 内容三层（Logo/标题、信息行、简介）的错峰延迟（进度轴），同节奏依次入场（§六）。纯呈现参数。
private val RecommendationContentStaggerDelays: List<Float> = listOf(0f, 0.08f, 0.16f)

// 松手吸附判据：拖动跨过半页即提交到相邻页，否则回弹当前页（§八 归位判定）。纯呈现参数。
private const val RecommendationDragCommitFraction: Float = 0.5f

// 推荐区「离屏页」预热并发窗口（§三「合理并发上限」）。
// 依据：§三 明确要求合理并发上限；当前页/入场页由可见渲染路径直接加载，本窗口只约束「离屏页」的离屏预热，
// 避免一次性对全部离屏页发起网络预热造成带宽争抢。触发条件=离屏未终态槽位数 > 窗口；影响范围=仅离屏预热调度顺序，
// 不改变可见页加载与成功路径；可观测=每槽经 AsyncMediaImage Standard 路径自带 FailedImageRegistry 计数；可调。
// internal：供 recommendationPreloadActiveSlots 的并发窗口纯函数单测直接引用同一常量。
internal const val RecommendationPreloadConcurrency: Int = 3

// 简介固定行数：超出 ellipsis，缺失以 minLines 保留等高空行，翻页信息不跳动。纯呈现参数。
internal const val RecommendationOverviewLines: Int = 3

/** 推荐区 hero 背景模糊半径（dp）。原为调用点内联字面量 32dp，提为常量以便单变量实验引用。 */
internal const val RecommendationBackdropBlurDp: Float = 32f

// Logo 显示预算（占 hero 宽/高比例）。
// - maxHeight 给竖条/方形贴高放大（旧 0.22 竖条过小）。
// - maxWidth 专收横条：过宽会使横条在 Fit 后视觉过大；竖条/方通常先触高度上限，收宽不伤它们。
// 纯呈现参数。
internal const val RecommendationLogoMaxWidthFraction: Float = 0.36f
internal const val RecommendationLogoMaxHeightFraction: Float = 0.38f

// 渲染舞台上一页所处角色：静止当前页 / 过渡中的离场页 / 过渡中的入场页。
internal enum class RecommendationStageRole { Current, Outgoing, Incoming }

/** 驱动协程待消费的翻页意图：圆点绝对跳转优先于按钮相对步进。 */
private sealed interface RecommendationPageNav {
    data class Jump(val index: Int) : RecommendationPageNav
    data class Step(val direction: Int) : RecommendationPageNav
}

// 离屏预热的资源类型（背景优先于 Logo）。
internal enum class RecommendationPreloadImageRole { Background, Logo }

// 离屏预热队列的一个槽位（页索引 + 资源类型）。
internal data class RecommendationPreloadSlot(
    val index: Int,
    val role: RecommendationPreloadImageRole,
)

// 一次按钮/吸附过渡的定义。direction：+1=去下一页（内容左移、入场自右），-1=去上一页。
private data class RecommendationTransition(
    val fromIndex: Int,
    val toIndex: Int,
    val direction: Int,
)

// 手指按下期间的实时拖动比例（有符号 [-1,1]；<0 向左拖=前往下一页）。
private data class RecommendationDragState(val fraction: Float)

// 渲染舞台：静止（仅当前页）或过渡（离场+入场两层 + 进度 0..1）。纯数据，供纯函数派生布局。
internal sealed interface RecommendationStage {
    data class Rest(val index: Int) : RecommendationStage
    data class Transition(
        val fromIndex: Int,
        val toIndex: Int,
        val direction: Int,
        val progress: Float,
    ) : RecommendationStage
}

// 一页在舞台上的落位（页索引 + 角色 + 方向 + 进度），供渲染层逐页套用平移/裁剪/内容动画。
internal data class RecommendationStagePlacement(
    val index: Int,
    val role: RecommendationStageRole,
    val direction: Int,
    val progress: Float,
)

// 入场页背景的揭示裁剪边界（占页宽比例的左右界）。
internal data class RecommendationRevealBounds(
    val leftFraction: Float,
    val rightFraction: Float,
)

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

// ── 背景优先离屏预热：按 §三 优先级 [当前bg,当前logo,下页bg,下页logo,其余bg…,其余logo…] 预热离屏页 ──
// 已渲染页（当前页恒渲染、过渡期入场页也渲染）走渲染路径加载，这里跳过；仅约束离屏页并发窗口。
@Composable
private fun RecommendationBackgroundFirstPreloader(
    items: List<MediaItem>,
    currentIndex: Int,
    renderedIndexes: Set<Int>,
    terminalSlots: List<RecommendationPreloadSlot>,
    onSlotTerminal: (RecommendationPreloadSlot) -> Unit,
) {
    if (items.size <= 1) return
    // 预热的 Logo 变体必须与渲染侧同判据（isNeutralPageForegroundLight，ADR-0050），
    // 否则预热的是另一张、渲染时反而不命中缓存；毛玻璃关闭时等价于改动前行为。
    val preferLightLogo = isNeutralPageForegroundLight()
    val queue = remember(items, currentIndex) { recommendationPreloadQueue(items.size, currentIndex) }
    val activeSlots = recommendationPreloadActiveSlots(
        queue = queue,
        renderedIndexes = renderedIndexes,
        terminalSlots = terminalSlots.toSet(),
        concurrency = RecommendationPreloadConcurrency,
    )
    activeSlots.forEach { slot ->
        val media = items.getOrNull(slot.index) ?: return@forEach
        key(slot.index, slot.role, media.ref) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0f),
            ) {
                RecommendationSlotWarmer(
                    url = recommendationSlotUrl(media, slot.role, preferLightLogo),
                    onTerminal = { onSlotTerminal(slot) },
                )
            }
        }
    }
}

// 单资源离屏预热：先 CacheOnlyProbe 探磁盘缓存（命中即复用、零网络）；未命中转 Standard 网络加载，
// 由 AsyncMediaImage 的 FailedImageRegistry 承担重试/退避（§三 失败重试）。成功或彻底失败均标终态释放窗口（§八）。
@Composable
private fun RecommendationSlotWarmer(
    url: String?,
    onTerminal: () -> Unit,
) {
    if (url == null) {
        LaunchedEffect(Unit) { onTerminal() }
        return
    }
    // 三态：null=探测中；true=磁盘命中（复用）；false=未命中→转网络。
    var probeResult by remember(url) { mutableStateOf<Boolean?>(null) }
    var terminal by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url, terminal) { if (terminal) onTerminal() }

    when (probeResult) {
        null -> AsyncMediaImage(
            url = url,
            contentDescription = "",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            placeholderLabel = null,
            transitionPolicy = ImageTransitionPolicy.Preload,
            requestMode = ImageRequestMode.CacheOnlyProbe,
            fullSize = true,
            onSuccess = { probeResult = true; terminal = true },
            onError = { probeResult = false },
        )
        false -> AsyncMediaImage(
            url = url,
            contentDescription = "",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            placeholderLabel = null,
            transitionPolicy = ImageTransitionPolicy.Preload,
            requestMode = ImageRequestMode.Standard,
            fullSize = true,
            onSuccess = { terminal = true },
            onTerminalError = { terminal = true },
        )
        true -> Unit
    }
}

private fun recommendationSlotUrl(
    media: MediaItem,
    role: RecommendationPreloadImageRole,
    preferLightLogo: Boolean,
): String? = when (role) {
    RecommendationPreloadImageRole.Background ->
        // 与 hero 渲染同为 fullSize（原图）消费，用 fullSizeUrl 保证预热与 hero 命中同一缓存键。
        media.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.fullSizeUrl
            ?: media.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.fullSizeUrl
            ?: media.images.firstOrNull { it.kind == MediaImageKind.Primary }?.fullSizeUrl
    RecommendationPreloadImageRole.Logo -> {
        val logo = media.images.firstOrNull { it.kind == MediaImageKind.Logo }?.fullSizeUrl
        val light = media.images.firstOrNull { it.kind == MediaImageKind.LogoLight }?.fullSizeUrl
        if (preferLightLogo) (light ?: logo) else (logo ?: light)
    }
}

// 离屏预热优先级队列（§三）：近端两页（当前、下一页）背景+Logo 交替，远端页先全部背景后全部 Logo。
internal fun recommendationPreloadQueue(
    itemCount: Int,
    currentIndex: Int,
): List<RecommendationPreloadSlot> {
    if (itemCount <= 0) return emptyList()
    val order = (0 until itemCount).map { (currentIndex + it).floorMod(itemCount) }
    val nearCount = minOf(2, order.size)
    val queue = mutableListOf<RecommendationPreloadSlot>()
    for (i in 0 until nearCount) {
        queue += RecommendationPreloadSlot(order[i], RecommendationPreloadImageRole.Background)
        queue += RecommendationPreloadSlot(order[i], RecommendationPreloadImageRole.Logo)
    }
    for (i in nearCount until order.size) {
        queue += RecommendationPreloadSlot(order[i], RecommendationPreloadImageRole.Background)
    }
    for (i in nearCount until order.size) {
        queue += RecommendationPreloadSlot(order[i], RecommendationPreloadImageRole.Logo)
    }
    return queue
}

// 从优先级队列中取当前应活跃的预热槽位：跳过已渲染页与已终态槽位，取前 concurrency 个（§三 并发窗口）。
internal fun recommendationPreloadActiveSlots(
    queue: List<RecommendationPreloadSlot>,
    renderedIndexes: Set<Int>,
    terminalSlots: Set<RecommendationPreloadSlot>,
    concurrency: Int,
): List<RecommendationPreloadSlot> {
    if (concurrency <= 0) return emptyList()
    return queue.asSequence()
        .filter { it.index !in renderedIndexes }
        .filter { it !in terminalSlots }
        .take(concurrency)
        .toList()
}

// 舞台落位：静止仅当前页；过渡叠放离场（下）+入场（上）两层，共享同一进度。纯函数，供单测。
internal fun recommendationStagePlacements(
    stage: RecommendationStage,
): List<RecommendationStagePlacement> = when (stage) {
    is RecommendationStage.Rest -> listOf(
        RecommendationStagePlacement(
            index = stage.index,
            role = RecommendationStageRole.Current,
            direction = 0,
            progress = 0f,
        ),
    )
    is RecommendationStage.Transition -> {
        val progress = stage.progress.coerceIn(0f, 1f)
        // fromIndex==toIndex 仅当 itemCount<=1，而此时舞台恒为 Rest，故过渡态两页索引必不同；仍保护以防同 key
        // 双层导致 Compose 重复键崩溃（最小必要兜底，非产品限制）。
        if (stage.fromIndex == stage.toIndex) {
            listOf(
                RecommendationStagePlacement(stage.toIndex, RecommendationStageRole.Current, 0, 0f),
            )
        } else {
            listOf(
                RecommendationStagePlacement(stage.fromIndex, RecommendationStageRole.Outgoing, stage.direction, progress),
                RecommendationStagePlacement(stage.toIndex, RecommendationStageRole.Incoming, stage.direction, progress),
            )
        }
    }
}

// 视觉主导页索引（取色时机，ADR-0031 §4.3）：过渡过半即认定目标页主导，与拖动提交判据 0.5 一致。
internal fun recommendationDominantIndex(stage: RecommendationStage): Int = when (stage) {
    is RecommendationStage.Rest -> stage.index
    is RecommendationStage.Transition ->
        if (stage.progress >= RecommendationDragCommitFraction) stage.toIndex else stage.fromIndex
}

// 背景图视差位移进度（smoothstep：慢起慢收）。§五「图片慢」。恒 ≤ recommendationRevealFraction（见单测不变量）。
internal fun recommendationImageShiftFraction(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return p * p * (3f - 2f * p)
}

// 揭示遮罩推进进度：reveal(p)=1-(1-p)^k，k>1 使遮罩恒领先图片位移。§五「遮罩快」。
internal fun recommendationRevealFraction(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return 1f - (1f - p).pow(RecommendationRevealExponent)
}

// 左下内容第 i 层入场进度：在总进度上施加错峰延迟 delay 后重标定，再套用揭示曲线（跟随揭示边界，§六）。
internal fun recommendationContentRevealFraction(progress: Float, delayFraction: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    val delay = delayFraction.coerceIn(0f, 0.99f)
    if (p <= delay) return 0f
    val rescaled = (p - delay) / (1f - delay)
    return recommendationRevealFraction(rescaled)
}

// 背景图水平视差位移（像素，有符号）：入场页从来向侧收敛到 0，离场页朝反向缓慢漂移；单侧位移使露边恒被裁剪或覆盖。
internal fun recommendationImageTranslationPx(
    role: RecommendationStageRole,
    direction: Int,
    progress: Float,
    pageWidthPx: Float,
): Float {
    if (pageWidthPx <= 0f) return 0f
    val parallax = RecommendationImageParallaxFraction * pageWidthPx
    val shift = recommendationImageShiftFraction(progress)
    return when (role) {
        RecommendationStageRole.Current -> 0f
        RecommendationStageRole.Outgoing -> -direction * parallax * shift
        RecommendationStageRole.Incoming -> direction * parallax * (1f - shift)
    }
}

// 入场页背景揭示裁剪边界：direction>=0（去下页）从右向左揭示 [1-reveal,1]；否则从左向右揭示 [0,reveal]。
internal fun recommendationIncomingRevealBounds(
    direction: Int,
    progress: Float,
): RecommendationRevealBounds {
    val reveal = recommendationRevealFraction(progress).coerceIn(0f, 1f)
    return if (direction >= 0) {
        RecommendationRevealBounds(leftFraction = 1f - reveal, rightFraction = 1f)
    } else {
        RecommendationRevealBounds(leftFraction = 0f, rightFraction = reveal)
    }
}

// 左下内容第 i 层水平位移（像素）：入场跟随错峰揭示从来向侧滑入到 0；离场按 smoothstep 朝反向滑出。
internal fun recommendationContentTranslationPx(
    role: RecommendationStageRole,
    direction: Int,
    progress: Float,
    layerIndex: Int,
    travelPx: Float,
): Float = when (role) {
    RecommendationStageRole.Current -> 0f
    RecommendationStageRole.Incoming -> {
        val delay = RecommendationContentStaggerDelays.getOrElse(layerIndex) {
            RecommendationContentStaggerDelays.lastOrNull() ?: 0f
        }
        val enter = recommendationContentRevealFraction(progress, delay)
        direction * travelPx * (1f - enter)
    }
    RecommendationStageRole.Outgoing -> -direction * travelPx * recommendationImageShiftFraction(progress)
}

// 左下内容第 i 层不透明度：入场随错峰揭示 0→1，离场随 smoothstep 1→0，交叉淡入淡出避免重影（§六）。
internal fun recommendationContentAlpha(
    role: RecommendationStageRole,
    progress: Float,
    layerIndex: Int,
): Float = when (role) {
    RecommendationStageRole.Current -> 1f
    RecommendationStageRole.Incoming -> {
        val delay = RecommendationContentStaggerDelays.getOrElse(layerIndex) {
            RecommendationContentStaggerDelays.lastOrNull() ?: 0f
        }
        recommendationContentRevealFraction(progress, delay).coerceIn(0f, 1f)
    }
    RecommendationStageRole.Outgoing -> (1f - recommendationImageShiftFraction(progress)).coerceIn(0f, 1f)
}

// 松手吸附/回弹时长：按剩余行程等比缩放全程时长（松手越接近目标收尾越短，视觉连续）。非固定阈值。
internal fun recommendationSettleDurationMillis(
    magnitude: Float,
    complete: Boolean,
    fullDurationMillis: Int,
): Int {
    val remaining = (if (complete) 1f - magnitude else magnitude).coerceIn(0f, 1f)
    // coerceAtLeast(1)：tween 时长须为正，remaining≈0 时退化为 1ms（≈即时），属退化输入保护而非产品限制。
    return (fullDurationMillis * remaining).roundToInt().coerceAtLeast(1)
}

// 信息行文案：评分 · 年份 · 剧集/电影 · 流派 · 分级。缺失字段不加入，joinToString 只在相邻存在项间插分隔符，
// 天然满足「缺字段不产生分隔符/双分隔符」（§六）。流派有多项时作为同一字段段内连接（不拆成多个 · 段）。
// 新增用户可见文案经 AppDisplayLanguage 分支（i18n）。
@Composable
internal fun recommendationMetaLine(media: MediaItem): String = formatRecommendationMetaLine(
    media = media,
    typeLabel = if (media.type != MediaType.Unknown) media.type.toMediaCardTypeLabel() else null,
    genreSeparator = appStringResource(AppStrings.common_list_separator),
)

internal fun formatRecommendationMetaLine(
    media: MediaItem,
    typeLabel: String?,
    genreSeparator: String,
): String {
    val parts = buildList {
        media.communityRating?.let { add("★ ${LocaleFormatters.formatRating(it)}") }
        media.productionYear?.let { add(it.toString()) }
        typeLabel?.takeIf { it.isNotEmpty() }?.let { add(it) }
        media.genres
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .takeIf { it.isNotEmpty() }
            ?.let { add(it.joinToString(genreSeparator)) }
        media.contentRating?.takeIf { it.isNotBlank() }?.let { add(it) }
    }
    return parts.joinToString("  ·  ")
}

/**
 * Logo 最大显示预算（横条/竖条/方形共用上限，非强制铺满）。
 * 实际绘制用 sizeIn(max) + Fit：竖条贴 maxHeight、横条贴 maxWidth、方形贴较短边；
 * maxWidth 刻意小于旧宽预算，避免横条在宽槽内被 Fit 撑得过大。
 */
internal data class RecommendationLogoBounds(
    val maxWidth: Dp,
    val maxHeight: Dp,
)

internal fun recommendationLogoBounds(heroWidth: Dp, heroHeight: Dp): RecommendationLogoBounds =
    RecommendationLogoBounds(
        maxWidth = heroWidth * RecommendationLogoMaxWidthFraction,
        maxHeight = heroHeight * RecommendationLogoMaxHeightFraction,
    )

/**
 * 循环推荐页上从 [from] 到 [to] 的最短环向方向：`+1` 前进、`-1` 后退。
 * 等距时取前进（与按钮「下一页」一致）。
 */
internal fun recommendationShortestPageDirection(from: Int, to: Int, count: Int): Int {
    if (count <= 1 || from == to) return 1
    val forward = (to - from).floorMod(count)
    val backward = (from - to).floorMod(count)
    return if (forward <= backward) 1 else -1
}

internal fun recommendationVisibleResourcesReady(
    primaryTerminal: Boolean,
    logoTerminal: Boolean,
): Boolean = primaryTerminal && logoTerminal

private fun Int.floorMod(modulus: Int): Int = ((this % modulus) + modulus) % modulus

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
                    // 常态透明底板，仅悬停/焦点高亮（避免毛玻璃页上常亮选中态）。
                    color = Color.Transparent,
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

/**
 * rail 位置的等高占位（ADR-0062）：用于「本媒体库没有内容」与「加载失败且本地也没有内容」两种情形。
 *
 * **高度不写死 dp**，而是用与真实卡片**完全相同的构成**搭出来：
 * `cardHighlightPadding` + 图片区 [imageHeight] + 标题行（[titleStyle]，1 行）+ 副标题行（`bodySmall`，1 行）
 * + `cardHighlightPadding`。真实卡片（[LibraryMediaPosterCard] / [ContinueWatchingCard]）就是这么叠的，
 * 故三种状态（有内容 / 空 / 失败）行高天然一致，进出这些状态时页面不跳变。
 *
 * 之所以不能写死一个总高：标题/副标题行高来自字体度量，随主题字体与显示密度变化，
 * 写死必然与真实卡片错位——那正是本次要修掉的跳变。
 *
 * 两行文本占位用 `" "`（而非省略）：与 [ContinueWatchingCard] 副标题「始终占位」同一手法，
 * 保证无论真实卡片是否有副标题，占位高度都对得上。
 */
@Composable
private fun LibraryRailPlaceholder(
    message: String,
    contentPadding: PaddingValues,
    cardWidth: Dp,
    imageHeight: Dp,
    titleStyle: TextStyle,
) {
    Row(modifier = Modifier.fillMaxWidth().padding(contentPadding)) {
        Column(modifier = Modifier.padding(cardHighlightPadding).width(cardWidth)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(imageHeight)
                    .clip(RoundedCornerShape(cornerRadiusM))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(horizontal = spacingS)
                        .statusLiveRegion(StatusLiveRegionRole.Status),
                )
            }
            // 以下两行只为对齐真实卡片的文字区高度，不承载信息。
            Text(
                text = " ",
                style = titleStyle,
                maxLines = 1,
                modifier = Modifier.padding(top = spacingXS).fillMaxWidth(),
            )
            Text(
                text = " ",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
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
                LibraryMediaPosterCard(
                    media = media,
                    onClick = { onMediaClick(media.ref) },
                    loadImage = imageLoadKey in loadState.imageLoadKeys,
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
                    // 常态透明底板，仅悬停/焦点高亮（避免毛玻璃页上常亮选中态）。
                    color = Color.Transparent,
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
                            // 库入口卡的条目名，与同页海报卡 / 继续观看卡主标题同口径（见 cardTitleFontWeight）。
                            fontWeight = cardTitleFontWeight,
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
private const val CATEGORY_RAIL_UNIT_KEY = "library-categories"
private const val WATCH_HISTORY_RAIL_UNIT_KEY = "watch-history"

// ── 顶停推荐区高度：推荐 + 分类版式预留 ≈ 视口；短窗触底后下方 rail 移出 ──────────────

/**
 * 顶停时推荐区下方为「媒体库分类」预留的版式高度估算。
 *
 * **不** `onGloballyPositioned` 测量 CategoryRail，也**不**把推荐高度绑定到该行实际 measure：
 * 仅用与当前分类 item 结构对齐的 token 量级，使常规窗口下分类行刚好落在视口下沿附近。
 * 分类行仍按自身内容自然高度布局；预留只影响推荐区目标高度。
 *
 * 组成量级（与 LibraryContent 分类 item 对齐，非强制布局约束）：
 * LazyColumn item 间距 + 标题区外/内边距 + titleLarge 单行 + Spacer + 分类卡（图 100 + 名 + highlight）。
 */
internal val LibraryCategoryViewportReserve: Dp =
    spacingS + // LazyColumn spacedBy(recommendation → category)
        8.dp + // SectionHeader 外层 top padding（LibraryContent）
        spacingM + // SectionHeader 内部 top
        28.dp + // titleLarge 单行约高
        spacingXS + // SectionHeader 内部 bottom
        spacingS + // 标题与 rail 间距
        cardHighlightPadding * 2 + // YanamixHighlightableCard contentPadding
        100.dp + // 分类卡图片高
        spacingS + // 库名 top padding
        20.dp // titleSmall 单行约高

// ── 短窗触底：大窗 fill；到达最小窗前明显触底；最小高度时必触底 ──────────────

/**
 * 桌面最小窗口高度，与 `app/desktop` `DesktopMinimumWindowDpSize.height`（480.dp）对齐。
 * **产品要求：到达该最小高度时推荐区必须已触底**（推荐粘住下限，分类/下方 rail 可被顶出）。
 */
internal val LibraryDesktopMinWindowHeight: Dp = 480.dp

/**
 * 桌面标题栏控件高度，与 `YanamixDesktopWindowControlHeight` /
 * `DesktopWindowChromeContentTopPadding`（32.dp）对齐。
 */
internal val LibraryDesktopChromeTopPadding: Dp = 32.dp

/**
 * 桌面最小窗下媒体库内容区高度估计 = 最小窗高 − chrome 顶垫。
 * 内容区可能等于或略小于窗高；触底判定对两者都要求在最小态必触底。
 */
internal val LibraryDesktopMinContentHeightEstimate: Dp =
    LibraryDesktopMinWindowHeight - LibraryDesktopChromeTopPadding

/**
 * 触底提前量（相对桌面最小窗高）。越大则缩窗时越早进入触底区。
 *
 * 取 **≥ [LibraryCategoryViewportReserve]**：最小窗时
 * `viewport − absoluteMin = reserve − headroom ≤ 0`，分类预留带在缩到最小前被**逐渐**顶完，
 * 不会只剩半截 SectionHeader 标题挂在底部。
 * 仍靠粘住 absoluteMin + 缩窗实现，**禁止**把推荐一次性改成铺满视口。
 *
 * 触底起始视口 ≈ minWindow + headroom（约 480+216=696.dp）。
 */
internal val LibraryRecommendationFloorHeadroom: Dp = LibraryCategoryViewportReserve

/**
 * 推荐区触底粘住高度（固定下限，**不**随视口同比缩小）。
 *
 * 公式：`minWindow − categoryReserve + headroom`
 * - 大窗：`fill = viewport − reserve ≥ absoluteMin` → 用 fill（推荐+分类占满 Y）
 * - 触底区：`fill < absoluteMin` → 推荐**粘住**本值；继续缩窗时视口变矮、粘住高度不变，
 *   分类与下方 rail **逐渐**从底部移出
 * - 最小窗：必触底；在 headroom ≥ reserve 时底部预留带被逐渐顶尽
 *
 * **禁止**用「推荐高度 = 视口」藏标题残片（会满屏跳变，违背逐渐触底）。
 */
internal val LibraryRecommendationAbsoluteMinHeight: Dp =
    (LibraryDesktopMinWindowHeight - LibraryCategoryViewportReserve + LibraryRecommendationFloorHeadroom)
        .coerceAtLeast(200.dp)

/**
 * 触底起始视口高度（内容区）。`viewport &lt; 此值` 时 [libraryRecommendationFloorActive] 为 true。
 * = absoluteMin + categoryReserve = minWindow + headroom。
 */
internal val LibraryRecommendationFloorStartViewport: Dp =
    LibraryRecommendationAbsoluteMinHeight + LibraryCategoryViewportReserve

/**
 * 媒体库顶停时推荐区目标高度。
 *
 * - **大窗**（未触底）：`viewport − categoryReserve`，推荐+分类版式占满 Y。
 * - **触底区**（`fill &lt; absoluteMin`，含最小窗）：推荐粘住 [LibraryRecommendationAbsoluteMinHeight]
 *   （再 `coerceAtMost(viewport)`）；缩窗过程中下方内容逐渐移出可视区。
 * - 不在触底时把推荐设为铺满视口。
 */
internal fun libraryTopPinnedRecommendationHeight(
    viewportHeight: Dp,
    categoryReserve: Dp,
    absoluteMin: Dp = LibraryRecommendationAbsoluteMinHeight,
): Dp {
    if (viewportHeight <= 0.dp) return absoluteMin
    val fillToCategory = (viewportHeight - categoryReserve).coerceAtLeast(0.dp)
    // 逐渐触底：fill 不足时粘住 absoluteMin；视口继续变矮时由 coerceAtMost 跟着封顶，
    // 下方 rail 随窗口缩小逐渐移出（禁止改为 return viewportHeight 的满屏跳变）。
    return maxOf(fillToCategory, absoluteMin).coerceAtMost(viewportHeight)
}

/**
 * 短窗触底是否生效。供单测；UI 不直接分支。
 * 桌面最小窗 / 最小内容区估计下必须为 true。
 */
internal fun libraryRecommendationFloorActive(
    viewportHeight: Dp,
    categoryReserve: Dp,
    absoluteMin: Dp = LibraryRecommendationAbsoluteMinHeight,
): Boolean =
    viewportHeight > 0.dp &&
        (viewportHeight - categoryReserve) < absoluteMin

/**
 * 推荐 hero 已被列表滚过的像素（内容层位移，≥0）。
 * [visibleItems] 为 `(key, offset)`；offset 为 Lazy 项相对视口顶的偏移（滚出上方为负）。
 */
internal fun recommendationHeroScrollPx(
    visibleItems: List<Pair<Any?, Int>>,
    firstVisibleItemIndex: Int,
    recommendationKey: String,
    pagerHeightPx: Int,
): Float {
    val item = visibleItems.firstOrNull { it.first == recommendationKey }
    return when {
        item != null -> (-item.second).coerceAtLeast(0).toFloat()
        firstVisibleItemIndex > 0 -> pagerHeightPx.toFloat().coerceAtLeast(0f)
        else -> 0f
    }
}

/**
 * 背景层相对 hero 容器的纵向 translationY。
 * 内容层随列表上移 [heroScrollPx]；背景再加本位移 → 净速度 = factor（默认 50%）。
 */
internal fun recommendationBackgroundParallaxTranslationY(
    heroScrollPx: Float,
    factor: Float = RecommendationVerticalParallaxFactor,
): Float = heroScrollPx.coerceAtLeast(0f) * factor

/**
 * 推荐页 / 整页毛玻璃背景共用图源选择：Backdrop > Thumbnail > Primary。
 * 与 [RecommendationPageBackground] 一致，保证整页背景与当前推荐页同图。
 */
internal fun recommendationPageBackdropUrl(media: MediaItem): String? =
    media.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.fullSizeUrl
        ?: media.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.fullSizeUrl
        ?: media.images.firstOrNull { it.kind == MediaImageKind.Primary }?.fullSizeUrl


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

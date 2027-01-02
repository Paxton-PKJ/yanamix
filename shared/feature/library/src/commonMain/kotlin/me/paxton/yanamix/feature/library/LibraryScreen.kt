package me.paxton.yanamix.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.Image
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import me.paxton.yanamix.ui.foundation.image.LocalImageIdentityRevision
import me.paxton.yanamix.ui.foundation.image.rememberImagePreloadExecutor
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXXL
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.asString

// 进页面时缓存命中的加载态抑制：Holder `_state` 初值是 Loading 且 load() 是协程，于是即便数据全部
// 命中本地缓存（SQLite，零网络），首帧仍会渲染一次转圈。150ms 内完成的加载不该闪指示器。
private val PageEntryLoadingIndicatorDelay = 150.milliseconds

private const val RECOMMENDATION_CONTAINER_KEY = "library-recommendation"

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

    val topInset = contentPadding.calculateTopPadding()
    val badgeTopPadding = if (topAnchor > 0.dp) topAnchor else topInset + spacingS

    // ADR-0062 v1.1（缺陷二）：Content 与 Partial **必须共用同一个调用点**。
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
                is LibraryUiState.Error -> ErrorState(
                    message = state.error?.let { presentDomainError(it, LocalAppDisplayLanguage.current) }
                        ?: state.messageText?.asString()
                        ?: presentDomainError(DomainError.ExternalFailure(""), LocalAppDisplayLanguage.current),
                    onRetry = onRetry,
                )
                is LibraryUiState.Empty -> EmptyState(message = appStringResource(AppStrings.library_empty))
                is LibraryUiState.Content, is LibraryUiState.Partial -> Unit
            }
        }

        if (state is LibraryUiState.Content || state is LibraryUiState.Partial || state is LibraryUiState.Empty) {
            ServerBadge(
                server = server,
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
                onCategorySheetDismiss()
            },
        )
    }
}

private data class LibraryContentSnapshot(
    val latestItems: List<MediaItem>,
    val watchHistoryItems: List<MediaItem>,
    val sections: List<LibrarySection>,
    val errors: List<LibraryLoadFailure>,
    val isRefreshing: Boolean,
)

@Composable
private fun LibraryContent(
    modifier: Modifier = Modifier,
    latestItems: List<MediaItem>,
    watchHistoryItems: List<MediaItem>,
    sections: List<LibrarySection>,
    onMediaClick: (MediaRef) -> Unit,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    onLibraryClick: (LibrarySummary) -> Unit,
    onManageCategories: () -> Unit,
    onSectionRetry: (() -> Unit)? = null,
    watchHistoryFailed: Boolean = false,
    contentPadding: PaddingValues,
    frostedPageBackgroundEnabled: Boolean,
    onPageBackdropChange: (String?) -> Unit,
    onCurrentIndexChanged: (Int) -> Unit,
    onCurrentPagePrimaryLoaded: ((Image) -> Unit)?,
    isRefreshing: Boolean,
) {
    val layoutDirection = LocalLayoutDirection.current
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
    val warmUnits = rememberLibraryWarmUnits(sections = sections, watchHistoryItems = watchHistoryItems)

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
        warmLedger.value = if (successful) {
            warmLedger.value.markSuccess(requestKey)
        } else {
            warmLedger.value.markFailure(requestKey)
        }
    }

    var pageBackdropDominantIndex by rememberSaveable { mutableIntStateOf(0) }
    val pageBackdropUrl = remember(latestItems, pageBackdropDominantIndex) {
        latestItems.getOrNull(pageBackdropDominantIndex)?.let(::recommendationPageBackdropUrl)
    }
    LaunchedEffect(pageBackdropUrl, frostedPageBackgroundEnabled) {
        onPageBackdropChange(if (frostedPageBackgroundEnabled) pageBackdropUrl else null)
    }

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
        pageBackdropDominantIndex = pageBackdropDominantIndex.coerceIn(0, latestItems.lastIndex)
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val pagerHeight = libraryTopPinnedRecommendationHeight(
            viewportHeight = maxHeight,
            categoryReserve = if (sections.isNotEmpty()) LibraryCategoryViewportReserve else 0.dp,
        )
        val sectionTitleStyle = MaterialTheme.typography.titleLarge
        val sectionTitleColor = readableOnPageBackground(MaterialTheme.colorScheme.onSurface)
        val placeholderStrings = libraryRailPlaceholderStrings()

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
            contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
            verticalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            item(key = RECOMMENDATION_CONTAINER_KEY) {
                if (latestItems.isNotEmpty()) {
                    RecommendationPager(
                        items = latestItems,
                        onMediaClick = onMediaClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(pagerHeight),
                        initialIndex = recommendationPageIndex.coerceIn(
                            0,
                            (latestItems.size - 1).coerceAtLeast(0),
                        ),
                        verticalParallaxScrollPx = heroScrollPxProvider,
                        frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                        onCurrentIndexChanged = { index ->
                            recommendationPageIndex = index
                            recommendationPageMediaId = latestItems.getOrNull(index)?.ref?.mediaId?.value
                            onCurrentIndexChanged(index)
                        },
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

            if (sections.isNotEmpty()) {
                item(key = CATEGORY_RAIL_UNIT_KEY) {
                    LibraryCategorySection(
                        sections = sections,
                        sectionTitleStyle = sectionTitleStyle,
                        sectionTitleColor = sectionTitleColor,
                        startInset = startInset,
                        endInset = endInset,
                        onManageCategories = onManageCategories,
                        onLibraryClick = onLibraryClick,
                        onVisibleRequestsChanged = { visibleRequestsByUnit[CATEGORY_RAIL_UNIT_KEY] = it },
                        onVisibleRequestResult = ::reportVisibleResult,
                    )
                }
            }

            val watchHistoryDegradedWithoutContent = watchHistoryFailed && watchHistoryItems.isEmpty()
            if (watchHistoryItems.isNotEmpty() || watchHistoryDegradedWithoutContent) {
                item(key = WATCH_HISTORY_RAIL_UNIT_KEY) {
                    LibraryWatchHistorySection(
                        watchHistoryItems = watchHistoryItems,
                        watchHistoryFailed = watchHistoryFailed,
                        isRefreshing = isRefreshing,
                        sectionTitleStyle = sectionTitleStyle,
                        sectionTitleColor = sectionTitleColor,
                        placeholderStrings = placeholderStrings,
                        startInset = startInset,
                        endInset = endInset,
                        onWatchHistoryClick = onWatchHistoryClick,
                        onSectionRetry = onSectionRetry,
                        onVisibleRequestsChanged = { visibleRequestsByUnit[WATCH_HISTORY_RAIL_UNIT_KEY] = it },
                        onVisibleRequestResult = ::reportVisibleResult,
                        modifier = Modifier.animateItem(),
                    )
                }
            }

            items(
                count = sections.size,
                key = { mediaRailUnitKey(sections[it].library.id.value) },
            ) { index ->
                val section = sections[index]
                LibraryMediaSection(
                    section = section,
                    isRefreshing = isRefreshing,
                    sectionTitleStyle = sectionTitleStyle,
                    sectionTitleColor = sectionTitleColor,
                    placeholderStrings = placeholderStrings,
                    startInset = startInset,
                    endInset = endInset,
                    onLibraryClick = onLibraryClick,
                    onMediaClick = onMediaClick,
                    onSectionRetry = onSectionRetry,
                    onVisibleRequestsChanged = {
                        visibleRequestsByUnit[mediaRailUnitKey(section.library.id.value)] = it
                    },
                    onVisibleRequestResult = ::reportVisibleResult,
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

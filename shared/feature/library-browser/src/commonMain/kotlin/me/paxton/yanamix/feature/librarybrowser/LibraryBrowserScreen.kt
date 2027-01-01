package me.paxton.yanamix.feature.librarybrowser

import androidx.compose.animation.AnimatedContent
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items as lazyListItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreRef
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.Tag
import me.paxton.yanamix.domain.media.TagRef
import me.paxton.yanamix.ui.foundation.accessibility.DebouncedStatusRegion
import me.paxton.yanamix.ui.foundation.accessibility.DefaultStatusDebounceMillis
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.component.ContinueWatchingCard
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.adaptive.LocalAdaptiveLayoutSpec
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCard
import me.paxton.yanamix.ui.foundation.component.adaptiveLibraryMediaPosterCardMinCellWidth
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyleSheet
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterSheet
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import me.paxton.yanamix.ui.foundation.component.MediaPosterBadges
import me.paxton.yanamix.ui.foundation.component.MediaPosterImage
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixList
import me.paxton.yanamix.ui.foundation.component.YanamixMediaGrid
import me.paxton.yanamix.ui.foundation.component.YanamixModalSheet
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.component.toMediaItemFilterOptions
import me.paxton.yanamix.ui.foundation.component.yanamixFocusRing
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.media.episodeCountIfSeriesOrSeason
import me.paxton.yanamix.ui.foundation.media.imageUrl
import me.paxton.yanamix.ui.foundation.media.libraryMediaCardSubtitle
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryCardDisplay
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryNavigation
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.cardHighlightShadow
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardImageHeight
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardWidth
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.foundation.theme.spacingXXL
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.ui.strings.AppPlurals
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.resolveAppPluralString

// 进页面时缓存命中的加载态抑制：Holder `_state` 初值是 Loading 且 load() 是协程，于是即便数据全部
// 命中本地缓存（SQLite，零网络），首帧仍会渲染一次转圈。150ms 内完成的加载不该闪指示器。
// 沿用 ServerManagementScreen 已有的同类约定与同一数值（见 ServerManagementLoadingIndicatorDelay）——
// 这不是新造阈值。**只延迟视觉指示器**：数据加载、错误与超时语义完全不变，慢加载照常显示转圈。
private val PageEntryLoadingIndicatorDelay = 150.milliseconds

@Composable
fun LibraryBrowserScreen(
    state: LibraryBrowserUiState,
    onTabSelected: (LibraryBrowserTab) -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    onGenreClick: (GenreRef) -> Unit,
    onTagClick: (TagRef) -> Unit,
    onFolderClick: (MediaRef, String) -> Unit,
    onDisplayStyleChange: (MediaCardDisplayStyle) -> Unit,
    onFilterChange: (MediaItemFilterState) -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val strings = libraryBrowserStrings()
    when (state) {
        is LibraryBrowserUiState.Loading -> LoadingState(message = strings.loading, visibilityDelay = PageEntryLoadingIndicatorDelay)
        is LibraryBrowserUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is LibraryBrowserUiState.Content -> YanamixRefreshablePage(
            isRefreshing = state.content.isRefreshing,
            onRefresh = onRefresh,
            showOverlayButton = false,
        ) {
            LibraryBrowserBody(
                content = state.content,
                strings = strings,
                onTabSelected = onTabSelected,
                onMediaClick = onMediaClick,
                onWatchHistoryClick = onWatchHistoryClick,
                onGenreClick = onGenreClick,
                onTagClick = onTagClick,
                onFolderClick = onFolderClick,
                onDisplayStyleChange = onDisplayStyleChange,
                onFilterChange = onFilterChange,
                contentPadding = contentPadding,
            )
        }
    }
}

@Composable
fun MediaListScreen(
    state: MediaListUiState,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onDisplayStyleChange: (MediaCardDisplayStyle) -> Unit = {},
    onFilterChange: (MediaItemFilterState) -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val strings = libraryBrowserStrings()
    when (state) {
        is MediaListUiState.Loading -> LoadingState(message = strings.loading, visibilityDelay = PageEntryLoadingIndicatorDelay)
        is MediaListUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is MediaListUiState.Content -> YanamixRefreshablePage(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            showOverlayButton = false,
        ) {
            MediaListContent(
                items = state.items,
                displayStyle = state.displayStyle,
                filter = state.filter,
                strings = strings,
                onMediaClick = onMediaClick,
                onDisplayStyleChange = onDisplayStyleChange,
                onFilterChange = onFilterChange,
                contentPadding = contentPadding,
            )
        }
    }
}

@Composable
private fun LibraryBrowserBody(
    content: LibraryBrowserContent,
    strings: LibraryBrowserStrings,
    onTabSelected: (LibraryBrowserTab) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    onGenreClick: (GenreRef) -> Unit,
    onTagClick: (TagRef) -> Unit,
    onFolderClick: (MediaRef, String) -> Unit,
    onDisplayStyleChange: (MediaCardDisplayStyle) -> Unit,
    onFilterChange: (MediaItemFilterState) -> Unit,
    contentPadding: PaddingValues,
) {
    val layoutDirection = LocalLayoutDirection.current
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val topInset = contentPadding.calculateTopPadding()
    val bottomInset = contentPadding.calculateBottomPadding()
    val showToolbar = content.selectedTab == LibraryBrowserTab.All ||
        content.selectedTab == LibraryBrowserTab.Favorites
    val filteredAll = remember(content.allItems, content.filter) {
        content.allItems.orEmpty().applyBrowserFilter(content.filter)
    }
    val filteredFavorites = remember(content.favorites, content.filter) {
        content.favorites.orEmpty().applyBrowserFilter(content.filter)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = startInset + spacingL,
                top = topInset + spacingS,
                end = endInset + spacingL,
            ),
    ) {
        LibraryBrowserTabRow(
            selected = content.selectedTab,
            strings = strings,
            onTabSelected = onTabSelected,
        )
        if (showToolbar) {
            val sourceItems = when (content.selectedTab) {
                LibraryBrowserTab.All -> content.allItems.orEmpty()
                LibraryBrowserTab.Favorites -> content.favorites.orEmpty()
                LibraryBrowserTab.ContinueWatching,
                LibraryBrowserTab.Genres,
                LibraryBrowserTab.Tags,
                LibraryBrowserTab.BoxSets,
                LibraryBrowserTab.Folders,
                -> emptyList()
            }
            val resultCount = when (content.selectedTab) {
                LibraryBrowserTab.All -> filteredAll.size
                LibraryBrowserTab.Favorites -> filteredFavorites.size
                LibraryBrowserTab.ContinueWatching,
                LibraryBrowserTab.Genres,
                LibraryBrowserTab.Tags,
                LibraryBrowserTab.BoxSets,
                LibraryBrowserTab.Folders,
                -> 0
            }
            LibraryBrowserToolbar(
                resultCount = resultCount,
                strings = strings,
                filter = content.filter,
                displayStyle = content.displayStyle,
                sourceItems = sourceItems,
                showPlaybackFilter = content.selectedTab == LibraryBrowserTab.Favorites,
                onFilterChange = onFilterChange,
                onDisplayStyleChange = onDisplayStyleChange,
            )
        } else {
            Spacer(Modifier.height(spacingM))
        }

        // 标签页内容切换：按标签相对顺序左右滑动（右移 = 新页从右入、旧页向左出）。
        AnimatedContent(
            targetState = content.selectedTab,
            transitionSpec = {
                val forward = targetState.ordinal > initialState.ordinal
                if (forward) {
                    slideInHorizontally { it } togetherWith slideOutHorizontally { -it }
                } else {
                    slideInHorizontally { -it } togetherWith slideOutHorizontally { it }
                }
            },
            modifier = Modifier.fillMaxSize().weight(1f),
            label = "libraryBrowserTabContent",
        ) { selectedTab ->
            if (content.loadingTab == selectedTab) {
                LoadingState(message = strings.loading, visibilityDelay = PageEntryLoadingIndicatorDelay)
                return@AnimatedContent
            }
            when (selectedTab) {
                LibraryBrowserTab.All -> StyledMediaItems(
                    items = filteredAll,
                    displayStyle = content.displayStyle,
                    emptyMessage = strings.emptyAll,
                    bottomInset = bottomInset,
                    onMediaClick = onMediaClick,
                )
                LibraryBrowserTab.ContinueWatching -> ContinueWatchingGrid(
                    items = content.continueWatching.orEmpty(),
                    emptyMessage = strings.emptyContinue,
                    bottomInset = bottomInset,
                    onWatchHistoryClick = onWatchHistoryClick,
                )
                LibraryBrowserTab.Favorites -> StyledMediaItems(
                    items = filteredFavorites,
                    displayStyle = content.displayStyle,
                    emptyMessage = strings.emptyFavorites,
                    bottomInset = bottomInset,
                    onMediaClick = onMediaClick,
                )
                LibraryBrowserTab.Genres -> GenreGrid(
                    genres = content.genres.orEmpty(),
                    emptyMessage = strings.emptyGenres,
                    bottomInset = bottomInset,
                    onGenreClick = onGenreClick,
                )
                LibraryBrowserTab.Tags -> TagGrid(
                    tags = content.tags.orEmpty(),
                    emptyMessage = strings.emptyTags,
                    bottomInset = bottomInset,
                    onTagClick = onTagClick,
                )
                LibraryBrowserTab.BoxSets -> MediaGrid(
                    items = content.boxSets.orEmpty(),
                    emptyMessage = strings.emptyBoxSets,
                    bottomInset = bottomInset,
                    onMediaClick = onMediaClick,
                )
                LibraryBrowserTab.Folders -> FolderGrid(
                    folders = content.folders.orEmpty(),
                    emptyMessage = strings.emptyFolders,
                    bottomInset = bottomInset,
                    onFolderClick = onFolderClick,
                )
            }
        }
    }
}

/**
 * 库浏览标签指示器：靠左横滑；悬停/焦点半透明阴影高亮；选中项底部横线指示。
 */
@Composable
private fun LibraryBrowserTabRow(
    selected: LibraryBrowserTab,
    strings: LibraryBrowserStrings,
    onTabSelected: (LibraryBrowserTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(spacingS),
        verticalAlignment = Alignment.Bottom,
    ) {
        LibraryBrowserTab.entries.forEach { tab ->
            LibraryBrowserTabLabel(
                label = strings.tabLabel(tab),
                selected = tab == selected,
                onClick = { onTabSelected(tab) },
            )
        }
    }
    HorizontalDivider(
        modifier = Modifier.fillMaxWidth().padding(top = 0.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    )
}

@Composable
internal fun LibraryBrowserTabLabel(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isPressed by interactionSource.collectIsPressedAsState()
    val highlighted = isHovered || isPressed
    val shape = RoundedCornerShape(spacingXS)
    val plate = when {
        highlighted -> MaterialTheme.colorScheme.cardHighlightShadow
        else -> Color.Transparent
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(plate, shape)
            .yanamixFocusRing(
                focused = isFocused,
                shape = shape,
                inset = true,
            )
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = spacingS, vertical = spacingS),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(spacingXS))
        Box(
            modifier = Modifier
                .height(2.dp)
                .width(28.dp)
                .background(
                    if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                    RoundedCornerShape(1.dp),
                ),
        )
    }
}

internal const val LibraryBrowserCountLiveRegionTag = "library-browser-count-live-region"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryBrowserToolbar(
    resultCount: Int,
    strings: LibraryBrowserStrings,
    filter: MediaItemFilterState,
    displayStyle: MediaCardDisplayStyle,
    sourceItems: List<MediaItem>,
    showPlaybackFilter: Boolean,
    onFilterChange: (MediaItemFilterState) -> Unit,
    onDisplayStyleChange: (MediaCardDisplayStyle) -> Unit,
) {
    var filterOpen by remember { mutableStateOf(false) }
    var displayOpen by remember { mutableStateOf(false) }
    val resultCountText = strings.resultCount(resultCount)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = spacingS),
        horizontalArrangement = Arrangement.spacedBy(spacingS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f)) {
            Text(
                text = resultCountText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DebouncedStatusRegion(
                message = resultCountText,
                role = StatusLiveRegionRole.Status,
                debounceMillis = DefaultStatusDebounceMillis,
                modifier = Modifier.testTag(LibraryBrowserCountLiveRegionTag),
            )
        }
        YanamixIconButton(
            onClick = { filterOpen = true },
            contentDescription = strings.filter,
        ) {
            Icon(Icons.Filled.FilterList, contentDescription = null)
        }
        YanamixIconButton(
            onClick = { displayOpen = true },
            contentDescription = strings.display,
        ) {
            Icon(Icons.Filled.ViewAgenda, contentDescription = null)
        }
    }
    // 筛选 / 样式弹窗：直接复用 foundation 中与收藏页同构的 sheet 组件。
    if (filterOpen) {
        val filterOptions = remember(sourceItems) { sourceItems.toMediaItemFilterOptions() }
        YanamixModalSheet(onDismissRequest = { filterOpen = false }) {
            MediaItemFilterSheet(
                filter = filter,
                options = filterOptions,
                onApply = onFilterChange,
                onConfirm = { filterOpen = false },
                showPlaybackFilter = showPlaybackFilter,
            )
        }
    }
    if (displayOpen) {
        YanamixModalSheet(onDismissRequest = { displayOpen = false }) {
            MediaCardDisplayStyleSheet(
                selected = displayStyle,
                onSelect = {
                    onDisplayStyleChange(it)
                    displayOpen = false
                },
            )
        }
    }
}

/**
 * 全部 / 收藏的四种展示样式：与根路径收藏页 [FavoritesResultList] 对齐
 * （列表 / 媒体卡片 2:3 / 背景横版 16:9 / 横幅 4:1 + 图种回退 + 角标）。
 */
@Composable
private fun StyledMediaItems(
    items: List<MediaItem>,
    displayStyle: MediaCardDisplayStyle,
    emptyMessage: String,
    bottomInset: androidx.compose.ui.unit.Dp,
    onMediaClick: (MediaRef) -> Unit,
) {
    if (items.isEmpty()) {
        EmptyState(message = emptyMessage)
        return
    }
    val layoutSpec = LocalAdaptiveLayoutSpec.current
    when (displayStyle) {
        MediaCardDisplayStyle.List -> YanamixList(
            verticalArrangement = Arrangement.spacedBy(layoutSpec.itemSpacing),
            contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
            modifier = Modifier.fillMaxSize(),
        ) {
            lazyListItems(items, key = { it.ref.mediaId.value }) { item ->
                BrowserListRow(item = item, onClick = { onMediaClick(item.ref) })
            }
        }
        // 海报网格：直接复用 [LibraryMediaPosterCard]（与收藏页一致）。
        MediaCardDisplayStyle.PosterGrid -> MediaGrid(
            items = items,
            emptyMessage = emptyMessage,
            bottomInset = bottomInset,
            onMediaClick = onMediaClick,
        )
        MediaCardDisplayStyle.BackdropCards -> YanamixMediaGrid(
            minCellWidth = layoutSpec.backdropCardMinWidth,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
            verticalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
            horizontalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
        ) {
            items(items, key = { it.ref.mediaId.value }) { item ->
                BrowserLandscapeCard(
                    item = item,
                    displayStyle = displayStyle,
                    onClick = { onMediaClick(item.ref) },
                )
            }
        }
        MediaCardDisplayStyle.BannerCards -> YanamixMediaGrid(
            minCellWidth = layoutSpec.bannerCardMinWidth,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
            verticalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
            horizontalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
        ) {
            items(items, key = { it.ref.mediaId.value }) { item ->
                BrowserLandscapeCard(
                    item = item,
                    displayStyle = displayStyle,
                    onClick = { onMediaClick(item.ref) },
                )
            }
        }
    }
}

/** 列表行：与收藏 [FavoritesResultRow] 同构——surface 卡 + [MediaPoster] + 标题/副标题。 */
@Composable
private fun BrowserListRow(item: MediaItem, onClick: () -> Unit) {
    YanamixHighlightableCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        contentDescription = item.title,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "browserListImageScale",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacingM),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 只取海报图：标题与副标题由右侧列承担，用 MediaPoster 会在图下再渲染一份题注，
            // 同一标题在一行内出现两次（左侧被 140dp 挤成截断版）。
            MediaPosterImage(
                images = item.images,
                contentDescription = item.title,
                imageScale = imageScale,
                episodeCount = item.episodeCountIfSeriesOrSeason(),
                communityRating = item.communityRating,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    // 卡片主标题统一加重字重，与下方 bodySmall 低强调副标题拉开层级（见 cardTitleFontWeight）。
                    fontWeight = cardTitleFontWeight,
                )
                Text(
                    text = item.libraryMediaCardSubtitle(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 横版 / 横幅卡：与收藏 [FavoritesLandscapeCard] 同构——
 * Backdrop 16:9（Backdrop→Thumb→Primary）/ Banner 4:1（Banner→Primary），
 * surface 卡、悬停缩放、角标、居中标题+副标题。
 */
@Composable
private fun BrowserLandscapeCard(
    item: MediaItem,
    displayStyle: MediaCardDisplayStyle,
    onClick: () -> Unit,
) {
    val aspectRatio = if (displayStyle == MediaCardDisplayStyle.BannerCards) 4f else 16f / 9f
    val imageUrl = when (displayStyle) {
        MediaCardDisplayStyle.BannerCards -> item.imageUrl(MediaImageKind.Banner)
            ?: item.imageUrl(MediaImageKind.Primary)
        else -> item.imageUrl(MediaImageKind.Backdrop)
            ?: item.imageUrl(MediaImageKind.Thumbnail)
            ?: item.imageUrl(MediaImageKind.Primary)
    }
    YanamixHighlightableCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        contentDescription = item.title,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "browserLandscapeImageScale",
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatio)
                    .graphicsLayer {
                        scaleX = imageScale
                        scaleY = imageScale
                        shape = RoundedCornerShape(cornerRadiusM)
                        clip = true
                        // 离屏合成只在缩放态挂，见 MediaPoster 同处说明与 ADR-0030 v1.13。
                        compositingStrategy = if (imageScale != 1f) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (imageUrl != null) {
                    AsyncMediaImage(
                        url = imageUrl,
                        contentDescription = item.title,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                MediaPosterBadges(
                    episodeCount = item.episodeCountIfSeriesOrSeason(),
                    communityRating = item.communityRating,
                )
            }
            BrowserCaption(
                title = item.title,
                subtitle = item.libraryMediaCardSubtitle(),
            )
        }
    }
}

@Composable
private fun BrowserCaption(title: String, subtitle: String?) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(top = spacingXS),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            // 卡片主标题统一加重字重：与海报格（MediaPoster）同口径，
            // 切换显示样式（海报格 / 背景卡 / 横幅卡）时标题粗细不跳变（见 cardTitleFontWeight）。
            fontWeight = cardTitleFontWeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        if (subtitle != null) {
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
private fun ContinueWatchingGrid(
    items: List<MediaItem>,
    emptyMessage: String,
    bottomInset: androidx.compose.ui.unit.Dp,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
) {
    if (items.isEmpty()) {
        EmptyState(message = emptyMessage)
        return
    }
    val layoutSpec = LocalAdaptiveLayoutSpec.current
    YanamixMediaGrid(
        minCellWidth = layoutSpec.continueWatchingCardWidth + cardHighlightPadding * 2,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
        verticalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
        horizontalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
    ) {
        items(items, key = { it.ref.mediaId.value }) { media ->
            val display = media.toWatchHistoryCardDisplay()
            val navigation = media.toWatchHistoryNavigation()
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                YanamixHighlightableCard(
                    onClick = {
                        onWatchHistoryClick(navigation.detailsRef, navigation.playbackTargetRef)
                    },
                    contentDescription = display.title,
                    color = Color.Transparent,
                    contentPadding = PaddingValues(cardHighlightPadding),
                ) {
                    ContinueWatchingCard(
                        media = media,
                        display = display,
                    )
                }
            }
        }
    }
}

@Composable
private fun MediaListContent(
    items: List<MediaItem>,
    displayStyle: MediaCardDisplayStyle,
    filter: MediaItemFilterState,
    strings: LibraryBrowserStrings,
    onMediaClick: (MediaRef) -> Unit,
    onDisplayStyleChange: (MediaCardDisplayStyle) -> Unit,
    onFilterChange: (MediaItemFilterState) -> Unit,
    contentPadding: PaddingValues,
) {
    val layoutDirection = LocalLayoutDirection.current
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val topInset = contentPadding.calculateTopPadding()
    val bottomInset = contentPadding.calculateBottomPadding()
    val filtered = remember(items, filter) { items.applyBrowserFilter(filter) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = startInset + spacingL,
                top = topInset + spacingS,
                end = endInset + spacingL,
            ),
    ) {
        // 工具栏：总数 + 筛选 / 样式按钮，直接复用库浏览「全部/收藏」同款 LibraryBrowserToolbar
        // （其内部弹窗为 foundation 的 MediaItemFilterSheet / MediaCardDisplayStyleSheet 可复用组件）。
        LibraryBrowserToolbar(
            resultCount = filtered.size,
            strings = strings,
            filter = filter,
            displayStyle = displayStyle,
            sourceItems = items,
            showPlaybackFilter = true,
            onFilterChange = onFilterChange,
            onDisplayStyleChange = onDisplayStyleChange,
        )
        // 内容：复用四种展示样式渲染（列表 / 海报 / 背景横版 / 横幅）。
        StyledMediaItems(
            items = filtered,
            displayStyle = displayStyle,
            emptyMessage = strings.emptyMediaList,
            bottomInset = bottomInset,
            onMediaClick = onMediaClick,
        )
    }
}

@Composable
private fun MediaGrid(
    items: List<MediaItem>,
    emptyMessage: String,
    bottomInset: androidx.compose.ui.unit.Dp,
    onMediaClick: (MediaRef) -> Unit,
) {
    if (items.isEmpty()) {
        EmptyState(message = emptyMessage)
        return
    }
    val layoutSpec = LocalAdaptiveLayoutSpec.current
    YanamixMediaGrid(
        minCellWidth = adaptiveLibraryMediaPosterCardMinCellWidth(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
        verticalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
        horizontalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
    ) {
        items(items, key = { item -> item.ref.mediaId.value }) { item ->
            BrowserPosterCardSlot {
                LibraryMediaPosterCard(
                    media = item,
                    onClick = { onMediaClick(item.ref) },
                )
            }
        }
    }
}

@Composable
private fun GenreGrid(
    genres: List<Genre>,
    emptyMessage: String,
    bottomInset: androidx.compose.ui.unit.Dp,
    onGenreClick: (GenreRef) -> Unit,
) {
    if (genres.isEmpty()) {
        EmptyState(message = emptyMessage)
        return
    }
    val layoutSpec = LocalAdaptiveLayoutSpec.current
    YanamixMediaGrid(
        minCellWidth = adaptiveLibraryMediaPosterCardMinCellWidth(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
        verticalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
        horizontalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
    ) {
        items(genres, key = { genre -> genre.id.value }) { genre ->
            BrowserPosterCardSlot {
                LibraryMediaPosterCard(
                    title = genre.name,
                    images = genre.images,
                    onClick = {
                        onGenreClick(
                            GenreRef(
                                serverId = genre.serverId,
                                genreId = genre.id,
                                name = genre.name,
                            ),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun TagGrid(
    tags: List<Tag>,
    emptyMessage: String,
    bottomInset: androidx.compose.ui.unit.Dp,
    onTagClick: (TagRef) -> Unit,
) {
    if (tags.isEmpty()) {
        EmptyState(message = emptyMessage)
        return
    }
    val layoutSpec = LocalAdaptiveLayoutSpec.current
    YanamixMediaGrid(
        minCellWidth = adaptiveLibraryMediaPosterCardMinCellWidth(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
        verticalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
        horizontalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
    ) {
        items(tags, key = { tag -> tag.id.value }) { tag ->
            BrowserPosterCardSlot {
                LibraryMediaPosterCard(
                    title = tag.name,
                    images = tag.images,
                    onClick = {
                        onTagClick(
                            TagRef(
                                serverId = tag.serverId,
                                tagId = tag.id,
                                name = tag.name,
                            ),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun FolderGrid(
    folders: List<MediaItem>,
    emptyMessage: String,
    bottomInset: androidx.compose.ui.unit.Dp,
    onFolderClick: (MediaRef, String) -> Unit,
) {
    if (folders.isEmpty()) {
        EmptyState(message = emptyMessage)
        return
    }
    val layoutSpec = LocalAdaptiveLayoutSpec.current
    YanamixMediaGrid(
        minCellWidth = adaptiveLibraryMediaPosterCardMinCellWidth(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomInset + spacingXXL),
        verticalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
        horizontalArrangement = Arrangement.spacedBy(layoutSpec.gridSpacing),
    ) {
        items(folders, key = { folder -> folder.ref.mediaId.value }) { folder ->
            BrowserPosterCardSlot {
                LibraryMediaPosterCard(
                    media = folder,
                    onClick = { onFolderClick(folder.ref, folder.title) },
                )
            }
        }
    }
}

@Composable
private fun BrowserPosterCardSlot(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
        content = { content() },
    )
}

@Composable
private fun libraryBrowserStrings(): LibraryBrowserStrings {
    val language = LocalAppDisplayLanguage.current
    return LibraryBrowserStrings(
        loading = appStringResource(AppStrings.library_browser_loading),
        all = appStringResource(AppStrings.common_all),
        continueWatching = appStringResource(AppStrings.library_browser_continue_watching),
        favorites = appStringResource(AppStrings.library_browser_favorites),
        genres = appStringResource(AppStrings.library_browser_genres),
        tags = appStringResource(AppStrings.library_browser_tags),
        boxSets = appStringResource(AppStrings.library_browser_box_sets),
        folders = appStringResource(AppStrings.library_browser_folders),
        emptyAll = appStringResource(AppStrings.library_browser_empty_all),
        emptyContinue = appStringResource(AppStrings.library_browser_empty_continue),
        emptyFavorites = appStringResource(AppStrings.library_browser_empty_favorites),
        emptyGenres = appStringResource(AppStrings.library_browser_empty_genres),
        emptyTags = appStringResource(AppStrings.library_browser_empty_tags),
        emptyBoxSets = appStringResource(AppStrings.library_browser_empty_box_sets),
        emptyFolders = appStringResource(AppStrings.library_browser_empty_folders),
        emptyMediaList = appStringResource(AppStrings.library_browser_empty_media_list),
        filter = appStringResource(AppStrings.common_filter),
        display = appStringResource(AppStrings.common_display),
        resultCountFormatter = { count ->
            resolveAppPluralString(
                language,
                AppPlurals.library_browser_result_count,
                count,
                LocaleFormatters.formatInteger(count, language),
            )
        },
    )
}

private data class LibraryBrowserStrings(
    val loading: String,
    val all: String,
    val continueWatching: String,
    val favorites: String,
    val genres: String,
    val tags: String,
    val boxSets: String,
    val folders: String,
    val emptyAll: String,
    val emptyContinue: String,
    val emptyFavorites: String,
    val emptyGenres: String,
    val emptyTags: String,
    val emptyBoxSets: String,
    val emptyFolders: String,
    val emptyMediaList: String,
    val filter: String,
    val display: String,
    val resultCountFormatter: (Int) -> String,
) {
    fun tabLabel(tab: LibraryBrowserTab): String = when (tab) {
        LibraryBrowserTab.All -> all
        LibraryBrowserTab.ContinueWatching -> continueWatching
        LibraryBrowserTab.Favorites -> favorites
        LibraryBrowserTab.Genres -> genres
        LibraryBrowserTab.Tags -> tags
        LibraryBrowserTab.BoxSets -> boxSets
        LibraryBrowserTab.Folders -> folders
    }

    fun resultCount(count: Int): String = resultCountFormatter(count)
}

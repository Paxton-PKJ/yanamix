package me.paxton.yanamix.feature.favorites

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import androidx.compose.ui.platform.testTag
import me.paxton.yanamix.ui.foundation.accessibility.DebouncedStatusRegion
import me.paxton.yanamix.ui.foundation.accessibility.DefaultStatusDebounceMillis
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.component.ContinueWatchingCard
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
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.component.YanamixSegmentedControl
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.media.episodeCountIfSeriesOrSeason
import me.paxton.yanamix.ui.foundation.media.episodeMainTitle
import me.paxton.yanamix.ui.foundation.media.episodeSubtitle
import me.paxton.yanamix.ui.foundation.media.imageUrl
import me.paxton.yanamix.ui.foundation.media.images
import me.paxton.yanamix.ui.foundation.media.open
import me.paxton.yanamix.ui.foundation.media.stableKey
import me.paxton.yanamix.ui.foundation.media.title
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryCardDisplay
import me.paxton.yanamix.ui.foundation.media.yearRangeLabel
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppPlurals
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.resolveAppPluralString
import me.paxton.yanamix.ui.strings.resolveAppString

// 进页面时缓存命中的加载态抑制（ADR-0054，沿用 LibraryBrowserScreen 的同名常量与同一数值）：
// Holder `_state` 初值是 Loading 且 load() 是协程，于是即便数据全部命中本地缓存（SQLite，零网络），
// 首帧仍会渲染一次转圈。150ms 内完成的加载不该闪指示器。单服务器与聚合收藏页共用本常量。
// **只延迟视觉指示器**：数据加载、错误语义完全不变，慢加载照常显示转圈。
internal val PageEntryLoadingIndicatorDelay = 150.milliseconds

@Composable
fun FavoritesRoute(
    holder: FavoritesStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (seriesRef: MediaRef, episodeRef: MediaRef) -> Unit,
) {
    val state by holder.state.collectAsState()
    FavoritesScreen(
        state = state,
        onTabSelected = holder::selectTab,
        onFilterChange = holder::updateFilter,
        onDisplayStyleChange = holder::updateDisplayStyle,
        onRetry = holder::retry,
        onRefresh = holder::forceRefresh,
        onMediaClick = onMediaClick,
        onPersonClick = onPersonClick,
        onEpisodeClick = onEpisodeClick,
    )
}

@Composable
private fun FavoritesScreen(
    state: FavoritesUiState,
    onTabSelected: (FavoritesTab) -> Unit,
    onFilterChange: (MediaItemFilterState) -> Unit,
    onDisplayStyleChange: (MediaCardDisplayStyle) -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    val strings = favoritesStrings()
    Column(modifier = Modifier.fillMaxSize()) {
        FavoritesHeader(
            selectedTab = state.selectedTab,
            strings = strings,
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            onTabSelected = onTabSelected,
        )
        when (val tabState = state.currentTabState) {
            FavoritesTabState.Loading -> LoadingState(
                message = strings.loading,
                visibilityDelay = PageEntryLoadingIndicatorDelay,
            )
            is FavoritesTabState.Error -> ErrorState(message = tabState.message, onRetry = onRetry)
            is FavoritesTabState.Content -> YanamixRefreshablePage(
                isRefreshing = state.isRefreshing,
                onRefresh = onRefresh,
                // 刷新按钮改由 FavoritesHeader 标题行内嵌（ADR-0043 v1.1），抑制默认右上角浮层。
                showOverlayButton = false,
            ) {
                FavoritesContent(
                    tab = state.selectedTab,
                    content = tabState,
                    displayStyle = state.displayStyleFor(state.selectedTab),
                    strings = strings,
                    onFilterChange = onFilterChange,
                    onDisplayStyleChange = onDisplayStyleChange,
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                    onEpisodeClick = onEpisodeClick,
                )
            }
        }
    }
}

@Composable
internal fun FavoritesHeader(
    selectedTab: FavoritesTab,
    strings: FavoritesStrings,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onTabSelected: (FavoritesTab) -> Unit,
) {
    Column(
        modifier = Modifier.padding(horizontal = spacingL, vertical = spacingM),
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        // 标题与刷新按钮同行（ADR-0043 v1.1）：刷新走与三端键位、下拉刷新同一的 onRefresh。
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.title,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.weight(1f),
            )
            YanamixRefreshButton(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
            )
        }
        YanamixSegmentedControl(
            options = FavoritesTab.entries,
            selected = selectedTab,
            label = { strings.tabLabel(it) },
            onSelected = onTabSelected,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FavoritesContent(
    tab: FavoritesTab,
    content: FavoritesTabState.Content,
    displayStyle: MediaCardDisplayStyle,
    strings: FavoritesStrings,
    onFilterChange: (MediaItemFilterState) -> Unit,
    onDisplayStyleChange: (MediaCardDisplayStyle) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    var filterSheetOpen by remember { mutableStateOf(false) }
    var displaySheetOpen by remember { mutableStateOf(false) }
    val displayResults = remember(content.rawResults, content.filter) {
        applyFavoritesResultView(content.rawResults, content.filter)
    }
    Column(modifier = Modifier.fillMaxSize()) {
        FavoritesToolbar(
            resultCount = displayResults.size,
            // 「集」标签固定 16:9 集卡片版式，不显示展示样式入口；其余标签可打开底部弹窗切换（ADR-0037 Amendment 2026-07-06）。
            showDisplayStyle = tab.supportsDisplayStyle,
            strings = strings,
            onFilterClick = { filterSheetOpen = true },
            onDisplayClick = { displaySheetOpen = true },
        )
        if (displayResults.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = strings.empty,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.statusLiveRegion(StatusLiveRegionRole.Status),
                )
            }
        } else {
            FavoritesResultList(
                tab = tab,
                results = displayResults,
                displayStyle = displayStyle,
                strings = strings,
                onMediaClick = onMediaClick,
                onPersonClick = onPersonClick,
                onEpisodeClick = onEpisodeClick,
            )
        }
    }

    if (filterSheetOpen) {
        YanamixModalSheet(onDismissRequest = { filterSheetOpen = false }) {
            MediaItemFilterSheet(
                filter = content.filter,
                options = content.filterOptions,
                onApply = onFilterChange,
                onConfirm = { filterSheetOpen = false },
            )
        }
    }

    if (displaySheetOpen) {
        YanamixModalSheet(onDismissRequest = { displaySheetOpen = false }) {
            MediaCardDisplayStyleSheet(
                selected = displayStyle,
                onSelect = onDisplayStyleChange,
            )
        }
    }
}

internal const val FavoritesCountLiveRegionTag = "favorites-count-live-region"

@Composable
private fun FavoritesToolbar(
    resultCount: Int,
    showDisplayStyle: Boolean,
    strings: FavoritesStrings,
    onFilterClick: () -> Unit,
    onDisplayClick: () -> Unit,
) {
    val resultCountText = strings.resultCount(resultCount)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL, vertical = spacingS),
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
                modifier = Modifier.testTag(FavoritesCountLiveRegionTag),
            )
        }
        YanamixIconButton(onClick = onFilterClick, contentDescription = strings.filter) {
            Icon(Icons.Filled.FilterList, contentDescription = null)
        }
        if (showDisplayStyle) {
            YanamixIconButton(onClick = onDisplayClick, contentDescription = strings.display) {
                Icon(Icons.Filled.ViewAgenda, contentDescription = null)
            }
        }
    }
}

// 「集」卡片网格最小单元宽度：在基准 posterWidth(140dp) 之上放大约 70%（用户明确要求集卡过小需放大 70%，
// 见 ADR-0037 Amendment 2026-07-06）。140 × 1.7 = 238dp。仅影响「集」标签的网格单元宽度，不改其它标签。
private val episodeCardMinWidth = 238.dp

/**
 * 收藏结果列表：除「集」外，样式选择、尺寸与渲染逻辑对齐搜索页（ADR-0037 Amendment 2026-07-06）。
 *
 * - 「集」标签固定 16:9 集卡片，不参与样式切换；卡片相对其它标签放大约 70%（[episodeCardMinWidth]）。
 * - 其余标签：列表 / 媒体卡片(2:3) / 背景横版卡片(16:9) / 横幅卡片(4:1)，与搜索页同尺寸与同图种回退。
 * - 演员(Person) 标签复用同一套渲染器；横版 / 横幅样式下人物头像回退 Primary（人物无 Backdrop/Banner）。
 */
@Composable
private fun FavoritesResultList(
    tab: FavoritesTab,
    results: List<SearchResult>,
    displayStyle: MediaCardDisplayStyle,
    strings: FavoritesStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    val layoutSpec = LocalAdaptiveLayoutSpec.current
    if (tab == FavoritesTab.Episodes) {
        YanamixMediaGrid(minCellWidth = layoutSpec.episodeCardMinWidth, modifier = Modifier.fillMaxSize()) {
            items(results, key = { it.stableKey() }) { result ->
                FavoritesEpisodeCard(
                    result = result,
                    onEpisodeClick = onEpisodeClick,
                    onMediaClick = onMediaClick,
                )
            }
        }
        return
    }
    when (displayStyle) {
        MediaCardDisplayStyle.List -> YanamixList(verticalArrangement = Arrangement.spacedBy(layoutSpec.itemSpacing)) {
            items(results.size, key = { results[it].stableKey() }) { index ->
                FavoritesResultRow(
                    result = results[index],
                    strings = strings,
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                )
            }
        }
        // 海报网格：直接复用媒体库 [LibraryMediaPosterCard]，列宽下限随当前自适应规格联动。
        MediaCardDisplayStyle.PosterGrid -> YanamixMediaGrid(
            minCellWidth = adaptiveLibraryMediaPosterCardMinCellWidth(),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(results, key = { it.stableKey() }) { result ->
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    FavoritesLibraryPosterCard(
                        result = result,
                        onMediaClick = onMediaClick,
                        onPersonClick = onPersonClick,
                    )
                }
            }
        }
        MediaCardDisplayStyle.BackdropCards -> YanamixMediaGrid(minCellWidth = layoutSpec.backdropCardMinWidth, modifier = Modifier.fillMaxSize()) {
            items(results, key = { it.stableKey() }) { result ->
                FavoritesLandscapeCard(
                    result = result,
                    displayStyle = displayStyle,
                    strings = strings,
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                )
            }
        }
        MediaCardDisplayStyle.BannerCards -> YanamixMediaGrid(minCellWidth = layoutSpec.bannerCardMinWidth, modifier = Modifier.fillMaxSize()) {
            items(results, key = { it.stableKey() }) { result ->
                FavoritesLandscapeCard(
                    result = result,
                    displayStyle = displayStyle,
                    strings = strings,
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                )
            }
        }
    }
}

@Composable
private fun FavoritesResultRow(
    result: SearchResult,
    strings: FavoritesStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    YanamixHighlightableCard(
        onClick = { result.open(onMediaClick, onPersonClick) },
        modifier = Modifier.fillMaxWidth(),
        contentDescription = result.title(),
        // 常态透明底板，仅悬停/焦点高亮（避免毛玻璃页上常亮选中态）。
        color = Color.Transparent,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "favoriteRowImageScale",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacingM),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // List 样式同样渲染角标：集数仅剧集/季（电影不传），评分有即显示；Person 无 item 故两值均 null。
            val mediaItem = (result as? SearchResult.Media)?.item
            // 只取图不取题注：标题由右侧列渲染，用 MediaPoster 会让同一标题在行内出现两次。
            MediaPosterImage(
                images = result.images(),
                contentDescription = result.title(),
                imageScale = imageScale,
                episodeCount = mediaItem?.episodeCountIfSeriesOrSeason(),
                communityRating = mediaItem?.communityRating,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = result.title(),
                    style = MaterialTheme.typography.titleMedium,
                    // 卡片主标题统一加重字重，与海报格 / 横版卡同口径（见 cardTitleFontWeight）。
                    fontWeight = cardTitleFontWeight,
                )
                result.subtitle(strings)?.let { subtitle ->
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        // 显式低强调色坐在页面背景上，按真实背景自适应（ADR-0050）。
                        color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                    )
                }
            }
        }
    }
}

/** 收藏海报格：媒体项走 [LibraryMediaPosterCard]（与媒体库页同组件）；演员无完整 MediaItem 时同组件降级。 */
@Composable
private fun FavoritesLibraryPosterCard(
    result: SearchResult,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    when (result) {
        is SearchResult.Media -> LibraryMediaPosterCard(
            media = result.item,
            onClick = { result.open(onMediaClick, onPersonClick) },
        )
        is SearchResult.Person -> LibraryMediaPosterCard(
            title = result.person.name,
            images = result.person.images,
            onClick = { result.open(onMediaClick, onPersonClick) },
            // 演员无库页副标题/角标数据，按需省略。
        )
    }
}

@Composable
private fun FavoritesLandscapeCard(
    result: SearchResult,
    displayStyle: MediaCardDisplayStyle,
    strings: FavoritesStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val aspectRatio = if (displayStyle == MediaCardDisplayStyle.BannerCards) 4f else 16f / 9f
    val imageUrl = when (displayStyle) {
        MediaCardDisplayStyle.BannerCards -> result.imageUrl(MediaImageKind.Banner)
            ?: result.imageUrl(MediaImageKind.Primary)
        else -> result.imageUrl(MediaImageKind.Backdrop)
            ?: result.imageUrl(MediaImageKind.Thumbnail)
            ?: result.imageUrl(MediaImageKind.Primary)
    }
    YanamixHighlightableCard(
        onClick = { result.open(onMediaClick, onPersonClick) },
        modifier = Modifier.fillMaxWidth(),
        contentDescription = result.title(),
        // 常态透明底板，仅悬停/焦点高亮（避免毛玻璃页上常亮选中态）。
        color = Color.Transparent,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "favoriteLandscapeImageScale",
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
                        contentDescription = result.title(),
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                // 四种样式（含横幅 BannerCards）统一加角标：集数仅剧集/季，评分有即显示。
                posterBadges(result)
            }
            FavoritesCaption(title = result.title(), subtitle = result.subtitle(strings))
        }
    }
}

@Composable
private fun FavoritesEpisodeCard(
    result: SearchResult,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
) {
    val item = result.mediaItem()
    val episodeRef = item?.ref
    val seriesRef = item?.seriesRef
    // 收藏「集」卡复用公共 [ContinueWatchingCard]（与聚合收藏页一致），但覆写主副标题保持收藏「集」原文案：
    // 主标题=剧名回退集名，副标题=SxEx · 集标题。进度条与两处时长文本（已观看/总时长、剩余）跟随继续观看卡。
    val display = item?.toWatchHistoryCardDisplay()?.copy(
        title = item.episodeMainTitle(),
        subtitle = item.episodeSubtitle(),
    )
    // 网格单元内居中固定宽度的继续观看卡（与库浏览网格同口径），卡片自身版式不随单元拉伸变形。
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        YanamixHighlightableCard(
            onClick = {
                when {
                    episodeRef != null && seriesRef != null -> onEpisodeClick(seriesRef, episodeRef)
                    episodeRef != null -> onMediaClick(episodeRef)
                }
            },
            enabled = episodeRef != null,
            contentDescription = result.title(),
            // 常态透明底板，仅悬停/焦点高亮（避免毛玻璃页上常亮选中态）。
            color = Color.Transparent,
            contentPadding = PaddingValues(cardHighlightPadding),
        ) {
            if (item != null && display != null) {
                ContinueWatchingCard(
                    media = item,
                    display = display,
                )
            }
        }
    }
}

@Composable
private fun FavoritesCaption(title: String, subtitle: String?) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(top = spacingXS),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            // 卡片主标题统一加重字重：横版 / 横幅卡与海报格切换显示样式时字重不应跳变（见 cardTitleFontWeight）。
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
                // 显式低强调色坐在页面背景上，按真实背景自适应（ADR-0050）。
                color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// region SearchResult 展示辅助

private fun SearchResult.mediaItem(): MediaItem? = (this as? SearchResult.Media)?.item

private fun SearchResult.subtitle(strings: FavoritesStrings): String? = when (this) {
    is SearchResult.Media -> item.yearRangeLabel(strings.ongoingPresent)
    is SearchResult.Person -> null
}

// 海报角标：集数仅剧集/季（电影不传），评分有即显示。Person 无角标。
@Composable
private fun BoxScope.posterBadges(result: SearchResult) {
    val item = (result as? SearchResult.Media)?.item ?: return
    MediaPosterBadges(
        episodeCount = item.episodeCountIfSeriesOrSeason(),
        communityRating = item.communityRating,
    )
}

// endregion

// region 文案（Compose Multiplatform string resources）

@Composable
internal fun favoritesStrings(): FavoritesStrings = resolveFavoritesStrings(LocalAppDisplayLanguage.current)

internal fun resolveFavoritesStrings(language: AppDisplayLanguage): FavoritesStrings {
    return FavoritesStrings(
        title = resolveAppString(language, AppStrings.favorites_title),
        loading = resolveAppString(language, AppStrings.favorites_loading),
        empty = resolveAppString(language, AppStrings.favorites_empty),
        filter = resolveAppString(language, AppStrings.common_filter),
        display = resolveAppString(language, AppStrings.common_display_style),
        ongoingPresent = resolveAppString(language, AppStrings.common_ongoing_present),
        resultCount = { count -> resolveAppPluralString(language, AppPlurals.library_browser_result_count, count, count) },
        episodeCountFormatter = { count -> resolveAppPluralString(language, AppPlurals.common_episode_count, count, count) },
        tabMovies = resolveAppString(language, AppStrings.common_media_movies),
        tabSeries = resolveAppString(language, AppStrings.common_media_series),
        tabActors = resolveAppString(language, AppStrings.common_media_actors),
        tabEpisodes = resolveAppString(language, AppStrings.common_media_episodes),
        tabSeasons = resolveAppString(language, AppStrings.common_media_seasons),
    )
}

internal data class FavoritesStrings(
    val title: String,
    val loading: String,
    val empty: String,
    val filter: String,
    val display: String,
    val ongoingPresent: String,
    val resultCount: (Int) -> String,
    val episodeCountFormatter: (Int) -> String,
    val tabMovies: String,
    val tabSeries: String,
    val tabActors: String,
    val tabEpisodes: String,
    val tabSeasons: String,
) {
    fun tabLabel(tab: FavoritesTab): String = when (tab) {
        FavoritesTab.Movies -> tabMovies
        FavoritesTab.Series -> tabSeries
        FavoritesTab.Actors -> tabActors
        FavoritesTab.Episodes -> tabEpisodes
        FavoritesTab.Seasons -> tabSeasons
    }

    fun episodeCount(count: Int): String = episodeCountFormatter(count)
}

// endregion

package me.paxton.yanamix.feature.library

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.component.ContinueWatchingCard
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCard
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.component.SectionHeader
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import me.paxton.yanamix.ui.foundation.component.rememberRailImageLoadState
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImageTransitionPolicy
import me.paxton.yanamix.ui.foundation.media.toMediaCardTypeLabel
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryCardDisplay
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryNavigation
import me.paxton.yanamix.ui.foundation.media.watchHistoryImageUrl
import me.paxton.yanamix.ui.foundation.media.watchHistorySectionTitle
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardImageHeight
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardWidth
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.posterHeight
import me.paxton.yanamix.ui.foundation.theme.posterWidth
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 分区/继续观看在「本地也没有内容」时的 rail 占位文案，以及空态文案（ADR-0062）。
 *
 * 刷新失败但本地有旧内容时**不使用**这些文案——那种情况 rail 照常渲染旧内容、位置零提示，
 * 仅由左上角胶囊给一处非侵入提示（[libraryPartialFailureNotice]）。
 */
internal data class LibraryRailPlaceholderStrings(
    val sectionEmpty: String,
    val sectionFailed: String,
    val watchHistoryFailed: String,
    val retry: String,
)

@Composable
internal fun libraryRailPlaceholderStrings(): LibraryRailPlaceholderStrings =
    LibraryRailPlaceholderStrings(
        sectionEmpty = appStringResource(AppStrings.library_rail_section_empty),
        sectionFailed = appStringResource(AppStrings.library_rail_section_failed),
        watchHistoryFailed = appStringResource(AppStrings.library_rail_watch_history_failed),
        retry = appStringResource(AppStrings.common_retry),
    )

internal const val CATEGORY_RAIL_UNIT_KEY = "library-categories"
internal const val WATCH_HISTORY_RAIL_UNIT_KEY = "watch-history"

@Composable
internal fun rememberLibraryWarmUnits(
    sections: List<LibrarySection>,
    watchHistoryItems: List<MediaItem>,
): List<LibraryWarmUnit> {
    val density = LocalDensity.current
    val mediaWidthPx = with(density) { posterWidth.roundToPx() }
    val mediaHeightPx = with(density) { posterHeight.roundToPx() }
    val historyWidthPx = with(density) { continueWatchingCardWidth.roundToPx() }
    val historyHeightPx = with(density) { continueWatchingCardImageHeight.roundToPx() }
    val categoryWidthPx = with(density) { 180.dp.roundToPx() }
    val categoryHeightPx = with(density) { 100.dp.roundToPx() }
    return remember(
        sections,
        watchHistoryItems,
        mediaWidthPx,
        mediaHeightPx,
        historyWidthPx,
        historyHeightPx,
        categoryWidthPx,
        categoryHeightPx,
    ) {
        buildList {
            if (sections.isNotEmpty()) add(
                LibraryWarmUnit(
                    CATEGORY_RAIL_UNIT_KEY,
                    sections.mapNotNull { section ->
                        libraryPrimaryImageUrl(section.library)?.let {
                            libraryWarmRequest(it, categoryWidthPx, categoryHeightPx)
                        }
                    },
                ),
            )
            if (watchHistoryItems.isNotEmpty()) add(
                LibraryWarmUnit(
                    WATCH_HISTORY_RAIL_UNIT_KEY,
                    watchHistoryItems.mapNotNull { media ->
                        media.watchHistoryImageUrl()?.let {
                            libraryWarmRequest(it, historyWidthPx, historyHeightPx)
                        }
                    },
                ),
            )
            sections.forEach { section ->
                add(
                    LibraryWarmUnit(
                        mediaRailUnitKey(section.library.id.value),
                        section.items.mapNotNull { media ->
                            mediaPrimaryImageUrl(media)?.let {
                                libraryWarmRequest(it, mediaWidthPx, mediaHeightPx)
                            }
                        },
                    ),
                )
            }
        }
    }
}

@Composable
internal fun LibraryCategorySection(
    sections: List<LibrarySection>,
    sectionTitleStyle: TextStyle,
    sectionTitleColor: Color,
    startInset: Dp,
    endInset: Dp,
    onManageCategories: () -> Unit,
    onLibraryClick: (LibrarySummary) -> Unit,
    onVisibleRequestsChanged: (Set<String>) -> Unit,
    onVisibleRequestResult: (String, Boolean) -> Unit,
) {
    Column {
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
            onVisibleRequestsChanged = onVisibleRequestsChanged,
            onVisibleRequestResult = onVisibleRequestResult,
        )
    }
}

@Composable
internal fun LibraryWatchHistorySection(
    watchHistoryItems: List<MediaItem>,
    watchHistoryFailed: Boolean,
    isRefreshing: Boolean,
    sectionTitleStyle: TextStyle,
    sectionTitleColor: Color,
    placeholderStrings: LibraryRailPlaceholderStrings,
    startInset: Dp,
    endInset: Dp,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    onSectionRetry: (() -> Unit)?,
    onVisibleRequestsChanged: (Set<String>) -> Unit,
    onVisibleRequestResult: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val watchHistoryDegradedWithoutContent = watchHistoryFailed && watchHistoryItems.isEmpty()
    Column(modifier = modifier) {
        SectionHeader(
            title = watchHistorySectionTitle(),
            titleStyle = sectionTitleStyle,
            titleColor = sectionTitleColor,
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
                onVisibleRequestsChanged = onVisibleRequestsChanged,
                onVisibleRequestResult = onVisibleRequestResult,
            )
        }
    }
}

@Composable
internal fun LibraryMediaSection(
    section: LibrarySection,
    isRefreshing: Boolean,
    sectionTitleStyle: TextStyle,
    sectionTitleColor: Color,
    placeholderStrings: LibraryRailPlaceholderStrings,
    startInset: Dp,
    endInset: Dp,
    onLibraryClick: (LibrarySummary) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onSectionRetry: (() -> Unit)?,
    onVisibleRequestsChanged: (Set<String>) -> Unit,
    onVisibleRequestResult: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val degradedWithoutContent = section.status is SectionStatus.Degraded && section.items.isEmpty()
    Column(modifier = modifier) {
        SectionHeader(
            title = section.library.name,
            titleStyle = sectionTitleStyle,
            titleColor = sectionTitleColor,
            onTitleClick = { onLibraryClick(section.library) },
            showChevron = true,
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
                onVisibleRequestsChanged = onVisibleRequestsChanged,
                onVisibleRequestResult = onVisibleRequestResult,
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

internal fun mediaRailUnitKey(libraryId: String): String = "library-media:$libraryId"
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

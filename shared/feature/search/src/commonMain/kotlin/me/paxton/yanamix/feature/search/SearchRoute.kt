package me.paxton.yanamix.feature.search

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.testTag
import kotlin.math.roundToInt
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.adaptive.LocalWindowSizeClass
import me.paxton.yanamix.ui.adaptive.WindowSizeClass
import me.paxton.yanamix.ui.foundation.accessibility.DebouncedStatusRegion
import me.paxton.yanamix.ui.foundation.accessibility.DefaultStatusDebounceMillis
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCard
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCardMinCellWidth
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyleSheet
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterOptions
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterSheet
import me.paxton.yanamix.ui.foundation.component.MediaPosterBadges
import me.paxton.yanamix.ui.foundation.component.MediaPosterImage
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixList
import me.paxton.yanamix.ui.foundation.component.YanamixMediaGrid
import me.paxton.yanamix.ui.foundation.component.YanamixModalSheet
import me.paxton.yanamix.ui.foundation.component.YanamixSelectionRow
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.media.episodeCountIfSeries
import me.paxton.yanamix.ui.foundation.media.imageUrl
import me.paxton.yanamix.ui.foundation.media.images
import me.paxton.yanamix.ui.foundation.media.open
import me.paxton.yanamix.ui.foundation.media.stableKey
import me.paxton.yanamix.ui.foundation.media.title
import me.paxton.yanamix.ui.foundation.media.yearRangeLabel
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.focusHighlight
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppPlurals
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.asString
import me.paxton.yanamix.ui.strings.resolveAppPluralString
import me.paxton.yanamix.ui.strings.resolveAppString

@Composable
fun SearchRoute(
    holder: SearchStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val state by holder.state.collectAsState()

    SearchScreen(
        state = state,
        onQueryChange = holder::updateQuery,
        onSearch = holder::search,
        onRetry = holder::retry,
        onSuggestionClick = holder::selectSuggestion,
        onOptionChange = holder::updateOption,
        onFilterChange = holder::updateFilter,
        onSortChange = holder::updateSort,
        onDisplayStyleChange = holder::updateDisplayStyle,
        onResetResultPreferences = holder::resetResultPreferences,
        onMediaClick = onMediaClick,
        onPersonClick = onPersonClick,
    )
}

@Composable
internal fun SearchScreen(
    state: SearchUiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onRetry: () -> Unit,
    onSuggestionClick: (String) -> Unit,
    onOptionChange: (SearchScopeOption, Boolean) -> Unit,
    onFilterChange: (SearchFilterState) -> Unit,
    onSortChange: (SearchSortOption, SearchSortDirection) -> Unit,
    onDisplayStyleChange: (MediaCardDisplayStyle) -> Unit,
    onResetResultPreferences: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val strings = searchStrings()
    Column(modifier = Modifier.fillMaxSize()) {
        SearchHeader(
            query = state.query,
            options = state.options,
            strings = strings,
            onQueryChange = onQueryChange,
            onSearch = onSearch,
            onOptionChange = onOptionChange,
        )

        when (state) {
            is SearchUiState.Idle -> SearchIdle(
                suggestions = state.suggestions,
                strings = strings,
                onSuggestionClick = onSuggestionClick,
                onRetry = onRetry,
            )
            is SearchUiState.Loading -> LoadingState(message = strings.loading)
            is SearchUiState.Content -> SearchResults(
                state = state,
                strings = strings,
                onFilterChange = onFilterChange,
                onSortChange = onSortChange,
                onDisplayStyleChange = onDisplayStyleChange,
                onResetResultPreferences = onResetResultPreferences,
                onMediaClick = onMediaClick,
                onPersonClick = onPersonClick,
            )
            is SearchUiState.Empty -> SearchEmpty(query = state.query, strings = strings)
            is SearchUiState.Error -> ErrorState(
                message = state.error?.let { presentDomainError(it, LocalAppDisplayLanguage.current) }
                    ?: state.messageText?.asString()
                    ?: presentDomainError(DomainError.ExternalFailure(""), LocalAppDisplayLanguage.current),
                onRetry = onRetry,
            )
        }
    }
}

// internal：聚合搜索页（AggregateSearchRoute）复用同一搜索头（关键词输入 + 电影/剧集/演员范围切换），
// 避免与单服务器搜索分叉出两套输入区（ADR-0042 §4）。
@Composable
internal fun SearchHeader(
    query: String,
    options: SearchOptions,
    strings: SearchStrings,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onOptionChange: (SearchScopeOption, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier.padding(horizontal = spacingL, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        Text(
            text = strings.title,
            style = MaterialTheme.typography.headlineMedium,
        )
        YanamixTextField(
            value = query,
            onValueChange = onQueryChange,
            label = strings.keyword,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = { onSearch() },
                onDone = { onSearch() },
            ),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            SearchScopeButton(
                title = strings.movies,
                selected = options.includeMovies,
                onClick = { onOptionChange(SearchScopeOption.Movies, !options.includeMovies) },
            )
            SearchScopeButton(
                title = strings.series,
                selected = options.includeSeries,
                onClick = { onOptionChange(SearchScopeOption.Series, !options.includeSeries) },
            )
            SearchScopeButton(
                title = strings.actors,
                selected = options.includeActors,
                onClick = { onOptionChange(SearchScopeOption.Actors, !options.includeActors) },
            )
        }
    }
}

@Composable
private fun SearchScopeButton(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isUnselectedHover = isHovered && !selected

    YanamixActionSurface(
        onClick = onClick,
        contentDescription = title,
        selected = selected,
        toggleableState = ToggleableState(selected),
        shape = RoundedCornerShape(100.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else if (isUnselectedHover) {
            MaterialTheme.colorScheme.focusHighlight
        } else {
            MaterialTheme.colorScheme.surface
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        border = if (selected || isUnselectedHover) {
            null
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        },
        contentPadding = PaddingValues(horizontal = spacingL, vertical = spacingS),
        interactionSource = interactionSource,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun SearchIdle(
    suggestions: SearchSuggestionUiState,
    strings: SearchStrings,
    onSuggestionClick: (String) -> Unit,
    onRetry: () -> Unit,
) {
    when (suggestions) {
        SearchSuggestionUiState.Loading -> LoadingState(message = strings.loadingSuggestions)
        is SearchSuggestionUiState.Error -> ErrorState(
            message = suggestions.error?.let { presentDomainError(it, LocalAppDisplayLanguage.current) }
                ?: suggestions.messageText?.asString()
                ?: presentDomainError(DomainError.ExternalFailure(""), LocalAppDisplayLanguage.current),
            onRetry = onRetry,
        )
        is SearchSuggestionUiState.Content -> {
            if (suggestions.suggestions.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = strings.idle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.statusLiveRegion(StatusLiveRegionRole.Status),
                    )
                }
            } else {
                SearchSuggestionGrid(
                    suggestions = suggestions.suggestions,
                    onSuggestionClick = onSuggestionClick,
                )
            }
        }
    }
}

@Composable
private fun SearchSuggestionGrid(
    suggestions: List<String>,
    onSuggestionClick: (String) -> Unit,
) {
    val windowSizeClass = LocalWindowSizeClass.current

    // settledSizeClass: 窗口拖动期间保持旧值，拖动停止后才更新，
    // 使尺寸（padding/fontSize/spacing）在拖动期间保持旧值，停止后一次性动画过渡。
    var settledSizeClass by remember { mutableStateOf(windowSizeClass) }

    val chipTextStyle = when (settledSizeClass) {
        WindowSizeClass.Compact -> MaterialTheme.typography.bodyLarge
        WindowSizeClass.Medium -> MaterialTheme.typography.titleSmall
        WindowSizeClass.Expanded -> MaterialTheme.typography.titleMedium
    }
    val targetFontSp = chipTextStyle.fontSize.value
    val animatedFontSp by animateFloatAsState(targetValue = targetFontSp, label = "chipFontSize")
    val animatedTextStyle = chipTextStyle.copy(fontSize = animatedFontSp.sp)

    val targetPadHorizontal = when (settledSizeClass) {
        WindowSizeClass.Compact -> spacingM
        WindowSizeClass.Medium -> spacingL
        WindowSizeClass.Expanded -> 24.dp
    }
    val targetPadVertical = when (settledSizeClass) {
        WindowSizeClass.Compact -> spacingS
        WindowSizeClass.Medium -> spacingM
        WindowSizeClass.Expanded -> spacingM
    }
    val animatedPadHorizontal by animateDpAsState(targetValue = targetPadHorizontal, label = "chipPadH")
    val animatedPadVertical by animateDpAsState(targetValue = targetPadVertical, label = "chipPadV")
    val animatedContentPadding = PaddingValues(
        horizontal = animatedPadHorizontal,
        vertical = animatedPadVertical,
    )

    val targetSpacing = when (settledSizeClass) {
        WindowSizeClass.Compact -> spacingS
        WindowSizeClass.Medium -> spacingS
        WindowSizeClass.Expanded -> spacingM
    }
    val animatedSpacing by animateDpAsState(targetValue = targetSpacing, label = "chipSpacing")

    // 位置动画进度：0f = 旧位置，1f = 新位置。
    // 窗口拖动期间冻结为 0f（渲染旧位置），拖动停止后 animateTo(1f) 滑到新位置。
    val placementProgress = remember { Animatable(1f) }

    // 缓存上一次布局的气泡位置（key=suggestion 文本），用于动画起点。
    val oldPositions = remember { mutableMapOf<String, IntOffset>() }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacingL, vertical = spacingM),
    ) {
        val currentWidth = maxWidth

        // settledWidth: Layout 实际使用的布局宽度。拖动期间保持旧值，
        // 拖动停止 150ms 后才更新为新宽度。
        // 这样拖动期间 Layout 始终用旧宽度计算位置，气泡自然冻结在旧位置，
        // 无需 widthChanged 标志或 snapTo 抢帧——因为布局宽度根本没变，newPositions 不会变。
        // 150ms 是 UI debounce 阈值：短到用户感知不到延迟，长到能跳过拖动过程中的连续帧。
        var settledWidth by remember { mutableStateOf(currentWidth) }

        LaunchedEffect(currentWidth) {
            placementProgress.snapTo(0f)
            kotlinx.coroutines.delay(150)
            settledWidth = currentWidth
            settledSizeClass = windowSizeClass
            placementProgress.animateTo(1f, spring())
        }

        AnimatedFlowSuggestionLayout(
            suggestions = suggestions,
            availableWidth = settledWidth,
            spacing = animatedSpacing,
            animatedTextStyle = animatedTextStyle,
            animatedContentPadding = animatedContentPadding,
            placementProgress = placementProgress.value,
            oldPositions = oldPositions,
            onSuggestionClick = onSuggestionClick,
        )
    }
}

@Composable
private fun AnimatedFlowSuggestionLayout(
    suggestions: List<String>,
    availableWidth: androidx.compose.ui.unit.Dp,
    spacing: androidx.compose.ui.unit.Dp,
    animatedTextStyle: androidx.compose.ui.text.TextStyle,
    animatedContentPadding: PaddingValues,
    placementProgress: Float,
    oldPositions: MutableMap<String, IntOffset>,
    onSuggestionClick: (String) -> Unit,
) {
    val content = @Composable {
        suggestions.forEach { suggestion ->
            YanamixActionSurface(
                onClick = { onSuggestionClick(suggestion) },
                contentDescription = suggestion,
                shape = RoundedCornerShape(100.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                contentPadding = animatedContentPadding,
            ) {
                Text(
                    text = suggestion,
                    style = animatedTextStyle,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }

    androidx.compose.ui.layout.Layout(
        content = content,
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        // widthPx: flow 布局计算用的宽度（settledWidth，拖动期间为旧值）。
        // containerWidthPx: layout() 上报给父布局的宽度（fillMaxWidth 约束值）。
        // 两者在拖动期间可能不同——containerWidthPx 跟随实时容器宽度，widthPx 保持旧值，
        // 使气泡位置在拖动期间冻结，停止后随 settledWidth 更新一次性动画过渡。
        val widthPx = availableWidth.roundToPx()
        val containerWidthPx = if (constraints.maxWidth == Constraints.Infinity) widthPx else constraints.maxWidth
        val spacingPx = spacing.roundToPx()
        val placeables = measurables.map {
            it.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
        }

        // 计算 flow 布局目标位置（居中对齐每行）
        data class ItemPlacement(val x: Int, val y: Int)
        val newPositions = mutableListOf<ItemPlacement>()
        var currentX = 0
        var currentY = 0
        var rowStartIndex = 0
        var rowWidth = 0

        for (i in placeables.indices) {
            val w = placeables[i].width
            if (currentX > 0 && currentX + w > widthPx) {
                // 居中当前行
                val offset = ((widthPx - rowWidth) / 2).coerceAtLeast(0)
                for (j in rowStartIndex until i) {
                    val old = newPositions[j]
                    newPositions[j] = old.copy(x = old.x + offset)
                }
                currentX = 0
                currentY += placeables[i].height + spacingPx
                rowStartIndex = i
                rowWidth = 0
            }
            newPositions.add(ItemPlacement(currentX, currentY))
            currentX += w + spacingPx
            rowWidth += w + if (i > rowStartIndex) spacingPx else 0
        }
        // 居中最后一行
        if (rowStartIndex < placeables.size) {
            val offset = ((widthPx - rowWidth) / 2).coerceAtLeast(0)
            for (j in rowStartIndex until placeables.size) {
                val old = newPositions[j]
                newPositions[j] = old.copy(x = old.x + offset)
            }
        }

        val totalHeight = if (placeables.isEmpty()) {
            0
        } else {
            currentY + placeables.last().height
        }

        // 记录新位置到缓存（供下次动画起点用）
        if (placementProgress >= 1f) {
            suggestions.forEachIndexed { i, suggestion ->
                oldPositions[suggestion] = IntOffset(newPositions[i].x, newPositions[i].y)
            }
        }

        layout(containerWidthPx, totalHeight) {
            val progress = placementProgress
            suggestions.forEachIndexed { i, suggestion ->
                val new = newPositions[i]
                val old = oldPositions[suggestion] ?: IntOffset(new.x, new.y)
                val interpolatedX = (old.x + (new.x - old.x) * progress).roundToInt()
                val interpolatedY = (old.y + (new.y - old.y) * progress).roundToInt()
                placeables[i].place(interpolatedX, interpolatedY)
            }
        }
    }
}

@Composable
private fun SearchEmpty(query: String, strings: SearchStrings) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = strings.empty(query),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.statusLiveRegion(StatusLiveRegionRole.Status),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchResults(
    state: SearchUiState.Content,
    strings: SearchStrings,
    onFilterChange: (SearchFilterState) -> Unit,
    onSortChange: (SearchSortOption, SearchSortDirection) -> Unit,
    onDisplayStyleChange: (MediaCardDisplayStyle) -> Unit,
    onResetResultPreferences: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    var openSheet by remember { mutableStateOf<SearchSheet?>(null) }
    val displayResults = applySearchResultView(
        results = state.rawResults,
        filter = state.filter,
        sortOption = state.sortOption,
        sortDirection = state.sortDirection,
    )
    Column(modifier = Modifier.fillMaxSize()) {
        SearchResultToolbar(
            strings = strings,
            resultCount = displayResults.size,
            onFilterClick = { openSheet = SearchSheet.Filter },
            onSortClick = { openSheet = SearchSheet.Sort },
            onDisplayClick = { openSheet = SearchSheet.Display },
        )
        if (displayResults.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = strings.filteredEmpty,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.statusLiveRegion(StatusLiveRegionRole.Status),
                )
            }
        } else {
            SearchResultList(
                results = displayResults,
                displayStyle = state.displayStyle,
                strings = strings,
                onMediaClick = onMediaClick,
                onPersonClick = onPersonClick,
            )
        }
    }

    when (openSheet) {
        SearchSheet.Filter -> YanamixModalSheet(onDismissRequest = { openSheet = null }) {
            var draftFavoriteOnly by remember(state.filter) { mutableStateOf(state.filter.favoriteOnly) }
            var draftSelectedTypes by remember(state.filter) { mutableStateOf(state.filter.selectedTypes) }
            MediaItemFilterSheet(
                filter = state.filter.toMediaItemFilterState(),
                options = (state.filterOptions as? SearchFilterOptionsUiState.Content)
                    ?.options
                    ?.toMediaItemFilterOptions()
                    ?: MediaItemFilterOptions(),
                onApply = { mediaFilter ->
                    onFilterChange(
                        SearchFilterState(
                            selectedTypes = draftSelectedTypes,
                            favoriteOnly = draftFavoriteOnly,
                        ).withMediaItemFilter(mediaFilter),
                    )
                },
                onConfirm = { openSheet = null },
                onReset = {
                    draftFavoriteOnly = false
                    draftSelectedTypes = SearchResultType.entries.toSet()
                },
                extraControls = {
                    FavoriteOnlyRow(
                        checked = draftFavoriteOnly,
                        strings = strings,
                        onCheckedChange = { draftFavoriteOnly = it },
                    )
                },
                optionsLoadingMessage = if (state.filterOptions is SearchFilterOptionsUiState.Loading) {
                    strings.loadingFilterOptions
                } else {
                    null
                },
                optionsErrorMessage = (state.filterOptions as? SearchFilterOptionsUiState.Error)
                    ?.error
                    ?.let { presentDomainError(it, LocalAppDisplayLanguage.current) },
            )
        }
        SearchSheet.Sort -> YanamixModalSheet(onDismissRequest = { openSheet = null }) {
            SortSheet(
                sortOption = state.sortOption,
                sortDirection = state.sortDirection,
                strings = strings,
                onSortChange = onSortChange,
            )
        }
        SearchSheet.Display -> YanamixModalSheet(onDismissRequest = { openSheet = null }) {
            MediaCardDisplayStyleSheet(
                selected = state.displayStyle,
                onSelect = onDisplayStyleChange,
            )
        }
        null -> Unit
    }
}

internal const val SearchResultCountLiveRegionTag = "search-result-count-live-region"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchResultToolbar(
    strings: SearchStrings,
    resultCount: Int,
    onFilterClick: () -> Unit,
    onSortClick: () -> Unit,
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
                modifier = Modifier.testTag(SearchResultCountLiveRegionTag),
            )
        }
        YanamixIconButton(onClick = onFilterClick, contentDescription = strings.filter) {
            Icon(Icons.Filled.FilterList, contentDescription = null)
        }
        YanamixIconButton(onClick = onSortClick, contentDescription = strings.sort) {
            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null)
        }
        YanamixIconButton(onClick = onDisplayClick, contentDescription = strings.display) {
            Icon(Icons.Filled.ViewAgenda, contentDescription = null)
        }
    }
}

@Composable
private fun SearchResultList(
    results: List<SearchResult>,
    displayStyle: MediaCardDisplayStyle,
    strings: SearchStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    when (displayStyle) {
        MediaCardDisplayStyle.List -> YanamixList(verticalArrangement = Arrangement.spacedBy(spacingS)) {
            items(results.size, key = { results[it].stableKey() }) { index ->
                SearchResultRow(result = results[index], strings = strings, onMediaClick = onMediaClick, onPersonClick = onPersonClick)
            }
        }
        // 海报网格：直接复用媒体库 [LibraryMediaPosterCard]。
        MediaCardDisplayStyle.PosterGrid -> YanamixMediaGrid(
            minCellWidth = LibraryMediaPosterCardMinCellWidth,
            modifier = Modifier.fillMaxSize(),
        ) {
            items(results, key = { it.stableKey() }) { result ->
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    SearchLibraryPosterCard(
                        result = result,
                        strings = strings,
                        onMediaClick = onMediaClick,
                        onPersonClick = onPersonClick,
                    )
                }
            }
        }
        MediaCardDisplayStyle.BackdropCards -> YanamixMediaGrid(minCellWidth = 280.dp, modifier = Modifier.fillMaxSize()) {
            items(results, key = { it.stableKey() }) { result ->
                SearchLandscapeCard(
                    result = result,
                    displayStyle = displayStyle,
                    strings = strings,
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                )
            }
        }
        MediaCardDisplayStyle.BannerCards -> YanamixMediaGrid(minCellWidth = 360.dp, modifier = Modifier.fillMaxSize()) {
            items(results, key = { it.stableKey() }) { result ->
                SearchLandscapeCard(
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
private fun SearchResultRow(
    result: SearchResult,
    strings: SearchStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    YanamixHighlightableCard(
        onClick = { result.open(onMediaClick, onPersonClick) },
        modifier = Modifier.fillMaxWidth(),
        contentDescription = result.title(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "rowImageScale",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // List 样式同样渲染角标：集数仅剧集（电影不传），评分有即显示；Person 无 item 故两值均 null。
            val mediaItem = (result as? SearchResult.Media)?.item
            // 只要图不要题注：标题/副标题由右侧列承载，用 MediaPoster 会让同一标题在行内重复出现。
            MediaPosterImage(
                images = result.images(),
                contentDescription = result.title(),
                imageScale = imageScale,
                episodeCount = mediaItem?.episodeCountIfSeries(),
                communityRating = mediaItem?.communityRating,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = result.title(),
                    style = MaterialTheme.typography.titleMedium,
                    // 卡片主标题统一加重字重，与下方 bodySmall 低强调副标题拉开层级（见 cardTitleFontWeight）。
                    fontWeight = cardTitleFontWeight,
                )
                Text(
                    text = result.subtitle(strings),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 搜索海报格：媒体项走 [LibraryMediaPosterCard]；演员同组件，副标题为演员标签。 */
@Composable
private fun SearchLibraryPosterCard(
    result: SearchResult,
    strings: SearchStrings,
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
            subtitle = strings.actorResult,
            onClick = { result.open(onMediaClick, onPersonClick) },
        )
    }
}

@Composable
private fun SearchLandscapeCard(
    result: SearchResult,
    displayStyle: MediaCardDisplayStyle,
    strings: SearchStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val aspectRatio = if (displayStyle == MediaCardDisplayStyle.BannerCards) 4f else 16f / 9f
    val imageUrl = when (displayStyle) {
        MediaCardDisplayStyle.BannerCards -> result.imageUrl(MediaImageKind.Banner)
        else -> result.imageUrl(MediaImageKind.Backdrop)
            ?: result.imageUrl(MediaImageKind.Thumbnail)
            ?: result.imageUrl(MediaImageKind.Primary)
    }
    YanamixHighlightableCard(
        onClick = { result.open(onMediaClick, onPersonClick) },
        modifier = Modifier.fillMaxWidth(),
        contentDescription = result.title(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "landscapeImageScale",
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
                // 四种样式（含横幅 BannerCards）统一加角标：集数仅剧集，评分有即显示。
                posterBadges(result)
            }
            SearchResultCaption(result = result, strings = strings)
        }
    }
}

@Composable
private fun SearchResultCaption(
    result: SearchResult,
    strings: SearchStrings,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(top = spacingXS),
    ) {
        Text(
            text = result.title(),
            style = MaterialTheme.typography.titleSmall,
            // 卡片主标题统一加重字重：横版 / 横幅卡与海报格切换显示样式时字重不应跳变（见 cardTitleFontWeight）。
            fontWeight = cardTitleFontWeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = result.subtitle(strings),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun FavoriteOnlyRow(
    checked: Boolean,
    strings: SearchStrings,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = spacingL, vertical = spacingS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = strings.favoriteOnly,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SortSheet(
    sortOption: SearchSortOption,
    sortDirection: SearchSortDirection,
    strings: SearchStrings,
    onSortChange: (SearchSortOption, SearchSortDirection) -> Unit,
) {
    SheetContent(title = strings.sort) {
        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            SearchSortOption.entries.forEach { option ->
                YanamixSelectionRow(
                    title = strings.sortLabel(option),
                    selected = option == sortOption,
                    onClick = { onSortChange(option, sortDirection) },
                )
            }
        }
        SheetSectionTitle(strings.sortDirection)
        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            SearchSortDirection.entries.forEach { direction ->
                YanamixSelectionRow(
                    title = strings.directionLabel(direction),
                    selected = direction == sortDirection,
                    enabled = sortOption != SearchSortOption.Relevance && sortOption != SearchSortOption.Playback,
                    onClick = { onSortChange(sortOption, direction) },
                )
            }
        }
        Spacer(modifier = Modifier.height(spacingL))
    }
}

@Composable
private fun SheetContent(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(spacingXS)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .padding(horizontal = spacingL, vertical = spacingS)
                .semantics { heading() },
        )
        content()
    }
}

@Composable
private fun SheetSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier
            .padding(horizontal = spacingL, vertical = spacingS)
            .semantics { heading() },
    )
}

private enum class SearchSheet { Filter, Sort, Display }

private fun SearchResult.subtitle(strings: SearchStrings): String = when (this) {
    is SearchResult.Media -> {
        val typeName = strings.mediaTypeLabel(item.type)
        val yearLabel = item.searchYearRangeLabel(strings.ongoingPresent)
        yearLabel?.let { "$typeName · $it" } ?: typeName
    }
    is SearchResult.Person -> strings.actorResult
}

internal fun MediaItem.searchYearRangeLabel(ongoingPresent: String): String? =
    yearRangeLabel(ongoingPresent)

// 海报角标：集数仅剧集（电影不传），评分有即显示。Person 无角标。
@Composable
private fun BoxScope.posterBadges(result: SearchResult) {
    val item = (result as? SearchResult.Media)?.item ?: return
    MediaPosterBadges(
        episodeCount = item.episodeCountIfSeries(),
        communityRating = item.communityRating,
    )
}

@Composable
internal fun searchStrings(): SearchStrings = resolveSearchStrings(LocalAppDisplayLanguage.current)

internal fun resolveSearchStrings(language: AppDisplayLanguage): SearchStrings {
    return SearchStrings(
        title = resolveAppString(language, AppStrings.search_title),
        keyword = resolveAppString(language, AppStrings.search_keyword),
        loading = resolveAppString(language, AppStrings.search_loading),
        loadingSuggestions = resolveAppString(language, AppStrings.search_loading_suggestions),
        idle = resolveAppString(language, AppStrings.search_idle),
        filter = resolveAppString(language, AppStrings.common_filter),
        sort = resolveAppString(language, AppStrings.common_sort),
        display = resolveAppString(language, AppStrings.common_display_style),
        movies = resolveAppString(language, AppStrings.common_media_movies),
        series = resolveAppString(language, AppStrings.common_media_series),
        actors = resolveAppString(language, AppStrings.common_media_actors),
        favoriteOnly = resolveAppString(language, AppStrings.search_favorite_only),
        sortDirection = resolveAppString(language, AppStrings.common_sort_direction),
        filteredEmpty = resolveAppString(language, AppStrings.search_filtered_empty),
        loadingFilterOptions = resolveAppString(language, AppStrings.search_loading_filter_options),
        actorResult = resolveAppString(language, AppStrings.common_media_actors),
        ongoingPresent = resolveAppString(language, AppStrings.common_ongoing_present),
        empty = { query -> resolveAppString(language, AppStrings.search_empty_for_query, query) },
        resultCount = { count -> resolveAppPluralString(language, AppPlurals.search_result_count, count, count) },
        episodeCount = { count -> resolveAppPluralString(language, AppPlurals.common_episode_count, count, count) },
        sortRelevance = resolveAppString(language, AppStrings.search_sort_relevance),
        sortTitle = resolveAppString(language, AppStrings.search_sort_title),
        sortYear = resolveAppString(language, AppStrings.common_filter_years),
        sortPlayback = resolveAppString(language, AppStrings.common_filter_playback_status),
        sortAscending = resolveAppString(language, AppStrings.common_sort_ascending),
        sortDescending = resolveAppString(language, AppStrings.common_sort_descending),
    )
}

internal data class SearchStrings(
    val title: String,
    val keyword: String,
    val loading: String,
    val loadingSuggestions: String,
    val idle: String,
    val filter: String,
    val sort: String,
    val display: String,
    val movies: String,
    val series: String,
    val actors: String,
    val favoriteOnly: String,
    val sortDirection: String,
    val filteredEmpty: String,
    val loadingFilterOptions: String,
    val actorResult: String,
    val ongoingPresent: String,
    val empty: (String) -> String,
    val resultCount: (Int) -> String,
    val episodeCount: (Int) -> String,
    val sortRelevance: String,
    val sortTitle: String,
    val sortYear: String,
    val sortPlayback: String,
    val sortAscending: String,
    val sortDescending: String,
) {
    fun mediaTypeLabel(type: MediaType): String = when (type) {
        MediaType.Movie -> movies
        MediaType.Series -> series
        else -> type.name
    }

    fun sortLabel(option: SearchSortOption): String = when (option) {
        SearchSortOption.Relevance -> sortRelevance
        SearchSortOption.Title -> sortTitle
        SearchSortOption.Year -> sortYear
        SearchSortOption.Playback -> sortPlayback
    }

    fun directionLabel(direction: SearchSortDirection): String = when (direction) {
        SearchSortDirection.Ascending -> sortAscending
        SearchSortDirection.Descending -> sortDescending
    }
}

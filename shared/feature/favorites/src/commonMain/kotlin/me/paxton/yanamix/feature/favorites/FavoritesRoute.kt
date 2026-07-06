package me.paxton.yanamix.feature.favorites

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixCheckboxRow
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixMediaGrid
import me.paxton.yanamix.ui.foundation.component.YanamixModalSheet
import me.paxton.yanamix.ui.foundation.component.YanamixSelectionRow
import me.paxton.yanamix.ui.foundation.component.YanamixTextButton
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.posterWidth
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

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
        onMediaClick = onMediaClick,
        onPersonClick = onPersonClick,
        onEpisodeClick = onEpisodeClick,
    )
}

/**
 * 收藏页状态持有者（ADR-0037）。
 *
 * - 五个分区标签（电影 / 剧集 / 演员 / 集 / 季）各自独立查询、独立缓存于本次访问内。
 * - 每个标签的展示样式（海报 2:3 ⇄ 背景 16:9）单独持久化，键为 `favorites.<tab>.displayStyle`；
 *   「集」标签固定为 16:9 集卡片版式，无展示样式切换（ADR-0037）。
 * - 筛选选项从「当前标签已加载的收藏结果」本地聚合（复用 [availableFilters]），不请求整库筛选端点。
 * - 不做排序，不提供「仅收藏」开关（收藏页本身即收藏集合）。
 */
class FavoritesStateHolder(
    private val mediaRepo: MediaRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
    private val readSetting: suspend (String) -> String? = { null },
    private val writeSetting: suspend (String, String?) -> Unit = { _, _ -> },
) {
    private val _state = MutableStateFlow(FavoritesUiState())
    val state: StateFlow<FavoritesUiState> = _state.asStateFlow()

    init {
        scope.launch {
            // 仅可切换展示样式的标签需要读取持久化值；「集」标签固定版式，跳过。
            val styles = buildMap {
                FavoritesTab.entries.filter { it.supportsDisplayStyle }.forEach { tab ->
                    val stored = readSetting(tab.displayStyleKey)
                        ?.let(FavoritesDisplayStyle::fromStorageValue)
                        ?: FavoritesDisplayStyle.Poster
                    put(tab, stored)
                }
            }
            _state.value = _state.value.copy(displayStyles = styles)
        }
        scope.launch { load(_state.value.selectedTab) }
    }

    fun selectTab(tab: FavoritesTab) {
        if (tab == _state.value.selectedTab) return
        _state.value = _state.value.copy(selectedTab = tab)
        // 本次访问内已加载过则复用缓存，不重复请求。
        if (_state.value.tabStates[tab] == null) {
            scope.launch { load(tab) }
        }
    }

    fun updateFilter(filter: FavoritesFilterState) {
        val tab = _state.value.selectedTab
        val current = _state.value.tabStates[tab]
        if (current is FavoritesTabState.Content) {
            _state.value = _state.value.withTabState(tab, current.copy(filter = filter))
        }
    }

    fun updateDisplayStyle(style: FavoritesDisplayStyle) {
        val tab = _state.value.selectedTab
        if (!tab.supportsDisplayStyle) return
        _state.value = _state.value.copy(
            displayStyles = _state.value.displayStyles + (tab to style),
        )
        scope.launch { writeSetting(tab.displayStyleKey, style.storageValue) }
    }

    fun retry() {
        scope.launch { load(_state.value.selectedTab) }
    }

    private suspend fun load(tab: FavoritesTab) {
        _state.value = _state.value.withTabState(tab, FavoritesTabState.Loading)
        val query = MediaQuery(
            serverId = serverId,
            mediaTypes = tab.mediaTypes,
            favoritePeople = tab.favoritePeople,
        )
        val nextState = when (val result = mediaRepo.favorites(query)) {
            is DomainResult.Success -> FavoritesTabState.Content(
                rawResults = result.value,
                filterOptions = result.value.availableFilters(),
            )
            is DomainResult.Failure -> FavoritesTabState.Error(result.error.message)
        }
        _state.value = _state.value.withTabState(tab, nextState)
    }
}

enum class FavoritesTab(
    val mediaTypes: Set<MediaType>,
    val favoritePeople: Boolean,
    val storageKey: String,
    val supportsDisplayStyle: Boolean,
) {
    Movies(setOf(MediaType.Movie), false, "movies", true),
    Series(setOf(MediaType.Series), false, "series", true),
    Actors(emptySet(), true, "actors", true),
    Episodes(setOf(MediaType.Episode), false, "episodes", false),
    Seasons(setOf(MediaType.Season), false, "seasons", true);

    val displayStyleKey: String get() = "favorites.$storageKey.displayStyle"
}

enum class FavoritesDisplayStyle(val storageValue: String) {
    Poster("poster"),
    Backdrop("backdrop");

    companion object {
        fun fromStorageValue(value: String): FavoritesDisplayStyle? =
            entries.firstOrNull { it.storageValue == value }
    }
}

data class FavoritesUiState(
    val selectedTab: FavoritesTab = FavoritesTab.Movies,
    val tabStates: Map<FavoritesTab, FavoritesTabState> = emptyMap(),
    val displayStyles: Map<FavoritesTab, FavoritesDisplayStyle> = emptyMap(),
) {
    val currentTabState: FavoritesTabState
        get() = tabStates[selectedTab] ?: FavoritesTabState.Loading

    fun displayStyleFor(tab: FavoritesTab): FavoritesDisplayStyle =
        displayStyles[tab] ?: FavoritesDisplayStyle.Poster

    fun withTabState(tab: FavoritesTab, tabState: FavoritesTabState): FavoritesUiState =
        copy(tabStates = tabStates + (tab to tabState))
}

sealed interface FavoritesTabState {
    data object Loading : FavoritesTabState
    data class Content(
        val rawResults: List<SearchResult>,
        val filterOptions: AvailableFavoritesFilters,
        val filter: FavoritesFilterState = FavoritesFilterState(),
    ) : FavoritesTabState
    data class Error(val message: String) : FavoritesTabState
}

data class FavoritesFilterState(
    val selectedGenres: Set<String> = emptySet(),
    val selectedTags: Set<String> = emptySet(),
    val selectedYears: Set<Int> = emptySet(),
    val selectedYearDecades: Set<Int> = emptySet(),
    val selectedRatings: Set<String> = emptySet(),
    val playback: FavoritesPlaybackFilter = FavoritesPlaybackFilter.All,
)

enum class FavoritesPlaybackFilter { All, Unwatched, InProgress, Watched }

data class AvailableFavoritesFilters(
    val genres: List<String>,
    val tags: List<String>,
    val years: List<Int>,
    val yearDecades: List<Int>,
    val ratings: List<String>,
)

@Composable
private fun FavoritesScreen(
    state: FavoritesUiState,
    onTabSelected: (FavoritesTab) -> Unit,
    onFilterChange: (FavoritesFilterState) -> Unit,
    onDisplayStyleChange: (FavoritesDisplayStyle) -> Unit,
    onRetry: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    val strings = favoritesStrings()
    Column(modifier = Modifier.fillMaxSize()) {
        FavoritesHeader(
            selectedTab = state.selectedTab,
            strings = strings,
            onTabSelected = onTabSelected,
        )
        when (val tabState = state.currentTabState) {
            FavoritesTabState.Loading -> LoadingState(message = strings.loading)
            is FavoritesTabState.Error -> ErrorState(message = tabState.message, onRetry = onRetry)
            is FavoritesTabState.Content -> FavoritesContent(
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

@Composable
private fun FavoritesHeader(
    selectedTab: FavoritesTab,
    strings: FavoritesStrings,
    onTabSelected: (FavoritesTab) -> Unit,
) {
    Column(
        modifier = Modifier.padding(horizontal = spacingL, vertical = spacingM),
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        Text(
            text = strings.title,
            style = MaterialTheme.typography.headlineMedium,
        )
        me.paxton.yanamix.ui.foundation.component.YanamixSegmentedControl(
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
    displayStyle: FavoritesDisplayStyle,
    strings: FavoritesStrings,
    onFilterChange: (FavoritesFilterState) -> Unit,
    onDisplayStyleChange: (FavoritesDisplayStyle) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    var filterSheetOpen by remember { mutableStateOf(false) }
    val displayResults = applyFavoritesResultView(content.rawResults, content.filter)
    Column(modifier = Modifier.fillMaxSize()) {
        FavoritesToolbar(
            resultCount = displayResults.size,
            // 「集」标签固定 16:9 集卡片版式，不显示展示样式切换按钮；其余标签均可切换（ADR-0037）。
            showDisplayToggle = tab.supportsDisplayStyle,
            displayStyle = displayStyle,
            strings = strings,
            onFilterClick = { filterSheetOpen = true },
            onToggleDisplay = {
                onDisplayStyleChange(
                    if (displayStyle == FavoritesDisplayStyle.Poster) {
                        FavoritesDisplayStyle.Backdrop
                    } else {
                        FavoritesDisplayStyle.Poster
                    },
                )
            },
        )
        if (displayResults.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = strings.empty,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            YanamixMediaGrid(minCellWidth = posterWidth, modifier = Modifier.fillMaxSize()) {
                items(displayResults, key = { it.stableKey() }) { result ->
                    FavoritesCard(
                        tab = tab,
                        result = result,
                        displayStyle = displayStyle,
                        strings = strings,
                        onMediaClick = onMediaClick,
                        onPersonClick = onPersonClick,
                        onEpisodeClick = onEpisodeClick,
                    )
                }
            }
        }
    }

    if (filterSheetOpen) {
        YanamixModalSheet(onDismissRequest = { filterSheetOpen = false }) {
            FavoritesFilterSheet(
                filter = content.filter,
                options = content.filterOptions,
                strings = strings,
                onApply = onFilterChange,
                onConfirm = { filterSheetOpen = false },
            )
        }
    }
}

@Composable
private fun FavoritesToolbar(
    resultCount: Int,
    showDisplayToggle: Boolean,
    displayStyle: FavoritesDisplayStyle,
    strings: FavoritesStrings,
    onFilterClick: () -> Unit,
    onToggleDisplay: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL, vertical = spacingS),
        horizontalArrangement = Arrangement.spacedBy(spacingS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = strings.resultCount(resultCount),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        YanamixIconButton(onClick = onFilterClick, contentDescription = strings.filter) {
            Icon(Icons.Filled.FilterList, contentDescription = null)
        }
        if (showDisplayToggle) {
            YanamixIconButton(
                onClick = onToggleDisplay,
                contentDescription = strings.displayStyleLabel(displayStyle),
            ) {
                Icon(Icons.Filled.ViewAgenda, contentDescription = null)
            }
        }
    }
}

@Composable
private fun FavoritesCard(
    tab: FavoritesTab,
    result: SearchResult,
    displayStyle: FavoritesDisplayStyle,
    strings: FavoritesStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    when {
        // 「集」标签：固定 16:9 集卡片，主标题=剧名，副标题=SxEx + 集标题（ADR-0037）。
        tab == FavoritesTab.Episodes -> FavoritesEpisodeCard(
            result = result,
            strings = strings,
            onEpisodeClick = onEpisodeClick,
            onMediaClick = onMediaClick,
        )
        displayStyle == FavoritesDisplayStyle.Backdrop -> FavoritesBackdropCard(
            tab = tab,
            result = result,
            strings = strings,
            onMediaClick = onMediaClick,
            onPersonClick = onPersonClick,
        )
        tab == FavoritesTab.Actors -> FavoritesActorCard(
            result = result,
            onPersonClick = onPersonClick,
        )
        else -> FavoritesPosterCard(
            result = result,
            strings = strings,
            onMediaClick = onMediaClick,
        )
    }
}

@Composable
private fun FavoritesPosterCard(
    result: SearchResult,
    strings: FavoritesStrings,
    onMediaClick: (MediaRef) -> Unit,
) {
    val ref = result.mediaItem()?.ref
    YanamixHighlightableCard(
        onClick = { ref?.let(onMediaClick) },
        enabled = ref != null,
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
            label = "favoritePosterImageScale",
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .graphicsLayer(scaleX = imageScale, scaleY = imageScale)
                    .clip(RoundedCornerShape(cornerRadiusM))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                result.imageUrl(MediaImageKind.Primary)?.let { url ->
                    AsyncMediaImage(
                        url = url,
                        contentDescription = result.title(),
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
            FavoritesCaption(title = result.title(), subtitle = result.subtitle(strings))
        }
    }
}

@Composable
private fun FavoritesActorCard(
    result: SearchResult,
    onPersonClick: (PersonRef) -> Unit,
) {
    val personRef = (result as? SearchResult.Person)?.person?.ref
    YanamixHighlightableCard(
        onClick = { personRef?.let(onPersonClick) },
        enabled = personRef != null,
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
            label = "favoriteActorImageScale",
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .graphicsLayer(scaleX = imageScale, scaleY = imageScale)
                    .clip(RoundedCornerShape(cornerRadiusM))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                result.imageUrl(MediaImageKind.Primary)?.let { url ->
                    AsyncMediaImage(
                        url = url,
                        contentDescription = result.title(),
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
            FavoritesCaption(title = result.title(), subtitle = null)
        }
    }
}

@Composable
private fun FavoritesEpisodeCard(
    result: SearchResult,
    strings: FavoritesStrings,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
) {
    val item = result.mediaItem()
    val episodeRef = item?.ref
    val seriesRef = item?.seriesRef
    YanamixHighlightableCard(
        onClick = {
            when {
                episodeRef != null && seriesRef != null -> onEpisodeClick(seriesRef, episodeRef)
                episodeRef != null -> onMediaClick(episodeRef)
            }
        },
        enabled = episodeRef != null,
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
            label = "favoriteEpisodeImageScale",
        )
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .graphicsLayer(scaleX = imageScale, scaleY = imageScale)
                    .clip(RoundedCornerShape(cornerRadiusM))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                val url = result.imageUrl(MediaImageKind.Primary)
                    ?: result.imageUrl(MediaImageKind.Thumbnail)
                    ?: result.imageUrl(MediaImageKind.Backdrop)
                if (url != null) {
                    AsyncMediaImage(
                        url = url,
                        contentDescription = result.title(),
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                if (item?.watchedState?.status == WatchStatus.Watched) {
                    Text(
                        text = strings.watched,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(spacingXS)
                            .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(cornerRadiusM))
                            .padding(horizontal = spacingXS),
                    )
                }
            }
            Text(
                text = item?.episodeMainTitle() ?: result.title(),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacingXS),
            )
            item?.episodeSubtitle()?.let { subtitle ->
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FavoritesBackdropCard(
    tab: FavoritesTab,
    result: SearchResult,
    strings: FavoritesStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val imageUrl = result.imageUrl(MediaImageKind.Backdrop)
        ?: result.imageUrl(MediaImageKind.Thumbnail)
        ?: result.imageUrl(MediaImageKind.Primary)
    YanamixHighlightableCard(
        onClick = { result.open(tab, onMediaClick, onPersonClick) },
        enabled = result.isClickable(),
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
            label = "favoriteBackdropImageScale",
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .graphicsLayer(scaleX = imageScale, scaleY = imageScale)
                    .clip(RoundedCornerShape(cornerRadiusM))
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
            }
            FavoritesCaption(title = result.title(), subtitle = result.subtitle(strings))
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

// region 筛选面板

@Composable
private fun FavoritesFilterSheet(
    filter: FavoritesFilterState,
    options: AvailableFavoritesFilters,
    strings: FavoritesStrings,
    onApply: (FavoritesFilterState) -> Unit,
    onConfirm: () -> Unit,
) {
    var draftFilter by remember(filter) { mutableStateOf(filter) }
    var activePicker by remember { mutableStateOf<FavoritesFilterPicker?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = spacingL),
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL, vertical = spacingS),
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.filter,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            YanamixTextButton(text = strings.resetDefaults, onClick = { draftFilter = FavoritesFilterState() })
            YanamixButton(
                text = strings.confirm,
                onClick = {
                    onApply(draftFilter)
                    onConfirm()
                },
            )
        }
        FavoritesPlaybackField(
            playback = draftFilter.playback,
            strings = strings,
            onPlaybackChange = { draftFilter = draftFilter.copy(playback = it) },
        )
        FavoritesPickerRow(
            title = strings.type,
            selectedLabels = options.genres.filter { it in draftFilter.selectedGenres },
            onClick = { activePicker = FavoritesFilterPicker.Genres },
        )
        FavoritesPickerRow(
            title = strings.tags,
            selectedLabels = options.tags.filter { it in draftFilter.selectedTags },
            onClick = { activePicker = FavoritesFilterPicker.Tags },
        )
        FavoritesPickerRow(
            title = strings.years,
            selectedLabels = options.yearDecades
                .filter { it in draftFilter.selectedYearDecades }
                .map { strings.decadeLabel(it) } +
                options.years.filter { it in draftFilter.selectedYears }.map { it.toString() },
            onClick = { activePicker = FavoritesFilterPicker.Years },
        )
        FavoritesPickerRow(
            title = strings.officialRating,
            selectedLabels = options.ratings.filter { it in draftFilter.selectedRatings },
            onClick = { activePicker = FavoritesFilterPicker.Ratings },
        )
    }

    when (activePicker) {
        FavoritesFilterPicker.Genres -> FavoritesMultiSelectDialog(
            title = strings.type,
            items = options.genres,
            selectedItems = draftFilter.selectedGenres,
            strings = strings,
            onSelectionChange = { draftFilter = draftFilter.copy(selectedGenres = it) },
            onDismiss = { activePicker = null },
        )
        FavoritesFilterPicker.Tags -> FavoritesMultiSelectDialog(
            title = strings.tags,
            items = options.tags,
            selectedItems = draftFilter.selectedTags,
            strings = strings,
            onSelectionChange = { draftFilter = draftFilter.copy(selectedTags = it) },
            onDismiss = { activePicker = null },
        )
        FavoritesFilterPicker.Years -> FavoritesYearDialog(
            decades = options.yearDecades,
            years = options.years,
            selectedDecades = draftFilter.selectedYearDecades,
            selectedYears = draftFilter.selectedYears,
            strings = strings,
            onDecadeSelectionChange = { draftFilter = draftFilter.copy(selectedYearDecades = it) },
            onYearSelectionChange = { draftFilter = draftFilter.copy(selectedYears = it) },
            onDismiss = { activePicker = null },
        )
        FavoritesFilterPicker.Ratings -> FavoritesMultiSelectDialog(
            title = strings.officialRating,
            items = options.ratings,
            selectedItems = draftFilter.selectedRatings,
            strings = strings,
            onSelectionChange = { draftFilter = draftFilter.copy(selectedRatings = it) },
            onDismiss = { activePicker = null },
        )
        null -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FavoritesPlaybackField(
    playback: FavoritesPlaybackFilter,
    strings: FavoritesStrings,
    onPlaybackChange: (FavoritesPlaybackFilter) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL)) {
        Column(verticalArrangement = Arrangement.spacedBy(spacingXS)) {
            Text(
                text = strings.playbackStatus,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            YanamixActionSurface(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
                contentDescription = strings.playbackStatus,
                shape = RoundedCornerShape(cornerRadiusM),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                contentPadding = PaddingValues(horizontal = spacingM, vertical = spacingM),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = strings.playbackFieldValue(playback),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(imageVector = Icons.Filled.ArrowDropDown, contentDescription = null)
                }
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            FavoritesPlaybackFilter.entries.forEach { item ->
                DropdownMenuItem(
                    text = { Text(strings.playbackFieldValue(item)) },
                    onClick = {
                        onPlaybackChange(item)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun FavoritesPickerRow(
    title: String,
    selectedLabels: List<String>,
    onClick: () -> Unit,
) {
    YanamixActionSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        contentDescription = title,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(horizontal = spacingL, vertical = spacingM),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(spacingS)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Icon(imageVector = Icons.Filled.Add, contentDescription = null)
            }
            if (selectedLabels.isNotEmpty()) {
                Text(
                    text = selectedLabels.joinToString("、"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FavoritesMultiSelectDialog(
    title: String,
    items: List<String>,
    selectedItems: Set<String>,
    strings: FavoritesStrings,
    onSelectionChange: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        confirmButton = { YanamixButton(text = strings.confirm, onClick = onDismiss) },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            items.forEach { item ->
                YanamixCheckboxRow(
                    title = item,
                    checked = item in selectedItems,
                    onCheckedChange = { checked -> onSelectionChange(selectedItems.toggle(item, checked)) },
                )
            }
        }
    }
}

@Composable
private fun FavoritesYearDialog(
    decades: List<Int>,
    years: List<Int>,
    selectedDecades: Set<Int>,
    selectedYears: Set<Int>,
    strings: FavoritesStrings,
    onDecadeSelectionChange: (Set<Int>) -> Unit,
    onYearSelectionChange: (Set<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    YanamixDialog(
        title = strings.years,
        onDismissRequest = onDismiss,
        confirmButton = { YanamixButton(text = strings.confirm, onClick = onDismiss) },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            Text(
                text = strings.decades,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS),
            )
            decades.forEach { decade ->
                YanamixCheckboxRow(
                    title = strings.decadeLabel(decade),
                    checked = decade in selectedDecades,
                    onCheckedChange = { checked -> onDecadeSelectionChange(selectedDecades.toggle(decade, checked)) },
                )
            }
            Text(
                text = strings.years,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS),
            )
            years.forEach { year ->
                YanamixCheckboxRow(
                    title = year.toString(),
                    checked = year in selectedYears,
                    onCheckedChange = { checked -> onYearSelectionChange(selectedYears.toggle(year, checked)) },
                )
            }
            Spacer(modifier = Modifier.height(spacingL))
        }
    }
}

private enum class FavoritesFilterPicker { Genres, Tags, Years, Ratings }

// endregion

// region 数据处理

internal fun List<SearchResult>.availableFilters(): AvailableFavoritesFilters {
    val years = mapNotNull { (it as? SearchResult.Media)?.item?.productionYear }
        .distinct()
        .sortedDescending()
    return AvailableFavoritesFilters(
        genres = mapNotNull { (it as? SearchResult.Media)?.item }
            .flatMap { it.genres }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted(),
        tags = mapNotNull { (it as? SearchResult.Media)?.item }
            .flatMap { it.tags }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted(),
        years = years,
        yearDecades = years.toYearDecades(),
        ratings = mapNotNull { (it as? SearchResult.Media)?.item?.contentRating?.takeIf { rating -> rating.isNotBlank() } }
            .distinct()
            .sorted(),
    )
}

internal fun applyFavoritesResultView(
    results: List<SearchResult>,
    filter: FavoritesFilterState,
): List<SearchResult> = results.filter { result ->
    val media = (result as? SearchResult.Media)?.item
    (filter.selectedGenres.isEmpty() || media?.genres.orEmpty().any { it in filter.selectedGenres }) &&
        (filter.selectedTags.isEmpty() || media?.tags.orEmpty().any { it in filter.selectedTags }) &&
        media.matchesYearFilter(filter) &&
        (filter.selectedRatings.isEmpty() || media?.contentRating in filter.selectedRatings) &&
        result.matchesPlayback(filter.playback)
}

private fun SearchResult.matchesPlayback(filter: FavoritesPlaybackFilter): Boolean {
    if (filter == FavoritesPlaybackFilter.All) return true
    val status = (this as? SearchResult.Media)?.item?.watchedState?.status ?: WatchStatus.Unwatched
    return when (filter) {
        FavoritesPlaybackFilter.All -> true
        FavoritesPlaybackFilter.Unwatched -> status == WatchStatus.Unwatched
        FavoritesPlaybackFilter.InProgress -> status == WatchStatus.InProgress
        FavoritesPlaybackFilter.Watched -> status == WatchStatus.Watched
    }
}

private fun MediaItem?.matchesYearFilter(filter: FavoritesFilterState): Boolean {
    if (filter.selectedYears.isEmpty() && filter.selectedYearDecades.isEmpty()) return true
    val year = this?.productionYear ?: return false
    return year in filter.selectedYears || year.toYearDecade() in filter.selectedYearDecades
}

private fun Iterable<Int>.toYearDecades(): List<Int> = map { it.toYearDecade() }
    .distinct()
    .sortedDescending()

private fun Int.toYearDecade(): Int = (this / 10) * 10

private fun <T> Set<T>.toggle(value: T, checked: Boolean): Set<T> =
    if (checked) this + value else this - value

// endregion

// region SearchResult 展示辅助

private fun SearchResult.mediaItem(): MediaItem? = (this as? SearchResult.Media)?.item

private fun SearchResult.title(): String = when (this) {
    is SearchResult.Media -> item.title
    is SearchResult.Person -> person.name
}

private fun SearchResult.images(): List<MediaImage> = when (this) {
    is SearchResult.Media -> item.images
    is SearchResult.Person -> person.images
}

private fun SearchResult.imageUrl(kind: MediaImageKind): String? =
    images().firstOrNull { it.kind == kind }?.url

private fun SearchResult.stableKey(): String = when (this) {
    is SearchResult.Media -> "media:${item.ref.serverId.value}:${item.ref.mediaId.value}"
    is SearchResult.Person -> "person:${person.ref.serverId.value}:${person.ref.personId.value}:${person.name}"
}

private fun SearchResult.isClickable(): Boolean = when (this) {
    is SearchResult.Media -> true
    is SearchResult.Person -> true
}

private fun SearchResult.open(
    tab: FavoritesTab,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    when (this) {
        is SearchResult.Media -> onMediaClick(item.ref)
        is SearchResult.Person -> onPersonClick(person.ref)
    }
}

private fun SearchResult.subtitle(strings: FavoritesStrings): String? = when (this) {
    is SearchResult.Media -> item.yearRangeLabel(strings.language)
    is SearchResult.Person -> null
}

private fun MediaItem.yearRangeLabel(language: AppDisplayLanguage): String? {
    val startYear = productionYear
    val endYear = productionEndYear
    return when {
        startYear != null && endYear != null && endYear != startYear -> "$startYear-$endYear"
        startYear != null && type == MediaType.Series && endYear == null -> "$startYear-${language.ongoingYearLabel()}"
        startYear != null -> startYear.toString()
        endYear != null -> endYear.toString()
        else -> null
    }
}

private fun AppDisplayLanguage.ongoingYearLabel(): String =
    if (this == AppDisplayLanguage.SimplifiedChinese) "至今" else "Present"

// 「集」主标题=剧名（无剧名时回退到集自身标题，避免空标题）。
private fun MediaItem.episodeMainTitle(): String = seriesTitle ?: title

// 「集」副标题=SxEx + 集标题；缺季/集编号时仅显示已有部分，缺则回退到集标题。
private fun MediaItem.episodeSubtitle(): String? {
    val marker = seasonEpisodeMarker()
    return when {
        marker != null -> "$marker · $title"
        else -> title
    }
}

private fun MediaItem.seasonEpisodeMarker(): String? {
    val season = seasonNumber
    val episode = episodeNumber
    if (season == null && episode == null) return null
    val seasonPart = season?.let { "S" + it.toString().padStart(2, '0') } ?: ""
    val episodePart = episode?.let { "E" + it.toString().padStart(2, '0') } ?: ""
    return (seasonPart + episodePart).ifEmpty { null }
}

// endregion

// region 文案（i18n：遵循 AppLanguageSettings.lockedDisplayLanguage，ADR-0037 / AGENTS.md）

private fun favoritesStrings(): FavoritesStrings = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> FavoritesStrings(
        language = AppDisplayLanguage.SimplifiedChinese,
        title = "收藏",
        loading = "正在加载收藏...",
        empty = "当前筛选条件下没有收藏内容",
        filter = "筛选",
        confirm = "确认",
        resetDefaults = "恢复默认",
        type = "类型",
        tags = "标签",
        years = "年份",
        decades = "年代",
        officialRating = "官方分级",
        playbackStatus = "播放状态",
        watched = "已播放",
        resultCount = { count -> "$count 项" },
    )
    else -> FavoritesStrings(
        language = AppLanguageSettings.lockedDisplayLanguage,
        title = "Favorites",
        loading = "Loading favorites...",
        empty = "No favorites match the current filters",
        filter = "Filter",
        confirm = "Confirm",
        resetDefaults = "Reset defaults",
        type = "Type",
        tags = "Tags",
        years = "Years",
        decades = "Decades",
        officialRating = "Official rating",
        playbackStatus = "Playback status",
        watched = "Watched",
        resultCount = { count -> "$count items" },
    )
}

private data class FavoritesStrings(
    val language: AppDisplayLanguage,
    val title: String,
    val loading: String,
    val empty: String,
    val filter: String,
    val confirm: String,
    val resetDefaults: String,
    val type: String,
    val tags: String,
    val years: String,
    val decades: String,
    val officialRating: String,
    val playbackStatus: String,
    val watched: String,
    val resultCount: (Int) -> String,
) {
    private val isChinese: Boolean get() = language == AppDisplayLanguage.SimplifiedChinese

    fun tabLabel(tab: FavoritesTab): String = when (tab) {
        FavoritesTab.Movies -> if (isChinese) "电影" else "Movies"
        FavoritesTab.Series -> if (isChinese) "剧集" else "Series"
        FavoritesTab.Actors -> if (isChinese) "演员" else "Actors"
        FavoritesTab.Episodes -> if (isChinese) "集" else "Episodes"
        FavoritesTab.Seasons -> if (isChinese) "季" else "Seasons"
    }

    fun displayStyleLabel(style: FavoritesDisplayStyle): String = when (style) {
        FavoritesDisplayStyle.Poster -> if (isChinese) "海报卡片" else "Poster cards"
        FavoritesDisplayStyle.Backdrop -> if (isChinese) "背景横版卡片" else "Backdrop cards"
    }

    fun playbackLabel(playback: FavoritesPlaybackFilter): String = when (playback) {
        FavoritesPlaybackFilter.All -> if (isChinese) "全部" else "All"
        FavoritesPlaybackFilter.Unwatched -> if (isChinese) "未观看" else "Unwatched"
        FavoritesPlaybackFilter.InProgress -> if (isChinese) "继续观看" else "In progress"
        FavoritesPlaybackFilter.Watched -> if (isChinese) "已观看" else "Watched"
    }

    fun playbackFieldValue(playback: FavoritesPlaybackFilter): String = when (playback) {
        FavoritesPlaybackFilter.All -> if (isChinese) "任意" else "Any"
        else -> playbackLabel(playback)
    }

    fun decadeLabel(decade: Int): String = "${decade}s"
}

// endregion

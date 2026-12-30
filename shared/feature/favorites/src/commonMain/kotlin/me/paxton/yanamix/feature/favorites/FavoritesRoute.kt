package me.paxton.yanamix.feature.favorites

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.common_all
import me.paxton.yanamix.ui.strings.common_any
import me.paxton.yanamix.ui.strings.common_confirm
import me.paxton.yanamix.ui.strings.common_display_style
import me.paxton.yanamix.ui.strings.common_episode_count
import me.paxton.yanamix.ui.strings.common_filter
import me.paxton.yanamix.ui.strings.common_filter_decades
import me.paxton.yanamix.ui.strings.common_filter_official_rating
import me.paxton.yanamix.ui.strings.common_filter_playback_status
import me.paxton.yanamix.ui.strings.common_filter_tags
import me.paxton.yanamix.ui.strings.common_filter_type
import me.paxton.yanamix.ui.strings.common_filter_years
import me.paxton.yanamix.ui.strings.common_in_progress
import me.paxton.yanamix.ui.strings.common_media_actors
import me.paxton.yanamix.ui.strings.common_media_episodes
import me.paxton.yanamix.ui.strings.common_media_movies
import me.paxton.yanamix.ui.strings.common_media_seasons
import me.paxton.yanamix.ui.strings.common_media_series
import me.paxton.yanamix.ui.strings.common_ongoing_present
import me.paxton.yanamix.ui.strings.common_reset_defaults
import me.paxton.yanamix.ui.strings.common_style_backdrop_cards
import me.paxton.yanamix.ui.strings.common_style_banner_cards
import me.paxton.yanamix.ui.strings.common_style_list
import me.paxton.yanamix.ui.strings.common_style_poster_grid
import me.paxton.yanamix.ui.strings.common_unwatched
import me.paxton.yanamix.ui.strings.common_watched
import me.paxton.yanamix.ui.strings.favorites_empty
import me.paxton.yanamix.ui.strings.favorites_loading
import me.paxton.yanamix.ui.strings.favorites_title
import me.paxton.yanamix.ui.strings.library_browser_result_count
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import me.paxton.yanamix.domain.settings.reconcile
import me.paxton.yanamix.ui.foundation.component.ContinueWatchingCard
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCard
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCardMinCellWidth
import me.paxton.yanamix.ui.foundation.component.MediaPosterBadges
import me.paxton.yanamix.ui.foundation.component.MediaPosterImage
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixCheckboxRow
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixList
import me.paxton.yanamix.ui.foundation.component.YanamixMediaGrid
import me.paxton.yanamix.ui.foundation.component.YanamixModalSheet
import me.paxton.yanamix.ui.foundation.component.YanamixSelectionRow
import me.paxton.yanamix.ui.foundation.component.YanamixTextButton
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryCardDisplay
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
import kotlin.time.Duration.Companion.milliseconds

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

/**
 * 收藏页状态持有者（ADR-0037）。
 *
 * - 五个分区标签（电影 / 剧集 / 演员 / 集 / 季）各自独立查询、独立缓存于本次访问内。
 * - 每个标签的展示样式（海报 2:3 ⇄ 背景 16:9）单独持久化，键为 `favorites.<tab>.displayStyle`；
 *   「集」标签固定为 16:9 集卡片版式，无展示样式切换（ADR-0037）。
 * - 筛选选项从「当前标签已加载的收藏结果」本地聚合（复用 [availableFilters]），不请求整库筛选端点。
 * - 不做排序，不提供「仅收藏」开关（收藏页本身即收藏集合）。
 * - 媒体收藏与演员收藏均为「缓存 + 永远重新校验」端点；长期 Resource Flow 直接接收落库更新。
 */
class FavoritesStateHolder(
    private val mediaRepo: MediaRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val readSetting: suspend (String) -> String? = { null },
    private val writeSetting: suspend (String, String?) -> Unit = { _, _ -> },
) {
    private val _state = MutableStateFlow(FavoritesUiState())
    val state: StateFlow<FavoritesUiState> = _state.asStateFlow()

    // 本次访问内已被数据变更标记为“需重读”的标签集合（ADR-0041）。
    // 收藏/已看状态或媒体库分类偏好变更可能改变收藏内容、角标、播放筛选或可见性，故命中即整体标脏；
    // 事件不携带媒体类型，无法判定归属哪个标签，因此标记所有已加载标签，
    // 当前可见标签在 onVisible 时重读，其余标签在下次 selectTab 切换时重读。
    private val dirtyTabs = mutableSetOf<FavoritesTab>()

    private var nextLoadGeneration = 0L
    private val tabLoadGenerations = mutableMapOf<FavoritesTab, Long>()
    private val tabJobs = mutableMapOf<FavoritesTab, Job>()

    init {
        scope.launch {
            // 仅可切换展示样式的标签需要读取持久化值；「集」标签固定版式，跳过。
            val styles = buildMap {
                FavoritesTab.entries.filter { it.supportsDisplayStyle }.forEach { tab ->
                    val stored = readSetting(tab.displayStyleKey)
                        ?.let(FavoritesDisplayStyle::fromStorageValue)
                        ?: FavoritesDisplayStyle.PosterGrid
                    put(tab, stored)
                }
            }
            _state.value = _state.value.copy(displayStyles = styles)
        }
        startLoad(_state.value.selectedTab)
        observeDataChanges()
    }

    fun selectTab(tab: FavoritesTab) {
        if (tab == _state.value.selectedTab) return
        _state.value = _state.value.copy(selectedTab = tab, isRefreshing = false)
        // 目标标签被标脏则重读；否则本次访问内已加载过就复用缓存，不重复请求。
        if (tab in dirtyTabs) {
            dirtyTabs.remove(tab)
            // 脏位的前提是「已知别处改过收藏 / 已看」，要的是服务器真值；拿缓存就清脏会破坏
            // 「只有成功取得真值才清脏」这条契约（ADR-0054）。
            startReload(tab, CachePolicy.ForceRefresh)
        } else if (_state.value.tabStates[tab] == null) {
            startLoad(tab)
        }
    }

    /**
     * 可见性边界回调（ADR-0041）：从其它页面返回收藏页时由 Route 层调用。
     * 当前可见标签若被标脏则重读；未标脏则不产生任何请求。走 `ForceRefresh`，理由同 [selectTab]。
     */
    fun onVisible() {
        val tab = _state.value.selectedTab
        if (tab !in dirtyTabs) return
        dirtyTabs.remove(tab)
        startReload(tab, CachePolicy.ForceRefresh)
    }

    private fun observeDataChanges() {
        scope.launch {
            dataChangeBus.events.collect { event ->
                val relevant = when (event) {
                    is DataChangeEvent.FavoriteChanged,
                    is DataChangeEvent.WatchedChanged,
                    is DataChangeEvent.LibraryCategoryPreferenceChanged,
                    -> event.serverId == serverId
                    // 播放进度变更不改变收藏集合成员，也不改变已看布尔，收藏页无需重读。
                    is DataChangeEvent.PlaybackProgressChanged -> false
                    else -> false
                }
                if (relevant) {
                    dirtyTabs += _state.value.tabStates.keys
                }
            }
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
        startLoad(_state.value.selectedTab, CachePolicy.ForceRefresh)
    }

    /**
     * ADR-0041 §5 / ADR-0043：手动刷新（触控下拉 / 桌面 F5 / TV 菜单键）。无条件重读当前标签，
     * 绕过本次访问内的缓存与脏标记。当前标签已在 Content 态时保留旧结果、只置页级
     * `isRefreshing` 叠加态（不闪整页 Loading）；重读失败保留旧数据（[reloadTab] 已保证），仅清 `isRefreshing`。
     * 语义独立于 [retry]（错误态整页重载）与 [onVisible]（脏标记重读）。
     *
     * **必须走 `ForceRefresh`**（ADR-0054）：媒体收藏已是缓存端点，`Default` 会立刻回填同一份本地快照
     * ⇒ 用户点了刷新却看不出任何变化，等于拿缓存冒充一次刷新成功。
     */
    fun forceRefresh() {
        val tab = _state.value.selectedTab
        if (_state.value.isRefreshing) return
        val hasContent = _state.value.currentTabState is FavoritesTabState.Content
        if (hasContent) _state.value = _state.value.copy(isRefreshing = true)
        startLoad(tab, CachePolicy.ForceRefresh, userRefresh = hasContent, preserveContent = hasContent)
    }

    /** 整页加载或保留旧内容的重读。每个标签持有自己的长期数据库订阅。 */
    private fun startLoad(
        tab: FavoritesTab,
        cachePolicy: CachePolicy = CachePolicy.Default,
        userRefresh: Boolean = false,
        preserveContent: Boolean = false,
    ) {
        val generation = ++nextLoadGeneration
        tabLoadGenerations[tab] = generation
        tabJobs.remove(tab)?.cancel()
        if (!preserveContent) {
            _state.value = _state.value.withTabState(tab, FavoritesTabState.Loading).copy(isRefreshing = false)
        }
        tabJobs[tab] = scope.launch {
            var refreshIntentActive = userRefresh
            mediaRepo.observeFavorites(query(tab, cachePolicy)).collect { resource ->
                if (tabLoadGenerations[tab] != generation) return@collect
                val filtered = filterResource(resource)
                if (tabLoadGenerations[tab] != generation) return@collect
                applyResource(tab, filtered, refreshIntentActive, cachePolicy == CachePolicy.ForceRefresh)
                if (!filtered.isRevalidating || filtered.lastFailure != null) {
                    refreshIntentActive = false
                }
            }
        }
    }

    private fun startReload(tab: FavoritesTab, cachePolicy: CachePolicy) {
        startLoad(tab, cachePolicy, preserveContent = true)
    }

    private suspend fun filterResource(
        resource: Resource<List<SearchResult>>,
    ): Resource<List<SearchResult>> {
        val value = resource.value ?: return resource
        return when (val filtered = filterByVisibleCategories(value)) {
            is DomainResult.Success -> resource.copy(value = filtered.value)
            is DomainResult.Failure -> Resource(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = false,
                lastFailure = filtered.error,
            )
        }
    }

    private fun applyResource(
        tab: FavoritesTab,
        resource: Resource<List<SearchResult>>,
        userRefresh: Boolean,
        markDirtyOnFailure: Boolean,
    ) {
        val current = _state.value.tabStates[tab] as? FavoritesTabState.Content
        val value = resource.value
        val failure = resource.lastFailure
        val nextState = when {
            value != null -> FavoritesTabState.Content(
                rawResults = value,
                filterOptions = value.availableFilters(),
                filter = current?.filter ?: FavoritesFilterState(),
            )
            failure != null && current != null -> current
            failure != null -> FavoritesTabState.Error(failure.message)
            resource.lastLoadedAt != null -> FavoritesTabState.Content(
                rawResults = emptyList(),
                filterOptions = emptyList<SearchResult>().availableFilters(),
                filter = current?.filter ?: FavoritesFilterState(),
            )
            current != null -> current
            else -> FavoritesTabState.Loading
        }
        if (failure != null && markDirtyOnFailure) dirtyTabs += tab
        if (markDirtyOnFailure && failure == null && value != null && !resource.isRevalidating) {
            dirtyTabs -= tab
        }
        _state.value = _state.value.withTabState(tab, nextState).copy(
            isRefreshing = _state.value.selectedTab == tab && userRefresh && resource.isRevalidating,
        )
    }

    /** 该标签的收藏查询；全部 identity 字段必须与旧 suspend 路径一致。 */
    private fun query(tab: FavoritesTab, cachePolicy: CachePolicy) = MediaQuery(
        serverId = serverId,
        mediaTypes = tab.mediaTypes,
        favoritePeople = tab.favoritePeople,
        cachePolicy = cachePolicy,
    )

    /**
     * 人物不参与媒体库分类过滤；媒体按可靠顶层库归属过滤。无法解析归属（Success(null)）时保留，
     * 偏好、库清单或归属解析失败则显式透传给首次加载/刷新各自的既有错误语义。
     *
     * 库清单读**固定 [CachePolicy.CacheOnly]**（P5p.7 / ADR-0054 v1.1 注）：隐藏分类过滤是本地
     * 偏好对本地结果的加工，读库清单只为知道「哪些库 id 是已知顶层库」，不需要联网。此前把外层
     * cachePolicy 透传给 [MediaRepository.libraries] 的目的是「重读零网络、防陈旧命中偷偷发起
     * 后台刷新」，`CacheOnly` 直接满足；透传的副作用是离线时 Default/ForceRefresh 的联网失败
     * 把整次发射吞成失败（真机缺陷 3：离线本地收藏在收藏页不显示）。`CacheOnly` 未命中
     * （登录后库清单从未缓存）属异常，按现状显式失败，**不降级跳过过滤**——那会让隐藏分类
     * 泄露。`resolveItemLibraryId` 仍可能走祖先链联网——那只发生在「有隐藏分类且条目自身
     * libraryId 不指向已知顶层库」时，与 `LibraryStateHolder.reloadFromCacheSilently` 接受的
     * 是同一处权衡。
     */
    private suspend fun filterByVisibleCategories(
        results: List<SearchResult>,
    ): DomainResult<List<SearchResult>> {
        if (results.none { it is SearchResult.Media }) return DomainResult.Success(results)
        val hiddenContext = when (val result = loadHiddenLibraryContext()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        if (hiddenContext.hiddenIds.isEmpty()) return DomainResult.Success(results)

        val resolutionCache = mutableMapOf<MediaRef, DomainResult<LibraryId?>>()
        val visible = mutableListOf<SearchResult>()
        for (result in results) {
            val item = (result as? SearchResult.Media)?.item
            if (item == null) {
                visible += result
                continue
            }
            when (
                val resolved = resolveTopLevelLibraryId(
                    item = item,
                    knownLibraryIds = hiddenContext.knownLibraryIds,
                    resolutionCache = resolutionCache,
                )
            ) {
                is DomainResult.Success -> {
                    if (resolved.value == null || resolved.value !in hiddenContext.hiddenIds) visible += result
                }
                is DomainResult.Failure -> return resolved
            }
        }
        return DomainResult.Success(visible)
    }

    private data class HiddenLibraryContext(
        val hiddenIds: Set<LibraryId>,
        val knownLibraryIds: Set<LibraryId>,
    )

    private suspend fun loadHiddenLibraryContext(): DomainResult<HiddenLibraryContext> {
        val preference = when (val result = categoryPreferenceRepo.get(serverId)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        // 固定 CacheOnly（P5p.7 / ADR-0054 v1.1 注）：见 filterByVisibleCategories 的 KDoc。
        val libraries = when (val result = mediaRepo.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly))) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val reconciled = preference.reconcile(libraries)
        return DomainResult.Success(
            HiddenLibraryContext(
                hiddenIds = reconciled.preference.entries
                    .filterNot { it.visible }
                    .mapTo(mutableSetOf()) { it.libraryId },
                knownLibraryIds = libraries.mapTo(mutableSetOf()) { it.id },
            ),
        )
    }

    private suspend fun resolveTopLevelLibraryId(
        item: MediaItem,
        knownLibraryIds: Set<LibraryId>,
        resolutionCache: MutableMap<MediaRef, DomainResult<LibraryId?>>,
    ): DomainResult<LibraryId?> {
        val own = item.libraryId
        if (item.type != MediaType.Episode && own != null && own in knownLibraryIds) {
            return DomainResult.Success(own)
        }
        val refToResolve = when (item.type) {
            MediaType.Episode -> item.seriesRef ?: return DomainResult.Success(null)
            else -> item.ref
        }
        resolutionCache[refToResolve]?.let { return it }
        return mediaRepo.resolveItemLibraryId(refToResolve).also { resolutionCache[refToResolve] = it }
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

// 展示样式与搜索页 SearchDisplayStyle 对齐（除「集」标签固定 16:9 集卡片，不参与切换，ADR-0037 Amendment 2026-07-06）。
// storageValue 与搜索页保持一致，便于共享同一套认知；持久化仍按标签独立键存储。
enum class FavoritesDisplayStyle(val storageValue: String) {
    List("list"),
    PosterGrid("poster_grid"),
    BackdropCards("backdrop_cards"),
    BannerCards("banner_cards");

    companion object {
        fun fromStorageValue(value: String): FavoritesDisplayStyle? =
            entries.firstOrNull { it.storageValue == value }
    }
}

data class FavoritesUiState(
    val selectedTab: FavoritesTab = FavoritesTab.Movies,
    val tabStates: Map<FavoritesTab, FavoritesTabState> = emptyMap(),
    val displayStyles: Map<FavoritesTab, FavoritesDisplayStyle> = emptyMap(),
    // ADR-0043：当前可见标签手动刷新中的叠加态（保留旧结果 + 顶部/下拉刷新指示）。页级单值：一次只刷可见标签。
    val isRefreshing: Boolean = false,
) {
    val currentTabState: FavoritesTabState
        get() = tabStates[selectedTab] ?: FavoritesTabState.Loading

    fun displayStyleFor(tab: FavoritesTab): FavoritesDisplayStyle =
        displayStyles[tab] ?: FavoritesDisplayStyle.PosterGrid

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
    var displaySheetOpen by remember { mutableStateOf(false) }
    val displayResults = applyFavoritesResultView(content.rawResults, content.filter)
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
            FavoritesFilterSheet(
                filter = content.filter,
                options = content.filterOptions,
                strings = strings,
                onApply = onFilterChange,
                onConfirm = { filterSheetOpen = false },
            )
        }
    }

    if (displaySheetOpen) {
        YanamixModalSheet(onDismissRequest = { displaySheetOpen = false }) {
            FavoritesDisplaySheet(
                displayStyle = displayStyle,
                strings = strings,
                onDisplayStyleChange = onDisplayStyleChange,
            )
        }
    }
}

@Composable
private fun FavoritesToolbar(
    resultCount: Int,
    showDisplayStyle: Boolean,
    strings: FavoritesStrings,
    onFilterClick: () -> Unit,
    onDisplayClick: () -> Unit,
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
    displayStyle: FavoritesDisplayStyle,
    strings: FavoritesStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    if (tab == FavoritesTab.Episodes) {
        YanamixMediaGrid(minCellWidth = episodeCardMinWidth, modifier = Modifier.fillMaxSize()) {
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
        FavoritesDisplayStyle.List -> YanamixList(verticalArrangement = Arrangement.spacedBy(spacingS)) {
            items(results.size, key = { results[it].stableKey() }) { index ->
                FavoritesResultRow(
                    result = results[index],
                    strings = strings,
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                )
            }
        }
        // 海报网格：直接复用媒体库 [LibraryMediaPosterCard]，列宽下限与库页外包尺寸一致。
        FavoritesDisplayStyle.PosterGrid -> YanamixMediaGrid(
            minCellWidth = LibraryMediaPosterCardMinCellWidth,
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
        FavoritesDisplayStyle.BackdropCards -> YanamixMediaGrid(minCellWidth = 280.dp, modifier = Modifier.fillMaxSize()) {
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
        FavoritesDisplayStyle.BannerCards -> YanamixMediaGrid(minCellWidth = 360.dp, modifier = Modifier.fillMaxSize()) {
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
    displayStyle: FavoritesDisplayStyle,
    strings: FavoritesStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val aspectRatio = if (displayStyle == FavoritesDisplayStyle.BannerCards) 4f else 16f / 9f
    val imageUrl = when (displayStyle) {
        FavoritesDisplayStyle.BannerCards -> result.imageUrl(MediaImageKind.Banner)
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
private fun FavoritesDisplaySheet(
    displayStyle: FavoritesDisplayStyle,
    strings: FavoritesStrings,
    onDisplayStyleChange: (FavoritesDisplayStyle) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(spacingXS)) {
        Text(
            text = strings.display,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS),
        )
        FavoritesDisplayStyle.entries.forEach { style ->
            YanamixSelectionRow(
                title = strings.displayStyleLabel(style),
                selected = style == displayStyle,
                onClick = { onDisplayStyleChange(style) },
            )
        }
        Spacer(modifier = Modifier.height(spacingL))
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
        confirmButton = {
            YanamixDialogActions(primaryText = strings.confirm, onPrimaryClick = onDismiss)
        },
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
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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
        confirmButton = {
            YanamixDialogActions(primaryText = strings.confirm, onPrimaryClick = onDismiss)
        },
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
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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

private fun SearchResult.open(
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    when (this) {
        is SearchResult.Media -> onMediaClick(item.ref)
        is SearchResult.Person -> onPersonClick(person.ref)
    }
}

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

private fun MediaItem.episodeCountIfSeriesOrSeason(): Int? =
    if (type == MediaType.Series || type == MediaType.Season) episodeCount else null

private fun MediaItem.yearRangeLabel(ongoingPresent: String): String? {
    val startYear = productionYear
    val endYear = productionEndYear
    return when {
        startYear != null && endYear != null && endYear != startYear -> "$startYear-$endYear"
        startYear != null && type == MediaType.Series && endYear == null -> "$startYear-$ongoingPresent"
        startYear != null -> startYear.toString()
        endYear != null -> endYear.toString()
        else -> null
    }
}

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

// region 文案（Compose Multiplatform string resources）

@Composable
internal fun favoritesStrings(): FavoritesStrings {
    val resultCountOne = pluralStringResource(Res.plurals.library_browser_result_count, 1, "__COUNT__")
    val resultCountOther = pluralStringResource(Res.plurals.library_browser_result_count, 2, "__COUNT__")
    val episodeCountOne = pluralStringResource(Res.plurals.common_episode_count, 1, "__COUNT__")
    val episodeCountOther = pluralStringResource(Res.plurals.common_episode_count, 2, "__COUNT__")
    return FavoritesStrings(
        title = stringResource(Res.string.favorites_title),
        loading = stringResource(Res.string.favorites_loading),
        empty = stringResource(Res.string.favorites_empty),
        filter = stringResource(Res.string.common_filter),
        display = stringResource(Res.string.common_display_style),
        confirm = stringResource(Res.string.common_confirm),
        resetDefaults = stringResource(Res.string.common_reset_defaults),
        type = stringResource(Res.string.common_filter_type),
        tags = stringResource(Res.string.common_filter_tags),
        years = stringResource(Res.string.common_filter_years),
        decades = stringResource(Res.string.common_filter_decades),
        officialRating = stringResource(Res.string.common_filter_official_rating),
        playbackStatus = stringResource(Res.string.common_filter_playback_status),
        watched = stringResource(Res.string.common_watched),
        ongoingPresent = stringResource(Res.string.common_ongoing_present),
        resultCount = { count -> (if (count == 1) resultCountOne else resultCountOther).replace("__COUNT__", count.toString()) },
        episodeCountFormatter = { count -> (if (count == 1) episodeCountOne else episodeCountOther).replace("__COUNT__", count.toString()) },
        tabMovies = stringResource(Res.string.common_media_movies),
        tabSeries = stringResource(Res.string.common_media_series),
        tabActors = stringResource(Res.string.common_media_actors),
        tabEpisodes = stringResource(Res.string.common_media_episodes),
        tabSeasons = stringResource(Res.string.common_media_seasons),
        styleList = stringResource(Res.string.common_style_list),
        stylePosterGrid = stringResource(Res.string.common_style_poster_grid),
        styleBackdropCards = stringResource(Res.string.common_style_backdrop_cards),
        styleBannerCards = stringResource(Res.string.common_style_banner_cards),
        playbackAll = stringResource(Res.string.common_all),
        playbackUnwatched = stringResource(Res.string.common_unwatched),
        playbackInProgress = stringResource(Res.string.common_in_progress),
        playbackWatched = stringResource(Res.string.common_watched),
        playbackAny = stringResource(Res.string.common_any),
    )
}

internal data class FavoritesStrings(
    val title: String,
    val loading: String,
    val empty: String,
    val filter: String,
    val display: String,
    val confirm: String,
    val resetDefaults: String,
    val type: String,
    val tags: String,
    val years: String,
    val decades: String,
    val officialRating: String,
    val playbackStatus: String,
    val watched: String,
    val ongoingPresent: String,
    val resultCount: (Int) -> String,
    val episodeCountFormatter: (Int) -> String,
    val tabMovies: String,
    val tabSeries: String,
    val tabActors: String,
    val tabEpisodes: String,
    val tabSeasons: String,
    val styleList: String,
    val stylePosterGrid: String,
    val styleBackdropCards: String,
    val styleBannerCards: String,
    val playbackAll: String,
    val playbackUnwatched: String,
    val playbackInProgress: String,
    val playbackWatched: String,
    val playbackAny: String,
) {
    fun tabLabel(tab: FavoritesTab): String = when (tab) {
        FavoritesTab.Movies -> tabMovies
        FavoritesTab.Series -> tabSeries
        FavoritesTab.Actors -> tabActors
        FavoritesTab.Episodes -> tabEpisodes
        FavoritesTab.Seasons -> tabSeasons
    }

    fun displayStyleLabel(style: FavoritesDisplayStyle): String = when (style) {
        FavoritesDisplayStyle.List -> styleList
        FavoritesDisplayStyle.PosterGrid -> stylePosterGrid
        FavoritesDisplayStyle.BackdropCards -> styleBackdropCards
        FavoritesDisplayStyle.BannerCards -> styleBannerCards
    }

    fun episodeCount(count: Int): String = episodeCountFormatter(count)

    fun playbackLabel(playback: FavoritesPlaybackFilter): String = when (playback) {
        FavoritesPlaybackFilter.All -> playbackAll
        FavoritesPlaybackFilter.Unwatched -> playbackUnwatched
        FavoritesPlaybackFilter.InProgress -> playbackInProgress
        FavoritesPlaybackFilter.Watched -> playbackWatched
    }

    fun playbackFieldValue(playback: FavoritesPlaybackFilter): String = when (playback) {
        FavoritesPlaybackFilter.All -> playbackAny
        else -> playbackLabel(playback)
    }

    fun decadeLabel(decade: Int): String = "${decade}s"
}

// endregion

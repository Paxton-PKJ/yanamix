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
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.settings.reconcile
import me.paxton.yanamix.ui.foundation.component.ContinueWatchingCard
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCard
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCardMinCellWidth
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.MediaPosterBadges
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
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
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
 * - 媒体收藏自 ADR-0054 起是「缓存 + 永远重新校验」端点：首屏由本地快照画出（零网络），
 *   后台刷新落库后经 `CachedContentRefreshed(serverId, Favorites)` 静默重读（不进 Loading）。
 *   **演员标签自 ADR-0059 起同样如此**，只是事件 kind 是 `FavoritePeople`、快照落在
 *   `CachedPersonList`（整份 blob）而非 `CachedMediaItem` + `CachedQueryResult`。
 */
class FavoritesStateHolder(
    private val mediaRepo: MediaRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val currentUserId: me.paxton.yanamix.domain.id.UserId? = null,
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

    // 请求归属（`.trellis/spec/frontend/request-ownership.md`，ADR-0054 同轮补齐）：
    // 本类原先四个加载入口各自裸 `scope.launch { load() }`，零代号、零 job 追踪。本轮新增的
    // 「后台刷新落库后静默重读」又多一个提交点：没有归属的话，一次慢的旧加载能在新意图已经画好之后
    // 把页面推回旧内容。
    private var loadJob: Job? = null
    private var loadGeneration = 0L

    // 后台缓存刷新落库后的静默重读（ADR-0054）：一个在途 job。
    // 「已在重读中就不再启动」是自然收敛，不是节流阈值、也不设次数上限（ADR-0041 Amendment §4）。
    private var cacheReloadJob: Job? = null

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
        _state.value = _state.value.copy(selectedTab = tab)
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
                    // 媒体收藏自 ADR-0054 起是缓存端点、演员收藏自 ADR-0059 起也是（两者 TTL=0，
                    // 每次读后都会来一次本事件）。收到即以 CacheOnly 静默重读当前标签，让
                    // 「刷新完成后更新页面」这后半句对本页也成立。
                    // 按**当前标签**的 kind 匹配：媒体与演员是两个不同的缓存身份（不同键、不同表），
                    // 不匹配就重读等于读另一张表，白读一次。
                    is DataChangeEvent.CachedContentRefreshed -> {
                        val expectedKind = _state.value.selectedTab.cachedContentKind()
                        if (
                            event.serverId == serverId &&
                                event.kind == expectedKind &&
                                (event.userId == null || event.userId == currentUserId)
                        ) {
                            reloadCurrentTabFromCacheSilently()
                        }
                        false
                    }
                }
                if (relevant) {
                    dirtyTabs += _state.value.tabStates.keys
                }
            }
        }
    }

    /**
     * 后台 SWR 刷新落库后的静默重读（ADR-0054 / ADR-0041 Amendment）：以 [CachePolicy.CacheOnly]
     * 重读当前标签（零网络），只换结果、**保留用户当前的筛选选择**。
     *
     * - **不进 Loading、不置 isRefreshing**：这不是用户发起的操作，不该出现进度指示，
     *   更不能把已显示的收藏换回转圈。
     * - 演员标签**不再跳过**（ADR-0059）：它现在也有缓存，`CacheOnly` 读能命中。
     * - 读失败（含 `CacheOnly` 未命中）保留旧内容、不覆盖为 Error，也**不标脏**——
     *   本次没拿到新值不代表数据变了（沿用 ADR-0041 §4.5）。
     * - 只在 Content 态生效；Loading/Error 由既有 [load] 负责。
     */
    private fun reloadCurrentTabFromCacheSilently() {
        val tab = _state.value.selectedTab
        val current = _state.value.tabStates[tab] as? FavoritesTabState.Content ?: return
        if (cacheReloadJob?.isActive == true) return
        // 本路径不是新意图、不自增代号，只记下启动时的代号：若期间 forceRefresh/retry/切标签接管，
        // 它拿的是网络新值，本次静默重读的结果就是旧的，不得覆盖（request-ownership.md §3）。
        val generation = loadGeneration
        cacheReloadJob = scope.launch {
            val results = when (val result = loadVisibleFavorites(query(tab, CachePolicy.CacheOnly))) {
                is DomainResult.Success -> result.value
                is DomainResult.Failure -> return@launch
            }
            if (generation != loadGeneration) return@launch
            if (_state.value.selectedTab != tab) return@launch
            if (_state.value.tabStates[tab] !is FavoritesTabState.Content) return@launch
            _state.value = _state.value.withTabState(
                tab,
                FavoritesTabState.Content(
                    rawResults = results,
                    filterOptions = results.availableFilters(),
                    filter = current.filter,
                ),
            )
        }
    }

    /**
     * 重读指定标签的收藏列表，保留用户当前的筛选选择；失败则保留旧数据并重新标脏（不伪造成功）。
     *
     * @param generation 本次意图的代号（见 [startReload]）。每个提交点都先校验它仍等于 [loadGeneration]，
     *   否则说明已被更新的意图取代：直接返回，不提交状态（request-ownership.md §3）。
     */
    private suspend fun reloadTab(tab: FavoritesTab, cachePolicy: CachePolicy, generation: Long) {
        val previousFilter = (_state.value.tabStates[tab] as? FavoritesTabState.Content)?.filter
            ?: FavoritesFilterState()
        when (val result = loadVisibleFavorites(query(tab, cachePolicy))) {
            is DomainResult.Success -> {
                if (generation != loadGeneration) return
                _state.value = _state.value.withTabState(
                    tab,
                    FavoritesTabState.Content(
                        rawResults = result.value,
                        filterOptions = result.value.availableFilters(),
                        filter = previousFilter,
                    ),
                )
            }
            is DomainResult.Failure -> {
                if (generation != loadGeneration) return
                dirtyTabs += tab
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
        startLoad(_state.value.selectedTab)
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
        if (_state.value.currentTabState is FavoritesTabState.Content) {
            _state.value = _state.value.copy(isRefreshing = true)
            val generation = ++loadGeneration
            loadJob?.cancel()
            cacheReloadJob?.cancel()
            loadJob = scope.launch {
                reloadTab(tab, CachePolicy.ForceRefresh, generation)
                if (generation != loadGeneration) return@launch
                _state.value = _state.value.copy(isRefreshing = false)
            }
        } else {
            startLoad(tab, CachePolicy.ForceRefresh)
        }
    }

    /** 整页加载（首次进入 / 错误重试 / 无内容可保留的手动刷新）：先进 Loading，再提交结果。 */
    private fun startLoad(tab: FavoritesTab, cachePolicy: CachePolicy = CachePolicy.Default) {
        val generation = ++loadGeneration
        loadJob?.cancel()
        cacheReloadJob?.cancel()
        loadJob = scope.launch { load(tab, cachePolicy, generation) }
    }

    /** 保留旧内容的重读（脏标记 / 手动刷新）：不进 Loading。 */
    private fun startReload(tab: FavoritesTab, cachePolicy: CachePolicy) {
        val generation = ++loadGeneration
        loadJob?.cancel()
        cacheReloadJob?.cancel()
        loadJob = scope.launch { reloadTab(tab, cachePolicy, generation) }
    }

    private suspend fun load(tab: FavoritesTab, cachePolicy: CachePolicy, generation: Long) {
        _state.value = _state.value.withTabState(tab, FavoritesTabState.Loading)
        val nextState = when (val result = loadVisibleFavorites(query(tab, cachePolicy))) {
            is DomainResult.Success -> FavoritesTabState.Content(
                rawResults = result.value,
                filterOptions = result.value.availableFilters(),
            )
            is DomainResult.Failure -> FavoritesTabState.Error(result.error.message)
        }
        if (generation != loadGeneration) return
        _state.value = _state.value.withTabState(tab, nextState).copy(isRefreshing = false)
    }

    /**
     * 该标签的收藏查询。抽出来是因为静默重读（[reloadCurrentTabFromCacheSilently]）必须用与
     * [load] 完全一致的参数——`favorites` 的缓存键把 `mediaTypes` / 分页 / `favoritePeople` 全编进去，
     * 参数差一个字就是另一份快照、必然 CacheOnly 未命中。
     */
    private fun query(tab: FavoritesTab, cachePolicy: CachePolicy) = MediaQuery(
        serverId = serverId,
        mediaTypes = tab.mediaTypes,
        favoritePeople = tab.favoritePeople,
        cachePolicy = cachePolicy,
    )

    private suspend fun loadVisibleFavorites(query: MediaQuery): DomainResult<List<SearchResult>> {
        val result = mediaRepo.favorites(query)
        if (result is DomainResult.Failure) return result
        return filterByVisibleCategories((result as DomainResult.Success).value, query.cachePolicy)
    }

    /**
     * 人物不参与媒体库分类过滤；媒体按可靠顶层库归属过滤。无法解析归属（Success(null)）时保留，
     * 偏好、库清单或归属解析失败则显式透传给首次加载/刷新各自的既有错误语义。
     *
     * @param cachePolicy 同时透传给 [MediaRepository.libraries]（ADR-0054）：静默重读要求零网络，
     *   若这里仍按 `Default` 读库列表，一次陈旧命中就会偷偷发起后台刷新。
     *   `resolveItemLibraryId` 仍可能走祖先链联网——那只发生在「有隐藏分类且条目自身 libraryId 不指向
     *   已知顶层库」时，与 `LibraryStateHolder.reloadFromCacheSilently` 接受的是同一处权衡。
     */
    private suspend fun filterByVisibleCategories(
        results: List<SearchResult>,
        cachePolicy: CachePolicy,
    ): DomainResult<List<SearchResult>> {
        if (results.none { it is SearchResult.Media }) return DomainResult.Success(results)
        val hiddenContext = when (val result = loadHiddenLibraryContext(cachePolicy)) {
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

    private suspend fun loadHiddenLibraryContext(cachePolicy: CachePolicy): DomainResult<HiddenLibraryContext> {
        val preference = when (val result = categoryPreferenceRepo.get(serverId)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val libraries = when (val result = mediaRepo.libraries(LibraryQuery(serverId, cachePolicy = cachePolicy))) {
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

/**
 * 该标签对应的缓存身份（ADR-0059）。演员标签落 `CachedPersonList`、发
 * [CachedContentKind.FavoritePeople]；其余标签落 `CachedMediaItem` + `CachedQueryResult`、
 * 发 [CachedContentKind.Favorites]。
 *
 * 与 `LibraryBrowserTab.cachedContentKind()` 同范式。返回非空：收藏页每个标签都有缓存。
 */
internal fun FavoritesTab.cachedContentKind(): CachedContentKind =
    if (favoritePeople) CachedContentKind.FavoritePeople else CachedContentKind.Favorites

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
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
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
            MediaPoster(
                images = result.images(),
                title = result.title(),
                imageScale = imageScale,
                episodeCount = mediaItem?.episodeCountIfSeriesOrSeason(),
                communityRating = mediaItem?.communityRating,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = result.title(),
                    style = MaterialTheme.typography.titleMedium,
                )
                result.subtitle(strings)?.let { subtitle ->
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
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
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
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
    is SearchResult.Media -> item.yearRangeLabel(strings.language)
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

internal fun favoritesStrings(): FavoritesStrings = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> FavoritesStrings(
        language = AppDisplayLanguage.SimplifiedChinese,
        title = "收藏",
        loading = "正在加载收藏...",
        empty = "当前筛选条件下没有收藏内容",
        filter = "筛选",
        display = "展示样式",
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
        display = "Display style",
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

internal data class FavoritesStrings(
    val language: AppDisplayLanguage,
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
        FavoritesDisplayStyle.List -> if (isChinese) "列表" else "List"
        FavoritesDisplayStyle.PosterGrid -> if (isChinese) "媒体卡片" else "Poster cards"
        FavoritesDisplayStyle.BackdropCards -> if (isChinese) "背景横版卡片" else "Backdrop cards"
        FavoritesDisplayStyle.BannerCards -> if (isChinese) "横幅卡片" else "Banner cards"
    }

    fun episodeCount(count: Int): String = if (isChinese) "$count 集" else "$count episodes"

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

package me.paxton.yanamix.feature.favorites

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.settings.reconcile
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterOptions
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import me.paxton.yanamix.ui.foundation.component.MediaPlaybackFilter
import me.paxton.yanamix.ui.foundation.component.matchesMediaItemFilter
import me.paxton.yanamix.ui.foundation.component.toMediaItemFilterOptions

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
    private val onSettingsReadFailure: (operation: String, error: Throwable) -> Unit = { _, _ -> },
    private val onSettingsWriteFailure: (operation: String, error: Throwable) -> Unit = { _, _ -> },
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
                    val stored = try {
                        readSetting(tab.displayStyleKey)
                            ?.let(MediaCardDisplayStyle::fromStorageValue)
                            ?: MediaCardDisplayStyle.PosterGrid
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        onSettingsReadFailure("readFavoritesDisplayStyle:${tab.name}", error)
                        MediaCardDisplayStyle.PosterGrid
                    }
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

    fun updateFilter(filter: MediaItemFilterState) {
        val tab = _state.value.selectedTab
        val current = _state.value.tabStates[tab]
        if (current is FavoritesTabState.Content) {
            _state.value = _state.value.withTabState(tab, current.copy(filter = filter))
        }
    }

    fun updateDisplayStyle(style: MediaCardDisplayStyle) {
        val tab = _state.value.selectedTab
        if (!tab.supportsDisplayStyle) return
        _state.value = _state.value.copy(
            displayStyles = _state.value.displayStyles + (tab to style),
        )
        scope.launch {
            try {
                writeSetting(tab.displayStyleKey, style.storageValue)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                onSettingsWriteFailure("writeFavoritesDisplayStyle:${tab.name}", error)
            }
        }
    }

    fun retry() {
        startLoad(_state.value.selectedTab, CachePolicy.ForceRefresh)
    }

    /**
     * ADR-0041 §5 / ADR-0043：手动刷新（触控下拉 / 桌面 F5 / TV 菜单键）。无条件重读当前标签，
     * 绕过本次访问内的缓存与脏标记。当前标签已在 Content 态时保留旧结果、只置页级
     * `isRefreshing` 叠加态（不闪整页 Loading）；重读失败保留旧数据，仅清 `isRefreshing`。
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
                filter = current?.filter ?: MediaItemFilterState(),
            )
            failure != null && current != null -> current
            failure != null -> FavoritesTabState.Error(failure.message)
            resource.lastLoadedAt != null -> FavoritesTabState.Content(
                rawResults = emptyList(),
                filterOptions = emptyList<SearchResult>().availableFilters(),
                filter = current?.filter ?: MediaItemFilterState(),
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

        val unresolvedIds = linkedSetOf<MediaId>()
        for (result in results) {
            val item = (result as? SearchResult.Media)?.item ?: continue
            unresolvedMediaId(item, hiddenContext.knownLibraryIds)?.let { unresolvedIds += it }
        }
        val resolvedById = if (unresolvedIds.isEmpty()) {
            emptyMap()
        } else {
            when (val batch = mediaRepo.resolveItemLibraryIds(serverId, unresolvedIds)) {
                is DomainResult.Success -> batch.value
                is DomainResult.Failure -> return batch
            }
        }
        val visible = mutableListOf<SearchResult>()
        for (result in results) {
            val item = (result as? SearchResult.Media)?.item
            if (item == null) {
                visible += result
                continue
            }
            when (
                val resolved = resolvedTopLevelLibraryId(
                    item = item,
                    knownLibraryIds = hiddenContext.knownLibraryIds,
                    resolvedById = resolvedById,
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

    private fun unresolvedMediaId(
        item: MediaItem,
        knownLibraryIds: Set<LibraryId>,
    ): MediaId? {
        val own = item.libraryId
        if (item.type != MediaType.Episode && own != null && own in knownLibraryIds) {
            return null
        }
        return when (item.type) {
            MediaType.Episode -> item.seriesRef?.mediaId
            else -> item.ref.mediaId
        }
    }

    private fun resolvedTopLevelLibraryId(
        item: MediaItem,
        knownLibraryIds: Set<LibraryId>,
        resolvedById: Map<MediaId, DomainResult<LibraryId?>>,
    ): DomainResult<LibraryId?> {
        val own = item.libraryId
        if (item.type != MediaType.Episode && own != null && own in knownLibraryIds) {
            return DomainResult.Success(own)
        }
        val idToResolve = when (item.type) {
            MediaType.Episode -> item.seriesRef?.mediaId ?: return DomainResult.Success(null)
            else -> item.ref.mediaId
        }
        return resolvedById[idToResolve]
            ?: DomainResult.Failure(DomainError.StorageFailure("Missing attribution result for ${idToResolve.value}."))
    }
}

internal fun List<SearchResult>.availableFilters(): MediaItemFilterOptions =
    mapNotNull { (it as? SearchResult.Media)?.item }.toMediaItemFilterOptions()

internal fun applyFavoritesResultView(
    results: List<SearchResult>,
    filter: MediaItemFilterState,
): List<SearchResult> = if (filter == MediaItemFilterState()) {
    results
} else {
    results.filter { result ->
        when (result) {
            is SearchResult.Media -> result.item.matchesMediaItemFilter(filter)
            is SearchResult.Person -> filter.matchesPersonResult()
        }
    }
}

private fun MediaItemFilterState.matchesPersonResult(): Boolean =
    selectedGenres.isEmpty() &&
        selectedTags.isEmpty() &&
        selectedYears.isEmpty() &&
        selectedYearDecades.isEmpty() &&
        selectedRatings.isEmpty() &&
        (playback == MediaPlaybackFilter.All || playback == MediaPlaybackFilter.Unwatched)

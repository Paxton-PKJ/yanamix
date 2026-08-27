package me.paxton.yanamix.feature.librarybrowser

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.Tag
import me.paxton.yanamix.domain.media.TagQuery
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import me.paxton.yanamix.ui.foundation.component.applyMediaItemFilter

class LibraryBrowserStateHolder(
    private val mediaRepo: MediaRepository,
    private val serverId: ServerId,
    private val libraryId: LibraryId,
    private val libraryName: String,
    private val scope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
    private val currentUserId: me.paxton.yanamix.domain.id.UserId? = null,
) {
    private val _state = MutableStateFlow<LibraryBrowserUiState>(LibraryBrowserUiState.Loading)
    val state: StateFlow<LibraryBrowserUiState> = _state.asStateFlow()

    // 后台 SWR 刷新落库后的静默重读任务。用它做「已在重读中就不重复启动」的收敛。
    private var cacheReloadJob: Job? = null

    init {
        scope.launch { selectTab(LibraryBrowserTab.All, CachePolicy.Default) }
        observeCacheRefresh()
    }

    /**
     * 订阅「缓存已刷新」（ADR-0041 机制 + 本轮 cache-first 提案 Decision 3）。
     *
     * 命中陈旧缓存时仓储会立刻返回旧快照并在后台回源，而后台刷新的结果此前**没有任何回传通道**
     * ——于是 SWR 的后半句「刷新完成后更新页面」对用户不可见。收到事件即以
     * [CachePolicy.CacheOnly] 静默重读当前页签（零网络，且已离开主线程），只换该页签的数据。
     *
     * 只处理缓存端点页签（见 [cachedContentKind]）：全部 / 合集 / 文件夹（browse）、题材（genres）、
     * 继续播放（watchHistory，ADR-0052 起）。收藏与标签是实时端点，与缓存刷新无关。
     */
    private fun observeCacheRefresh() {
        scope.launch {
            dataChangeBus.events.collect { event ->
                if (event !is DataChangeEvent.CachedContentRefreshed) return@collect
                if (event.serverId != serverId) return@collect
                if (event.userId != null && event.userId != currentUserId) return@collect
                val tab = (_state.value as? LibraryBrowserUiState.Content)?.content?.selectedTab ?: return@collect
                if (event.kind != tab.cachedContentKind()) return@collect
                // 一次加载可能触发同类多条查询各自的后台刷新，于是会来多个事件。
                // 「已在重读中就不再启动」是自然收敛，不是节流阈值、也不设次数上限。
                if (cacheReloadJob?.isActive == true) return@collect
                cacheReloadJob = scope.launch { reloadSelectedTabFromCacheSilently() }
            }
        }
    }

    /**
     * 静默重读当前页签：不进 Loading、不置 loadingTab / isRefreshing（这不是用户发起的操作，
     * 不该出现进度指示，也不能把已显示的网格换成转圈）。
     * 读失败（含 CacheOnly 未命中）保留旧内容、不覆盖为 Error，沿用 ADR-0041 §4.5 的重读失败语义。
     */
    private suspend fun reloadSelectedTabFromCacheSilently() {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content ?: return
        val policy = CachePolicy.CacheOnly
        val updated = when (current.selectedTab) {
            LibraryBrowserTab.All ->
                (loadAllItems(policy) as? DomainResult.Success)?.let { current.copy(allItems = it.value) }
            LibraryBrowserTab.BoxSets ->
                (loadBoxSets(policy) as? DomainResult.Success)?.let { current.copy(boxSets = it.value) }
            LibraryBrowserTab.Folders ->
                (loadFolders(policy) as? DomainResult.Success)?.let { current.copy(folders = it.value) }
            LibraryBrowserTab.Genres ->
                (mediaRepo.genres(GenreQuery(serverId, libraryId, policy)) as? DomainResult.Success)
                    ?.let { current.copy(genres = it.value) }
            LibraryBrowserTab.ContinueWatching ->
                (loadContinueWatching(policy) as? DomainResult.Success)?.let { current.copy(continueWatching = it.value) }
            LibraryBrowserTab.Favorites, LibraryBrowserTab.Tags -> null
        } ?: return
        // 期间用户可能已切走页签：只在目标页签仍是当次那一个时提交。
        val latest = (_state.value as? LibraryBrowserUiState.Content)?.content ?: return
        if (latest.selectedTab != current.selectedTab) return
        _state.value = LibraryBrowserUiState.Content(updated.copy(selectedTab = latest.selectedTab, loadingTab = latest.loadingTab))
    }

    fun selectTab(tab: LibraryBrowserTab) {
        scope.launch { selectTab(tab, CachePolicy.Default) }
    }

    fun updateDisplayStyle(style: MediaCardDisplayStyle) {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content ?: return
        _state.value = LibraryBrowserUiState.Content(current.copy(displayStyle = style))
    }

    fun updateFilter(filter: MediaItemFilterState) {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content ?: return
        _state.value = LibraryBrowserUiState.Content(current.copy(filter = filter))
    }

    fun retry() {
        val tab = (_state.value as? LibraryBrowserUiState.Content)?.content?.selectedTab ?: LibraryBrowserTab.All
        scope.launch { selectTab(tab, CachePolicy.ForceRefresh) }
    }

    /**
     * 手动刷新（ADR-0043）。进库为缓存端点，无条件以 [CachePolicy.ForceRefresh] 重读当前选中页签。
     */
    fun forceRefresh() {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content
        if (current == null) {
            scope.launch { selectTab(LibraryBrowserTab.All, CachePolicy.ForceRefresh) }
            return
        }
        scope.launch { refreshTab(current.selectedTab, current) }
    }

    private suspend fun refreshTab(tab: LibraryBrowserTab, preserve: LibraryBrowserContent) {
        _state.value = LibraryBrowserUiState.Content(preserve.copy(isRefreshing = true))
        val result: DomainResult<LibraryBrowserContent> = when (tab) {
            LibraryBrowserTab.All -> when (val r = loadAllItems(CachePolicy.ForceRefresh)) {
                is DomainResult.Success -> {
                    cacheSeriesAttribution(r.value)
                    DomainResult.Success(preserve.copy(allItems = r.value))
                }
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.ContinueWatching -> when (val r = loadContinueWatching(CachePolicy.ForceRefresh)) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(continueWatching = r.value))
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.Favorites -> when (val r = loadFavorites(CachePolicy.ForceRefresh)) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(favorites = r.value))
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.Genres -> when (
                val r = mediaRepo.genres(GenreQuery(serverId, libraryId, CachePolicy.ForceRefresh))
            ) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(genres = r.value))
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.Tags -> when (
                val r = mediaRepo.tags(TagQuery(serverId, libraryId, CachePolicy.ForceRefresh))
            ) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(tags = r.value))
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.BoxSets -> when (val r = loadBoxSets(CachePolicy.ForceRefresh)) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(boxSets = r.value))
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.Folders -> when (val r = loadFolders(CachePolicy.ForceRefresh)) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(folders = r.value))
                is DomainResult.Failure -> r
            }
        }
        _state.value = when (result) {
            is DomainResult.Success -> LibraryBrowserUiState.Content(result.value.copy(isRefreshing = false))
            is DomainResult.Failure -> LibraryBrowserUiState.Content(preserve.copy(isRefreshing = false))
        }
    }

    private suspend fun selectTab(tab: LibraryBrowserTab, cachePolicy: CachePolicy) {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content
            ?: LibraryBrowserContent(libraryName = libraryName, selectedTab = tab)
        val next = current.copy(selectedTab = tab, loadingTab = tab)
        _state.value = LibraryBrowserUiState.Content(next)

        when (tab) {
            LibraryBrowserTab.All -> loadTabCached(
                next = next,
                cachePolicy = cachePolicy,
                cached = { it.allItems },
                afterLoad = { cacheSeriesAttribution(it) },
                mapSuccess = { items -> next.copy(allItems = items, loadingTab = null) },
            )
            LibraryBrowserTab.ContinueWatching -> loadTabCached(
                next = next,
                cachePolicy = cachePolicy,
                cached = { it.continueWatching },
                mapSuccess = { items -> next.copy(continueWatching = items, loadingTab = null) },
            )
            LibraryBrowserTab.Favorites -> loadTabCached(
                next = next,
                cachePolicy = cachePolicy,
                cached = { it.favorites },
                mapSuccess = { items -> next.copy(favorites = items, loadingTab = null) },
            )
            LibraryBrowserTab.Genres -> {
                if (next.genres != null && cachePolicy != CachePolicy.ForceRefresh) {
                    _state.value = LibraryBrowserUiState.Content(next.copy(loadingTab = null))
                    return
                }
                _state.value = when (val result = mediaRepo.genres(GenreQuery(serverId, libraryId, cachePolicy))) {
                    is DomainResult.Success -> LibraryBrowserUiState.Content(
                        next.copy(genres = result.value, loadingTab = null),
                    )
                    is DomainResult.Failure -> LibraryBrowserUiState.Error(result.error.message)
                }
            }
            LibraryBrowserTab.Tags -> {
                if (next.tags != null && cachePolicy != CachePolicy.ForceRefresh) {
                    _state.value = LibraryBrowserUiState.Content(next.copy(loadingTab = null))
                    return
                }
                _state.value = when (val result = mediaRepo.tags(TagQuery(serverId, libraryId, cachePolicy))) {
                    is DomainResult.Success -> LibraryBrowserUiState.Content(
                        next.copy(tags = result.value, loadingTab = null),
                    )
                    is DomainResult.Failure -> LibraryBrowserUiState.Error(result.error.message)
                }
            }
            LibraryBrowserTab.BoxSets -> loadTabCached(
                next = next,
                cachePolicy = cachePolicy,
                cached = { it.boxSets },
                mapSuccess = { items -> next.copy(boxSets = items, loadingTab = null) },
            )
            LibraryBrowserTab.Folders -> loadTabCached(
                next = next,
                cachePolicy = cachePolicy,
                cached = { it.folders },
                mapSuccess = { items -> next.copy(folders = items, loadingTab = null) },
            )
        }
    }

    private suspend fun loadTabCached(
        next: LibraryBrowserContent,
        cachePolicy: CachePolicy,
        cached: (LibraryBrowserContent) -> List<MediaItem>?,
        afterLoad: suspend (List<MediaItem>) -> Unit = {},
        mapSuccess: (List<MediaItem>) -> LibraryBrowserContent,
    ) {
        if (cached(next) != null && cachePolicy != CachePolicy.ForceRefresh) {
            _state.value = LibraryBrowserUiState.Content(next.copy(loadingTab = null))
            return
        }
        val result = when (next.selectedTab) {
            LibraryBrowserTab.All -> loadAllItems(cachePolicy)
            LibraryBrowserTab.ContinueWatching -> loadContinueWatching(cachePolicy)
            LibraryBrowserTab.Favorites -> loadFavorites(cachePolicy)
            LibraryBrowserTab.BoxSets -> loadBoxSets(cachePolicy)
            LibraryBrowserTab.Folders -> loadFolders(cachePolicy)
            else -> error("loadTabCached only for item lists")
        }
        _state.value = when (result) {
            is DomainResult.Success -> {
                afterLoad(result.value)
                LibraryBrowserUiState.Content(mapSuccess(result.value))
            }
            is DomainResult.Failure -> LibraryBrowserUiState.Error(result.error.message)
        }
    }

    private suspend fun cacheSeriesAttribution(items: List<MediaItem>) {
        val entries = items
            .filter { it.type == MediaType.Series }
            .associate { it.ref.mediaId to libraryId }
        if (entries.isEmpty()) return
        mediaRepo.cacheItemLibraryAttribution(serverId, entries)
    }

    private suspend fun loadAllItems(cachePolicy: CachePolicy): DomainResult<List<MediaItem>> =
        mediaRepo.browse(
            MediaQuery(
                serverId = serverId,
                libraryId = libraryId,
                recursive = true,
                mediaTypes = mediaCardTypes,
                cachePolicy = cachePolicy,
            ),
        )

    private suspend fun loadContinueWatching(cachePolicy: CachePolicy): DomainResult<List<MediaItem>> =
        mediaRepo.watchHistory(
            MediaQuery(
                serverId = serverId,
                libraryId = libraryId,
                recursive = true,
                mediaTypes = mediaCardTypes,
                cachePolicy = cachePolicy,
            ),
        )

    private suspend fun loadFavorites(cachePolicy: CachePolicy): DomainResult<List<MediaItem>> =
        when (
            val result = mediaRepo.favorites(
                MediaQuery(
                    serverId = serverId,
                    libraryId = libraryId,
                    recursive = true,
                    mediaTypes = mediaCardTypes,
                    cachePolicy = cachePolicy,
                ),
            )
        ) {
            is DomainResult.Success -> DomainResult.Success(
                result.value.mapNotNull { (it as? SearchResult.Media)?.item },
            )
            is DomainResult.Failure -> result
        }

    private suspend fun loadBoxSets(cachePolicy: CachePolicy): DomainResult<List<MediaItem>> =
        mediaRepo.browse(
            MediaQuery(
                serverId = serverId,
                libraryId = libraryId,
                recursive = true,
                mediaTypes = setOf(MediaType.Collection),
                cachePolicy = cachePolicy,
            ),
        )

    private suspend fun loadFolders(cachePolicy: CachePolicy): DomainResult<List<MediaItem>> =
        when (
            val result = mediaRepo.browse(
                MediaQuery(
                    serverId = serverId,
                    libraryId = libraryId,
                    recursive = false,
                    cachePolicy = cachePolicy,
                ),
            )
        ) {
            is DomainResult.Success -> DomainResult.Success(
                result.value.filter { item -> item.type == MediaType.Folder },
            )
            is DomainResult.Failure -> result
        }
}

internal val mediaCardTypes = setOf(MediaType.Movie, MediaType.Series)

/**
 * 该页签的数据来自哪一类缓存端点；实时端点返回 `null`（与「缓存已刷新」事件无关）。
 *
 * 依据 `.trellis/spec/backend/network-retry-cache-governance.md` §3：只有 libraries/latest/browse/genres
 * 走 12h TTL + SWR。全部 / 合集 / 文件夹三个页签底层都是 `browse`（见各 `load*`），题材是 `genres`；
 * 继续播放（`watchHistory`）、收藏（`favorites`）、标签（`tags`）均不缓存。
 */
internal fun LibraryBrowserTab.cachedContentKind(): CachedContentKind? = when (this) {
    LibraryBrowserTab.All, LibraryBrowserTab.BoxSets, LibraryBrowserTab.Folders -> CachedContentKind.Browse
    LibraryBrowserTab.Genres -> CachedContentKind.Genres
    // 继续播放自 ADR-0052 起也是缓存端点（TTL=0，永远重新校验）。
    LibraryBrowserTab.ContinueWatching -> CachedContentKind.WatchHistory
    LibraryBrowserTab.Favorites, LibraryBrowserTab.Tags -> null
}

/** 全部 / 收藏本地筛选：复用 foundation [applyMediaItemFilter]。 */
internal fun List<MediaItem>.applyBrowserFilter(filter: MediaItemFilterState): List<MediaItem> =
    applyMediaItemFilter(filter)

package me.paxton.yanamix.feature.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaSort
import me.paxton.yanamix.domain.media.MediaSortField
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PageRequest
import me.paxton.yanamix.domain.media.SortDirection
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.reconcile

class LibraryStateHolder(
    private val mediaRepo: MediaRepository,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
) {
    private val _state = MutableStateFlow<LibraryUiState>(LibraryUiState.Loading)
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    // 分类管理弹窗数据源（全部分类含未勾选，按偏好顺序）。设为可观察 StateFlow，让弹窗的
    // 勾选 / 排序改动即时反映到弹窗自身 UI，而无需触发页面重组或网络请求（ADR-0035：延迟到退出弹窗才应用）。
    private val _categories = MutableStateFlow<List<LibraryCategoryUi>>(emptyList())
    val categories: StateFlow<List<LibraryCategoryUi>> = _categories.asStateFlow()

    // 最近一次加载得到的对齐分类列表与偏好，供分类管理弹窗的勾选/排序即时更新。
    private var cachedLibraries: List<me.paxton.yanamix.domain.media.LibrarySummary> = emptyList()
    private var cachedPreference: LibraryCategoryPreference = LibraryCategoryPreference.Empty

    // 完整已加载数据集（ADR-0035）：保留「全部分类」（含隐藏）的分区、完整继续观看、完整推荐列表，
    // 使退出弹窗后的重组纯本地完成（过滤 + 排序），不触发任何网络请求，从而让重排动画连续不闪断。
    private var allSections: List<LibrarySection> = emptyList()
    private var allWatchHistory: List<MediaItem> = emptyList()
    private var allLatest: List<MediaItem> = emptyList()

    // 条目 itemId -> 顶层库 libraryId 归属映射（ADR-0035），在 load 时对「自身 libraryId 不指向已知顶层库」的
    // 条目（剧集按 seriesId、parentId 缺失/指向子文件夹的电影按自身 id）解析一次并缓存，
    // 使按可见性过滤继续观看 / 推荐时同步判定。未解析者不入表 -> 过滤时保留（不误伤）。
    private val itemLibraryById: MutableMap<MediaId, LibraryId> = mutableMapOf()

    // 本服务器全部顶层库 id（含隐藏）。用于判断某条目自身的 libraryId 是否可信：
    // 若在此集合内则直接采信（平库，零请求）；否则（null 或指向非顶层库节点）走祖先链归属解析。
    private var knownLibraryIds: Set<LibraryId> = emptySet()

    // 分类管理弹窗打开时的偏好快照（ADR-0035）：用于退出弹窗时判断是否有净变化。
    // 非空表示弹窗处于打开态；退出时与 cachedPreference 比较，有变化才持久化 + 本地重组，无变化则完全跳过。
    private var preEditPreference: LibraryCategoryPreference? = null

    // ADR-0041：继续观看行的脏标记。收到「观看状态变更 / 播放结束」事件时置位（本页不在栈顶，不立即重读），
    // 待页面下次可见（Route 层调 onVisible）时才重读继续观看，成功后清位；重读失败保留旧数据并保留脏位。
    private var dirtyWatchHistory: Boolean = false

    init {
        scope.launch { load(CachePolicy.Default) }
        observeDataChanges()
    }

    // ADR-0041：媒体库只关心影响「继续观看」行的变更——显式 mark watched/unwatched 与播放结束。
    // 只置脏、不在此重读（本页多处于离屏），把重读推迟到可见边界，避免离屏页被频繁唤醒发网络请求。
    private fun observeDataChanges() {
        scope.launch {
            dataChangeBus.events.collect { event ->
                when (event) {
                    is DataChangeEvent.WatchedChanged,
                    is DataChangeEvent.PlaybackProgressChanged,
                    -> {
                        if (event.ref.serverId == serverId) dirtyWatchHistory = true
                    }
                    is DataChangeEvent.FavoriteChanged -> Unit // 收藏不影响媒体库任何行
                }
            }
        }
    }

    /**
     * ADR-0041：页面进入可见（标签变为活动 / 顶层 route 回到本页）时由 Route 层调用。
     * 仅当继续观看被标脏时重读观看历史（实时端点）；未标脏不发请求。重读失败保留旧数据 + 保留脏位。
     */
    fun onVisible() {
        if (!dirtyWatchHistory) return
        scope.launch { reloadWatchHistory() }
    }

    private suspend fun reloadWatchHistory() {
        // 只有已进入 Content 态才做局部重读；Loading/Error/Empty 态由既有 load/retry 负责，不在此干预。
        val current = _state.value as? LibraryUiState.Content ?: return
        val result = mediaRepo.watchHistory(
            MediaQuery(
                serverId = serverId,
                mediaTypes = setOf(MediaType.Movie, MediaType.Episode),
                cachePolicy = CachePolicy.Default,
            ),
        )
        when (result) {
            is DomainResult.Success -> {
                // 归属解析后按可见性过滤，与 load 路径一致；成功才清脏。
                resolveAttribution(result.value)
                allWatchHistory = result.value
                _state.value = buildContentState().let { rebuilt ->
                    // buildContentState 在无可见分区时返回 Empty；此处仅刷新继续观看行，保持既有 Content 结构。
                    if (rebuilt is LibraryUiState.Content) current.copy(watchHistoryItems = rebuilt.watchHistoryItems) else current
                }
                dirtyWatchHistory = false
            }
            // 重读失败：保留旧继续观看数据 + 保留脏位，下次可见再试；不伪造成功、不置 Error 覆盖整页（ADR-0041）。
            is DomainResult.Failure -> Unit
        }
    }

    fun retry() {
        forceRefresh()
    }

    /**
     * ADR-0041 §5 / ADR-0043：手动刷新（触控下拉 / 桌面 F5 / TV 菜单键）。绕过缓存与脏标记，
     * 走 `ForceRefresh` 无条件重读。已在 Content 态则保留旧内容、只置 `isRefreshing` 叠加态（不闪整页
     * Loading）；非 Content 态由 [load] 走整页 Loading（无旧内容可保留）。语义独立于 [onVisible]（脏标记重读）。
     * `retry()`（错误态重试）复用同一路径。
     */
    fun forceRefresh() {
        scope.launch {
            val current = _state.value
            if (current is LibraryUiState.Content) {
                _state.value = current.copy(isRefreshing = true)
                // 内容态手动刷新失败时保留旧内容（ADR-0041 §4.5 / ADR-0043 决策）：把刷新前内容传入 load，
                // 失败分支恢复该内容并清 isRefreshing，而非以 Error 覆盖整页。
                load(CachePolicy.ForceRefresh, preserveOnError = current)
            } else {
                load(CachePolicy.ForceRefresh)
            }
        }
    }

    /**
     * @param preserveOnError 非空表示本次为「内容态手动刷新」：任一数据源失败时恢复该内容（清 isRefreshing）、
     *   保留旧数据，不以 Error 覆盖整页（ADR-0041 §4.5：失败保留旧数据，不伪造成功、不静默清脏）。
     *   为空则为初次加载 / 错误重试：失败走整页 Error（既有语义）。
     */
    private suspend fun load(
        cachePolicy: CachePolicy,
        preserveOnError: LibraryUiState.Content? = null,
    ) {
        if (_state.value !is LibraryUiState.Content) {
            _state.value = LibraryUiState.Loading
        }
        // 失败落地：内容态刷新→恢复旧内容（清 isRefreshing）；否则整页 Error。
        fun fail(message: String) {
            _state.value = preserveOnError?.copy(isRefreshing = false)
                ?: LibraryUiState.Error(message)
        }

        val latestItemsResult = mediaRepo.latest(
            MediaQuery(
                serverId = serverId,
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
                page = PageRequest(limit = 15),
                cachePolicy = cachePolicy,
            ),
        )
        val latestItems = (latestItemsResult as? DomainResult.Success)?.value.orEmpty()

        val watchHistoryResult = mediaRepo.watchHistory(
            MediaQuery(
                serverId = serverId,
                mediaTypes = setOf(MediaType.Movie, MediaType.Episode),
                cachePolicy = cachePolicy,
            ),
        )
        val watchHistoryItems = when (watchHistoryResult) {
            is DomainResult.Success -> watchHistoryResult.value
            is DomainResult.Failure -> {
                fail(watchHistoryResult.error.message)
                return
            }
        }

        val libsResult = mediaRepo.libraries(LibraryQuery(serverId, cachePolicy = cachePolicy))
        val libraries = when (libsResult) {
            is DomainResult.Success -> libsResult.value
            is DomainResult.Failure -> {
                fail(libsResult.error.message)
                return
            }
        }

        if (libraries.isEmpty()) {
            _state.value = LibraryUiState.Empty
            return
        }

        // 读取本服务器的分类显隐 + 排序偏好，与真实分类列表对齐（ADR-0034）。
        // 读取失败不阻断媒体库展示：退回空偏好，reconcile 时全部默认可见。
        val preferenceResult = categoryPreferenceRepo.get(serverId)
        val preference = when (preferenceResult) {
            is DomainResult.Success -> preferenceResult.value
            is DomainResult.Failure -> LibraryCategoryPreference.Empty
        }
        val reconciled = preference.reconcile(libraries)
        // 对齐后若与存储不一致（剔除失效分类 / 落地新分类默认可见），回写清理后的偏好。
        if (reconciled.changed) {
            categoryPreferenceRepo.set(serverId, reconciled.preference)
        }
        // 缓存对齐后的分类列表与偏好，供分类管理弹窗即时勾选 / 排序。
        cachedLibraries = reconciled.orderedLibraries
        cachedPreference = reconciled.preference
        // 全部顶层库 id（含隐藏），用于归属解析时判断条目自身 libraryId 是否可信（ADR-0035）。
        knownLibraryIds = reconciled.orderedLibraries.mapTo(mutableSetOf()) { it.id }
        _categories.value = buildCategories()

        // ADR-0035：加载「全部分类」（含隐藏）的分区，构成完整数据集，使退出弹窗后的显隐/排序变化纯本地重组。
        // 单库分区 browse 走缓存（CachingMediaRepository），首次之后为缓存命中；不是每次翻动都请求全部库。
        val sections = reconciled.orderedLibraries.map { lib ->
            val itemsResult = mediaRepo.browse(
                MediaQuery(
                    serverId = serverId,
                    libraryId = lib.id,
                    mediaTypes = setOf(MediaType.Movie, MediaType.Series),
                    sort = MediaSort(MediaSortField.CreatedAt, SortDirection.Descending),
                    page = PageRequest(limit = 15),
                    cachePolicy = cachePolicy,
                ),
            )
            val items = when (itemsResult) {
                is DomainResult.Success -> itemsResult.value
                is DomainResult.Failure -> {
                    fail(itemsResult.error.message)
                    return
                }
            }
            LibrarySection(library = lib, items = items)
        }

        // 继续观看与推荐中「自身 libraryId 不指向已知顶层库」的条目：解析其顶层库归属（ADR-0035），
        // 先本地归属缓存、未命中走祖先链兜底。剧集按 seriesId 解析；parentId 缺失/指向子文件夹的电影按自身 id 解析。
        // 平库条目（libraryId 已是已知顶层库）直接采信，不发请求。
        resolveAttribution(latestItems + watchHistoryItems)

        allLatest = latestItems
        allWatchHistory = watchHistoryItems
        allSections = sections

        _state.value = buildContentState()
    }

    /**
     * 由完整数据集 + 当前偏好推导可见视图（ADR-0035）：分区按偏好顺序过滤可见，
     * 推荐与继续观看按可见性过滤。纯本地，无网络。
     */
    private fun buildContentState(): LibraryUiState {
        val orderIndex = cachedPreference.entries.withIndex()
            .associate { (index, entry) -> entry.libraryId to index }
        val visibleIds = cachedPreference.entries
            .filter { it.visible }
            .mapTo(mutableSetOf()) { it.libraryId }

        val visibleSections = allSections
            .filter { it.library.id in visibleIds }
            .sortedBy { orderIndex[it.library.id] ?: Int.MAX_VALUE }

        if (visibleSections.isEmpty()) {
            return LibraryUiState.Empty
        }

        // 推荐（latest）与继续观看按同一归属判定过滤（ADR-0035）：条目自身 libraryId 若是已知顶层库则直接判定；
        // 否则用祖先链解析出的归属（剧集经 seriesId、电影经自身 id）判定；仍无归属者保留（不误伤）。
        val visibleLatest = allLatest.filter { item ->
            isItemVisible(item, visibleIds)
        }
        val visibleWatchHistory = allWatchHistory.filter { item ->
            isItemVisible(item, visibleIds)
        }

        return LibraryUiState.Content(
            latestItems = visibleLatest,
            watchHistoryItems = visibleWatchHistory,
            sections = visibleSections,
        )
    }

    /**
     * 条目是否在可见集合内（ADR-0035，推荐与继续观看共用）：
     * 经 [resolvedLibraryId] 取得顶层库归属；解析不出（无 seriesRef / 未命中归属）-> 保留（不误伤）。
     */
    private fun isItemVisible(item: MediaItem, visibleIds: Set<LibraryId>): Boolean {
        val libraryId = resolvedLibraryId(item) ?: return true
        return libraryId in visibleIds
    }

    /**
     * 解析条目所属顶层库 id（ADR-0035）：
     * - 剧集：经 seriesId -> 顶层库归属映射（[itemLibraryById]）判定；无 seriesRef 或未解析 -> null。
     * - 其他（电影/剧集顶层项）：自身 libraryId 若是已知顶层库则直接采信；否则查归属映射；仍无 -> null。
     */
    private fun resolvedLibraryId(item: MediaItem): LibraryId? =
        when (item.type) {
            MediaType.Episode -> {
                val seriesId = item.seriesRef?.mediaId ?: return null
                itemLibraryById[seriesId]
            }
            else -> {
                val own = item.libraryId
                if (own != null && own in knownLibraryIds) own else itemLibraryById[item.ref.mediaId]
            }
        }

    /**
     * 解析继续观看 / 推荐中「自身 libraryId 不指向已知顶层库」的条目归属（ADR-0035）。
     * 逐个去重解析：命中本地归属缓存则零请求；未命中走数据源祖先链兜底并回写缓存。
     * - 剧集按 seriesId 解析，归属映射键为 seriesId。
     * - 其他条目自身 libraryId 已是已知顶层库者跳过（平库可信）；否则按自身 id 解析，键为自身 id。
     * 解析失败或无归属者不入表 -> 过滤时保留该条目（不误伤）。
     */
    private suspend fun resolveAttribution(items: List<MediaItem>) {
        for (item in items) {
            val (refToResolve, key) = when (item.type) {
                MediaType.Episode -> {
                    val seriesRef = item.seriesRef ?: continue
                    seriesRef to seriesRef.mediaId
                }
                else -> {
                    val own = item.libraryId
                    if (own != null && own in knownLibraryIds) continue
                    item.ref to item.ref.mediaId
                }
            }
            if (itemLibraryById.containsKey(key)) continue
            when (val result = mediaRepo.resolveItemLibraryId(refToResolve)) {
                is DomainResult.Success -> result.value?.let { itemLibraryById[key] = it }
                is DomainResult.Failure -> Unit // 解析失败不入表 -> 保留该条目
            }
        }
    }

    /**
     * 分类管理弹窗展示用：全部分类（含未勾选），按当前偏好顺序。
     * 基于最近一次加载缓存的分类列表（顺序）与偏好（勾选）构建。
     */
    private fun buildCategories(): List<LibraryCategoryUi> {
        val visibleIds = cachedPreference.entries
            .filter { it.visible }
            .mapTo(mutableSetOf()) { it.libraryId }
        return cachedLibraries.map { lib ->
            LibraryCategoryUi(library = lib, visible = lib.id in visibleIds)
        }
    }

    /** 分类管理弹窗打开：记录偏好快照，用于退出时判断净变化（ADR-0035）。 */
    fun onCategorySheetOpen() {
        preEditPreference = cachedPreference
    }

    /**
     * 分类管理弹窗退出（ADR-0035）：与打开时快照比较，有净变化才持久化偏好 + 本地重组页面（一次）；
     * 无变化则完全跳过（不持久化、不重组、不动画）。
     */
    fun onCategorySheetDismiss() {
        val snapshot = preEditPreference
        preEditPreference = null
        // 无快照（未记录到打开）或偏好未变：跳过。data class 结构相等，条目顺序变化亦视为变化。
        if (snapshot == null || snapshot == cachedPreference) return
        val applied = cachedPreference
        scope.launch {
            categoryPreferenceRepo.set(serverId, applied)
        }
        // 本地重组：由完整数据集按新偏好过滤 + 排序，单次状态切换驱动 LazyColumn 重排动画。
        _state.value = buildContentState()
    }

    /**
     * 修改单个分类的勾选状态（ADR-0035）：仅更新偏好与弹窗数据源，即时反映到弹窗复选框；
     * 不持久化、不重组页面——延迟到退出弹窗（[onCategorySheetDismiss]）一次性应用。
     */
    fun setCategoryVisible(libraryId: LibraryId, visible: Boolean) {
        val updatedEntries = cachedPreference.entries.map { entry ->
            if (entry.libraryId == libraryId) entry.copy(visible = visible) else entry
        }
        cachedPreference = LibraryCategoryPreference(updatedEntries)
        // 仅勾选变化：保持弹窗列表顺序不动，复选框就地更新。
        _categories.value = buildCategories()
    }

    /**
     * 按新顺序重排分类偏好（ADR-0035）：仅更新偏好、弹窗列表顺序与数据源；
     * 不持久化、不重组页面——延迟到退出弹窗（[onCategorySheetDismiss]）一次性应用。
     */
    fun reorderCategories(orderedIds: List<LibraryId>) {
        val entriesById = cachedPreference.entries.associateBy { it.libraryId }
        val reordered = orderedIds.mapNotNull { entriesById[it] }
        // 保底：把未在 orderedIds 中出现的条目按原顺序追加到末尾，避免顺序上报不全时丢条目。
        val missing = cachedPreference.entries.filter { it.libraryId !in orderedIds }
        cachedPreference = LibraryCategoryPreference(reordered + missing)
        // 同步按新顺序重排缓存的分类列表，使弹窗拖拽结果即时反映。
        val orderIndex = cachedPreference.entries.withIndex()
            .associate { (index, entry) -> entry.libraryId to index }
        cachedLibraries = cachedLibraries.sortedBy { orderIndex[it.id] ?: Int.MAX_VALUE }
        _categories.value = buildCategories()
    }
}

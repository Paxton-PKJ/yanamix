package me.paxton.yanamix.feature.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaSort
import me.paxton.yanamix.domain.media.MediaSortField
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PageRequest
import me.paxton.yanamix.domain.media.SortDirection
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.reconcile

class LibraryStateHolder(
    private val mediaRepo: MediaRepository,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<LibraryUiState>(LibraryUiState.Loading)
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    // 分类管理弹窗数据源（全部分类含未勾选，按偏好顺序）。设为可观察 StateFlow，让弹窗的
    // 勾选 / 排序改动即时反映到 UI，而无需等待随后异步的分区重载（重载会重新发起网络请求）。
    private val _categories = MutableStateFlow<List<LibraryCategoryUi>>(emptyList())
    val categories: StateFlow<List<LibraryCategoryUi>> = _categories.asStateFlow()

    // 缓存最近一次对齐用到的真实分类列表与偏好，供分类管理弹窗的勾选/排序即时更新，
    // 无需为每次改动重新拉取分类列表（改动后仅用缓存策略重载分区）。
    private var cachedLibraries: List<me.paxton.yanamix.domain.media.LibrarySummary> = emptyList()
    private var cachedPreference: LibraryCategoryPreference = LibraryCategoryPreference.Empty

    init {
        scope.launch { load(CachePolicy.Default) }
    }

    fun retry() {
        scope.launch {
            val current = _state.value
            if (current is LibraryUiState.Content) {
                _state.value = current.copy(isRefreshing = true)
            }
            load(CachePolicy.ForceRefresh)
        }
    }

    private suspend fun load(cachePolicy: CachePolicy) {
        if (_state.value !is LibraryUiState.Content) {
            _state.value = LibraryUiState.Loading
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
                _state.value = LibraryUiState.Error(watchHistoryResult.error.message)
                return
            }
        }

        val libsResult = mediaRepo.libraries(LibraryQuery(serverId, cachePolicy = cachePolicy))
        val libraries = when (libsResult) {
            is DomainResult.Success -> libsResult.value
            is DomainResult.Failure -> {
                _state.value = LibraryUiState.Error(libsResult.error.message)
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
        _categories.value = buildCategories()

        // 仅可见分类，按偏好顺序——媒体库页展示与拉取。
        val visibleLibraries = reconciled.visibleLibraries

        if (visibleLibraries.isEmpty()) {
            _state.value = LibraryUiState.Empty
            return
        }

        val sections = visibleLibraries.map { lib ->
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
                    _state.value = LibraryUiState.Error(itemsResult.error.message)
                    return
                }
            }
            LibrarySection(library = lib, items = items)
        }

        _state.value = LibraryUiState.Content(
            latestItems = latestItems,
            watchHistoryItems = watchHistoryItems,
            sections = sections,
        )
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

    /** 修改单个分类的勾选状态，持久化后重载媒体库分区（用缓存策略，仅按新偏好过滤/排序）。 */
    fun setCategoryVisible(libraryId: LibraryId, visible: Boolean) {
        val updatedEntries = cachedPreference.entries.map { entry ->
            if (entry.libraryId == libraryId) entry.copy(visible = visible) else entry
        }
        persistAndReload(LibraryCategoryPreference(updatedEntries), reorderLibraries = false)
    }

    /** 按新顺序重排分类偏好，持久化后重载媒体库分区。 */
    fun reorderCategories(orderedIds: List<LibraryId>) {
        val entriesById = cachedPreference.entries.associateBy { it.libraryId }
        val reordered = orderedIds.mapNotNull { entriesById[it] }
        // 保底：把未在 orderedIds 中出现的条目按原顺序追加到末尾，避免顺序上报不全时丢条目。
        val missing = cachedPreference.entries.filter { it.libraryId !in orderedIds }
        persistAndReload(LibraryCategoryPreference(reordered + missing), reorderLibraries = true)
    }

    /**
     * 更新偏好并即时刷新分类管理弹窗数据源，随后异步持久化 + 重载媒体库分区。
     *
     * @param reorderLibraries 是否同时按新偏好顺序重排缓存的分类列表（拖拽排序时为 true；
     *   仅勾选变化时为 false，保持列表顺序不动，让复选框就地更新）。
     */
    private fun persistAndReload(preference: LibraryCategoryPreference, reorderLibraries: Boolean) {
        cachedPreference = preference
        if (reorderLibraries) {
            val orderIndex = preference.entries.withIndex().associate { (index, entry) -> entry.libraryId to index }
            cachedLibraries = cachedLibraries.sortedBy { orderIndex[it.id] ?: Int.MAX_VALUE }
        }
        // 即时反映到弹窗 UI（勾选 / 顺序），不等异步分区重载。
        _categories.value = buildCategories()
        scope.launch {
            categoryPreferenceRepo.set(serverId, preference)
            load(CachePolicy.Default)
        }
    }
}

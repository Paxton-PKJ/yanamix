package me.paxton.yanamix.feature.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

/**
 * 分类管理弹窗编辑状态机（ADR-0035）。
 *
 * 负责维护分类管理弹窗的可观察列表、打开/关闭净变化快照、即时勾选与重排，
 * 以及退出弹窗时仅在有净变化时触发偏好持久化与本地页面重组。
 */
internal class LibraryCategoryEditor(
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
) {
    // 分类管理弹窗数据源（全部分类含未勾选，按偏好顺序）。设为可观察 StateFlow，让弹窗的
    // 勾选 / 排序改动即时反映到弹窗自身 UI，而无需触发页面重组或网络请求（ADR-0035：延迟到退出弹窗才应用）。
    private val _categories = MutableStateFlow<List<LibraryCategoryUi>>(emptyList())
    val categories: StateFlow<List<LibraryCategoryUi>> = _categories.asStateFlow()

    // 最近一次加载得到的对齐分类列表与偏好，供分类管理弹窗的勾选/排序即时更新。
    var cachedLibraries: List<LibrarySummary> = emptyList()
        private set
    var cachedPreference: LibraryCategoryPreference = LibraryCategoryPreference.Empty
        private set

    // 分类管理弹窗打开时的偏好快照（ADR-0035）：用于退出弹窗时判断是否有净变化。
    // 非空表示弹窗处于打开态；退出时与 cachedPreference 比较，有变化才持久化 + 本地重组，无变化则完全跳过。
    private var preEditPreference: LibraryCategoryPreference? = null

    fun syncLoaded(
        libraries: List<LibrarySummary>,
        preference: LibraryCategoryPreference,
    ) {
        cachedLibraries = libraries
        cachedPreference = preference
        _categories.value = buildCategories()
    }

    /** 分类管理弹窗打开：记录偏好快照，用于退出时判断净变化（ADR-0035）。 */
    fun onSheetOpen() {
        preEditPreference = cachedPreference
    }

    /**
     * 分类管理弹窗退出（ADR-0035）：与打开时快照比较，有净变化才持久化偏好 + 本地重组页面（一次）；
     * 无变化则完全跳过（不持久化、不重组、不动画）。
     */
    fun onSheetDismiss(onApplyLocalRebuild: () -> Unit) {
        val snapshot = preEditPreference
        preEditPreference = null
        // 无快照（未记录到打开）或偏好未变：跳过。data class 结构相等，条目顺序变化亦视为变化。
        if (snapshot == null || snapshot == cachedPreference) return
        val applied = cachedPreference
        scope.launch {
            categoryPreferenceRepo.set(serverId, applied)
        }
        onApplyLocalRebuild()
    }

    /**
     * 修改单个分类的勾选状态（ADR-0035）：仅更新偏好与弹窗数据源，即时反映到弹窗复选框；
     * 不持久化、不重组页面——延迟到退出弹窗（[onSheetDismiss]）一次性应用。
     */
    fun setVisible(libraryId: LibraryId, visible: Boolean) {
        val updatedEntries = cachedPreference.entries.map { entry ->
            if (entry.libraryId == libraryId) entry.copy(visible = visible) else entry
        }
        cachedPreference = LibraryCategoryPreference(updatedEntries)
        // 仅勾选变化：保持弹窗列表顺序不动，复选框就地更新。
        _categories.value = buildCategories()
    }

    /**
     * 按新顺序重排分类偏好（ADR-0035）：仅更新偏好、弹窗列表顺序与数据源；
     * 不持久化、不重组页面——延迟到退出弹窗（[onSheetDismiss]）一次性应用。
     */
    fun reorder(orderedIds: List<LibraryId>) {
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

    fun clear() {
        cachedLibraries = emptyList()
        cachedPreference = LibraryCategoryPreference.Empty
        preEditPreference = null
        _categories.value = emptyList()
    }

    private fun buildCategories(): List<LibraryCategoryUi> {
        val visibleIds = cachedPreference.entries
            .filter { it.visible }
            .mapTo(mutableSetOf()) { it.libraryId }
        return cachedLibraries.map { lib ->
            LibraryCategoryUi(library = lib, visible = lib.id in visibleIds)
        }
    }
}

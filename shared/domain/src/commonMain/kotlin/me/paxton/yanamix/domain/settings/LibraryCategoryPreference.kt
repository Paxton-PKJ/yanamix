package me.paxton.yanamix.domain.settings

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.media.LibrarySummary

/**
 * 单个媒体库分类的显隐状态。
 *
 * @property libraryId 分类（Emby 媒体库视图）标识。
 * @property visible 是否在媒体库页与搜索页展示。
 */
data class LibraryCategoryVisibility(
    val libraryId: LibraryId,
    val visible: Boolean,
)

/**
 * 单个服务器的媒体库分类显隐 + 排序偏好。
 *
 * 语义（见 ADR-0034）：
 * - [entries] 是一个**有序列表**，列表顺序即媒体库页分类的展示顺序。
 * - 每个条目携带 [LibraryCategoryVisibility.visible]，仅勾选（可见）的分类会在媒体库页与搜索页展示。
 * - 该结构只记录「用户显式调整过的偏好」；与真实分类列表的对齐由 [reconcile] 完成。
 *
 * 本类型是纯领域模型，不带任何序列化注解；持久化（JSON 编解码）由 data 层负责。
 */
data class LibraryCategoryPreference(
    val entries: List<LibraryCategoryVisibility> = emptyList(),
) {
    /** 指定分类是否可见；偏好中不存在该分类时按 [defaultVisible] 处理（reconcile 后不会出现该情况）。 */
    fun isVisible(libraryId: LibraryId, defaultVisible: Boolean = true): Boolean =
        entries.firstOrNull { it.libraryId == libraryId }?.visible ?: defaultVisible

    companion object {
        val Empty: LibraryCategoryPreference = LibraryCategoryPreference()
    }
}

/**
 * 把存储的偏好与「服务器当前真实分类列表」对齐，得到一个可直接驱动 UI 的对齐结果。
 *
 * 合并规则（ADR-0034，确认的产品决策）：
 * 1. 保留偏好中仍然存在于 [libraries] 的分类，沿用其原有顺序与勾选状态。
 * 2. [libraries] 中出现、但偏好里没有的**新分类**，默认勾选（可见），追加到列表末尾。
 * 3. 偏好中存在、但 [libraries] 已不包含的**失效分类**被忽略（从结果中剔除）。
 *
 * @return 对齐后的偏好；调用方可用 [ReconciledLibraryCategoryPreference.changed] 判断是否需要回写清理存储。
 */
fun LibraryCategoryPreference.reconcile(
    libraries: List<LibrarySummary>,
): ReconciledLibraryCategoryPreference {
    val librariesById = libraries.associateBy { it.id }

    // 规则 1：保留偏好中仍然有效的分类，按偏好顺序。
    val keptEntries = entries.filter { it.libraryId in librariesById }
    val keptIds = keptEntries.mapTo(mutableSetOf()) { it.libraryId }

    // 规则 2：真实分类里的新分类，默认可见，按其在 libraries 中的原始顺序追加到末尾。
    // 这同时覆盖「添加新服务器后的首次默认排序」：尚未存任何偏好时 entries 为空，
    // 全部分类都走 appendedEntries 分支，落点顺序即服务器在 libraries 中给出的原始顺序。
    val appendedEntries = libraries
        .filter { it.id !in keptIds }
        .map { LibraryCategoryVisibility(libraryId = it.id, visible = true) }

    val reconciledEntries = keptEntries + appendedEntries

    // 规则 3 的副作用检测：偏好里存在但已失效的分类数量 > 0，或有新分类被追加，
    // 则对齐结果与原偏好不同，调用方需要回写清理后的偏好。
    val hadStaleEntries = entries.size != keptEntries.size
    val hasNewEntries = appendedEntries.isNotEmpty()

    val orderedLibraries = reconciledEntries.mapNotNull { entry -> librariesById[entry.libraryId] }

    return ReconciledLibraryCategoryPreference(
        preference = LibraryCategoryPreference(reconciledEntries),
        orderedLibraries = orderedLibraries,
        changed = hadStaleEntries || hasNewEntries,
    )
}

/**
 * [LibraryCategoryPreference.reconcile] 的结果。
 *
 * @property preference 对齐后的偏好（已剔除失效分类、追加新分类）。
 * @property orderedLibraries 按偏好顺序排列的真实分类列表（含未勾选项，供分类管理弹窗展示全部）。
 * @property changed 对齐结果是否与原偏好不同——为 true 时调用方应把 [preference] 回写存储以清理失效条目 / 落地新分类。
 */
data class ReconciledLibraryCategoryPreference(
    val preference: LibraryCategoryPreference,
    val orderedLibraries: List<LibrarySummary>,
    val changed: Boolean,
) {
    /** 仅可见分类，按偏好顺序——媒体库页 / 搜索页展示用。 */
    val visibleLibraries: List<LibrarySummary>
        get() {
            val visibleIds = preference.entries.filter { it.visible }.mapTo(mutableSetOf()) { it.libraryId }
            return orderedLibraries.filter { it.id in visibleIds }
        }
}

package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId

/**
 * 搜索建议条目（未输入关键词时的推荐文案）。
 *
 * [libraryId] / [mediaId] 供上层按「可见分类」偏好过滤（ADR-0034）：
 * - libraryId 若为顶层库 id，可直接判定显隐；
 * - 若为子文件夹或缺失，feature 层可按 mediaId 走 [me.paxton.yanamix.domain.repository.MediaRepository.resolveItemLibraryId] 解析顶层库。
 * UI 展示仅用 [text]。
 */
data class SearchSuggestion(
    val text: String,
    val mediaId: MediaId? = null,
    val libraryId: LibraryId? = null,
)

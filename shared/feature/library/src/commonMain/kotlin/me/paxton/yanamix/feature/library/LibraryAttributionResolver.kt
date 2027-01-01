package me.paxton.yanamix.feature.library

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.isSuperseded
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.repository.MediaRepository

internal sealed interface LibraryAttributionResolution {
    data object Superseded : LibraryAttributionResolution
    data class Resolved(val entries: Map<MediaId, LibraryId>) : LibraryAttributionResolution
}

/**
 * 条目顶层库归属解析与缓存（ADR-0035）。
 *
 * 在 load / watchHistory 更新时对「自身 libraryId 不指向已知顶层库」的条目（剧集按 seriesId、
 * parentId 缺失/指向子文件夹的电影按自身 id）批量解析一次并缓存，使按可见性过滤继续观看与推荐时
 * 可同步判定。未解析者不入表 -> 过滤时保留（不误伤）。
 */
internal class LibraryAttributionResolver(
    private val mediaRepo: MediaRepository,
    private val serverId: ServerId,
) {
    private val itemLibraryById: MutableMap<MediaId, LibraryId> = mutableMapOf()

    // 本服务器全部顶层库 id（含隐藏）。用于判断某条目自身的 libraryId 是否可信：
    // 若在此集合内则直接采信（平库，零请求）；否则（null 或指向非顶层库节点）走祖先链归属解析。
    var knownLibraryIds: Set<LibraryId> = emptySet()

    val attributionMap: Map<MediaId, LibraryId>
        get() = itemLibraryById

    fun commitResolved(entries: Map<MediaId, LibraryId>) {
        itemLibraryById.putAll(entries)
    }

    fun isItemVisible(item: MediaItem, visibleIds: Set<LibraryId>): Boolean =
        isItemVisibleFor(item, visibleIds, knownLibraryIds, itemLibraryById)

    /**
     * 解析继续观看 / 推荐中「自身 libraryId 不指向已知顶层库」的条目归属（ADR-0035）。
     * 逐个去重解析：命中本地归属缓存则零请求；未命中走数据源祖先链兜底。
     * - 剧集按 seriesId 解析，归属映射键为 seriesId。
     * - 其他条目自身 libraryId 已在 [topLevelLibraryIds] 中者跳过（平库可信）；否则按自身 id 解析，键为自身 id。
     * 解析失败或无归属者不入表 -> 过滤时保留该条目（不误伤）。
     */
    suspend fun resolve(
        items: List<MediaItem>,
        topLevelLibraryIds: Set<LibraryId> = knownLibraryIds,
    ): LibraryAttributionResolution {
        val idsToResolve = linkedSetOf<MediaId>()
        for (item in items) {
            val key = when (item.type) {
                MediaType.Episode -> item.seriesRef?.mediaId ?: continue
                else -> {
                    val own = item.libraryId
                    if (own != null && own in topLevelLibraryIds) continue
                    item.ref.mediaId
                }
            }
            if (itemLibraryById.containsKey(key)) continue
            idsToResolve += key
        }
        if (idsToResolve.isEmpty()) return LibraryAttributionResolution.Resolved(emptyMap())
        val batchResult = when (val result = mediaRepo.resolveItemLibraryIds(serverId, idsToResolve)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return if (result.error.isSuperseded) {
                LibraryAttributionResolution.Superseded
            } else {
                LibraryAttributionResolution.Resolved(emptyMap()) // 解析失败不入表 -> 保留该条目
            }
        }
        val resolved = mutableMapOf<MediaId, LibraryId>()
        for ((key, entry) in batchResult) {
            when (entry) {
                is DomainResult.Success -> entry.value?.let { resolved[key] = it }
                is DomainResult.Failure -> if (entry.error.isSuperseded) {
                    return LibraryAttributionResolution.Superseded
                }
            }
        }
        return LibraryAttributionResolution.Resolved(resolved)
    }

    fun clear() {
        itemLibraryById.clear()
        knownLibraryIds = emptySet()
    }
}

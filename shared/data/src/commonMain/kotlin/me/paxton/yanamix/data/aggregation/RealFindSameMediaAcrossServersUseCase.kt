package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository

/**
 * [FindSameMediaAcrossServersUseCase] 的实现（ADR-0042）。
 *
 * 判同两级策略，逐服务器独立执行、并发扇出：
 * 1. **强键**：源条目 [MediaDetail.externalIds] 非空时，用其经
 *    [MediaRepository.findByExternalIds] 在目标服务器精确命中（Emby → `AnyProviderIdEquals`，OR 语义）。
 * 2. **弱键**：源条目无外部 id、或目标服务器不支持强键查询、或强键无命中时，回退到「按标题搜索 +
 *    归一化标题 / 类型 / 年份判等」。
 *
 * 弱键判等规则（记入 ADR-0042，避免无依据的模糊打分阈值）：候选与源必须**同时**满足
 * - 类型相同（[MediaItem.type] == [MediaDetail.type]）；
 * - 归一化标题相等（[normalizeTitle]：小写 + 去首尾空白 + 合并内部连续空白，不做激进标点剥离以免误判）；
 * - 年份兼容（[yearsCompatible]：两侧都有制作年份时须相等；任一缺失则不以年份排除，仅凭标题 + 类型）。
 * 该规则为**确定性判等**而非带魔法阈值的评分，符合 AGENTS.md「禁止无依据的硬编码阈值」。
 *
 * 当前服务器（[MediaRef.serverId] == currentRef.serverId）不发查询：它定义上就是同一部，直接以
 * [MatchConfidence.Strong] + [MediaMatch.isCurrentServer] = true 产出，保证结果永不为空（Q11）。
 *
 * 单台目标服务器查询失败（网络/鉴权/状态码）时该服务器**无命中**（返回 null），不牵连其他服务器、
 * 也不把失败伪造成命中。详情页「同一部」卡片区按 ADR-0042 设计不为单服务器错误单独设 UI 通道
 * （对比列表型三处用 ServerPartitioned 显式承载分区错误）；此处为最佳努力的交叉引用，失败即少一张卡。
 */
class RealFindSameMediaAcrossServersUseCase(
    private val mediaRepository: MediaRepository,
    private val serverRepository: ServerRepository,
) : FindSameMediaAcrossServersUseCase {

    override suspend fun findSameMedia(currentRef: MediaRef): DomainResult<List<MediaMatch>> {
        val detail = when (val result = mediaRepository.details(currentRef)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val servers = when (val result = serverRepository.servers()) {
            is DomainResult.Success -> result.value.filter { it.participatesInAggregation }
            is DomainResult.Failure -> return result
        }
        val matches = coroutineScope {
            servers.map { server ->
                async {
                    if (server.id == currentRef.serverId) {
                        MediaMatch(
                            ref = detail.ref,
                            server = server,
                            item = detail.toMediaItem(),
                            confidence = MatchConfidence.Strong,
                            isCurrentServer = true,
                        )
                    } else {
                        matchOnServer(server, detail)
                    }
                }
            }.awaitAll()
        }.filterNotNull()
        return DomainResult.Success(matches)
    }

    /** 在单台非当前服务器上判同：先强键、后弱键；查不到（含查询失败）返回 null。 */
    private suspend fun matchOnServer(server: ServerProfile, detail: MediaDetail): MediaMatch? {
        strongMatch(server, detail)?.let { return it }
        return weakMatch(server, detail)
    }

    /**
     * 强键：用源条目全部外部 id 在目标服务器精确查找。无外部 id 直接跳过（返回 null 交由弱键）。
     * 查询 Unsupported / 失败 / 空结果一律降级为 null（由弱键兜底），不吞错到成功命中。
     */
    private suspend fun strongMatch(server: ServerProfile, detail: MediaDetail): MediaMatch? {
        if (detail.externalIds.isEmpty()) return null
        val hits = when (
            val result = mediaRepository.findByExternalIds(
                serverId = server.id,
                externalIds = detail.externalIds,
                mediaTypes = setOf(detail.type),
            )
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return null
        }
        // 记忆：Emby IncludeItemTypes 运行时不可靠，须客户端按类型收敛（见 emby-includeitemtypes-unreliable）。
        val hit = hits.firstOrNull { it.type == detail.type } ?: return null
        return MediaMatch(
            ref = hit.ref,
            server = server,
            item = hit,
            confidence = MatchConfidence.Strong,
            isCurrentServer = false,
        )
    }

    /**
     * 弱键：按源标题在目标服务器搜索，客户端按「类型 + 归一化标题 + 年份兼容」确定性判等取首个命中。
     * 搜索失败返回 null（该服务器无命中），不伪造成功。
     */
    private suspend fun weakMatch(server: ServerProfile, detail: MediaDetail): MediaMatch? {
        val results = when (
            val result = mediaRepository.search(
                me.paxton.yanamix.domain.media.SearchQuery(
                    serverId = server.id,
                    keyword = detail.title,
                    mediaTypes = setOf(detail.type),
                ),
            )
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return null
        }
        val target = normalizeTitle(detail.title)
        val hit = results.firstOrNull { candidate ->
            candidate.type == detail.type &&
                normalizeTitle(candidate.title) == target &&
                yearsCompatible(detail.productionYear, candidate.productionYear)
        } ?: return null
        return MediaMatch(
            ref = hit.ref,
            server = server,
            item = hit,
            confidence = MatchConfidence.Weak,
            isCurrentServer = false,
        )
    }

    /** 当前服务器命中所用条目：由源 [MediaDetail] 平映为 [MediaItem]，不再回查一次网络。 */
    private fun MediaDetail.toMediaItem(): MediaItem = MediaItem(
        ref = ref,
        title = title,
        type = type,
        libraryId = libraryId,
        overview = overview,
        runtime = runtime,
        productionYear = productionYear,
        images = images,
        watchedState = watchedState,
        contentRating = contentRating,
        genres = genres,
        isFavorite = isFavorite,
        productionEndYear = productionEndYear,
        communityRating = communityRating,
    )

    private companion object {
        /** 归一化标题：小写 + 去首尾空白 + 合并内部连续空白为单个空格。刻意不剥离标点，避免过度归一导致误判。 */
        fun normalizeTitle(title: String): String =
            title.trim().lowercase().replace(WHITESPACE, " ")

        /** 年份兼容：两侧都有年份则须相等；任一缺失则不以年份排除。 */
        fun yearsCompatible(source: Int?, candidate: Int?): Boolean =
            source == null || candidate == null || source == candidate

        val WHITESPACE = Regex("\\s+")
    }
}

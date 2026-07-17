package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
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
 * 当前服务器（[MediaRef.serverId] == currentDetail.ref.serverId）不发查询：它定义上就是同一部，直接以
 * [MatchConfidence.Strong] + [MediaMatch.isCurrentServer] = true 产出，保证结果永不为空（Q11）。
 *
 * 单台目标服务器查询失败时返回 Degraded 分区；明确查不到则返回 Success + empty。详情页因此能始终保留
 * 对应服务器卡片，分别自动退避、手动重试或稳定后置未匹配卡，而不会让某台服务器阻塞整条 rail。
 */
class RealFindSameMediaAcrossServersUseCase(
    private val mediaRepository: MediaRepository,
    private val serverRepository: ServerRepository,
) : FindSameMediaAcrossServersUseCase {

    override fun findSameMedia(
        currentDetail: MediaDetail,
    ): Flow<DomainResult<ServerPartitionUpdate<MediaMatch>>> = flow {
        when (val result = serverRepository.servers()) {
            is DomainResult.Success -> {
                val servers = result.value.filter { server ->
                    server.participatesInAggregation || server.id == currentDetail.ref.serverId
                }
                findSameMediaUpdates(currentDetail, servers).collect { update ->
                    emit(DomainResult.Success(update))
                }
            }
            is DomainResult.Failure -> emit(DomainResult.Failure(result.error))
        }
    }

    override suspend fun findSameMediaPartition(
        currentDetail: MediaDetail,
        server: ServerProfile,
    ): ServerPartition<MediaMatch> {
        if (server.id == currentDetail.ref.serverId) return currentPartition(server, currentDetail)
        return when (val result = matchOnServer(server, currentDetail)) {
            is DomainResult.Success -> ServerPartition(
                server = server,
                items = listOfNotNull(result.value),
                status = PartitionStatus.Success,
            )
            is DomainResult.Failure -> ServerPartition(
                server = server,
                items = emptyList(),
                status = PartitionStatus.Degraded(result.error),
            )
        }
    }

    private fun findSameMediaUpdates(
        currentDetail: MediaDetail,
        servers: List<ServerProfile>,
    ): Flow<ServerPartitionUpdate<MediaMatch>> = channelFlow {
        send(
            ServerPartitionUpdate.Initialized(
                ServerPartitioned(
                    servers.map { server ->
                        if (server.id == currentDetail.ref.serverId) {
                            currentPartition(server, currentDetail)
                        } else {
                            ServerPartition(
                                server = server,
                                items = emptyList(),
                                status = PartitionStatus.Loading,
                            )
                        }
                    },
                ),
            ),
        )
        servers.filterNot { it.id == currentDetail.ref.serverId }.forEach { server ->
            launch {
                send(ServerPartitionUpdate.Updated(findSameMediaPartition(currentDetail, server)))
            }
        }
    }

    private fun currentPartition(
        server: ServerProfile,
        detail: MediaDetail,
    ): ServerPartition<MediaMatch> = ServerPartition(
        server = server,
        items = listOf(
            MediaMatch(
                ref = detail.ref,
                server = server,
                item = detail.toMediaItem(),
                confidence = MatchConfidence.Strong,
                isCurrentServer = true,
            ),
        ),
        status = PartitionStatus.Success,
    )

    /** 在单台非当前服务器上判同：先强键、后弱键；查不到返回 Success(null)，失败保留 Failure。 */
    private suspend fun matchOnServer(
        server: ServerProfile,
        detail: MediaDetail,
    ): DomainResult<MediaMatch?> {
        if (detail.externalIds.isNotEmpty()) {
            when (
                val strong = mediaRepository.findByExternalIds(
                    serverId = server.id,
                    externalIds = detail.externalIds,
                    mediaTypes = setOf(detail.type),
                )
            ) {
                is DomainResult.Success -> strong.value.firstOrNull { it.type == detail.type }
                    ?.let { return DomainResult.Success(it.toMatch(server, MatchConfidence.Strong)) }
                is DomainResult.Failure -> when (strong.error) {
                    is me.paxton.yanamix.domain.error.DomainError.NotFound,
                    is me.paxton.yanamix.domain.error.DomainError.Unsupported,
                    -> Unit
                    else -> return DomainResult.Failure(strong.error)
                }
            }
        }
        return weakMatch(server, detail)
    }

    /**
     * 强键：用源条目全部外部 id 在目标服务器精确查找。无外部 id 直接跳过（返回 null 交由弱键）。
     * 强键 Unsupported / NotFound / 空结果回退弱键；其它失败保留错误，不伪装为未找到。
     */
    private suspend fun weakMatch(
        server: ServerProfile,
        detail: MediaDetail,
    ): DomainResult<MediaMatch?> {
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
            is DomainResult.Failure -> return result
        }
        val target = normalizeTitle(detail.title)
        val hit = results.firstOrNull { candidate ->
            candidate.type == detail.type &&
                normalizeTitle(candidate.title) == target &&
                yearsCompatible(detail.productionYear, candidate.productionYear)
        } ?: return DomainResult.Success(null)
        return DomainResult.Success(hit.toMatch(server, MatchConfidence.Weak))
    }

    private fun MediaItem.toMatch(
        server: ServerProfile,
        confidence: MatchConfidence,
    ): MediaMatch = MediaMatch(
        ref = ref,
        server = server,
        item = this,
        confidence = confidence,
        isCurrentServer = false,
    )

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

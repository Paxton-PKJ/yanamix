package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 详情页「其他服务器上的同一部」判同用例（ADR-0042）。
 *
 * 从当前打开的详情条目发起，向所有「参与聚合」的服务器查找同一部媒体。先返回完整服务器分区骨架，
 * 再按服务器完成顺序渐进更新：
 * - 强键：用源条目的外部 provider id（TMDB / TVDB / IMDb）经各服务器
 *   [me.paxton.yanamix.domain.repository.MediaRepository.findByExternalIds] 精确命中；
 * - 弱键：源条目无 provider id、或某服务器不支持强键查询时，回退到归一化标题 + 制作年份 + 类型匹配。
 *
 * 当前服务器分区一定作为成功命中出现（[MediaMatch.isCurrentServer] = true）；其它服务器分别表达
 * Loading、成功命中、明确未找到（Success + empty）或 Degraded。
 */
interface FindSameMediaAcrossServersUseCase {
    /**
     * @param currentDetail 当前详情及其判同强键；其 ref.serverId 即「当前服务器」。
     * @return 外层 [DomainResult.Failure] 仅在连服务器清单都取不到时返回；单台服务器失败由其
     *         [ServerPartition] 独立承载，不牵连其他服务器，也不伪装成明确未找到。
     */
    fun findSameMedia(currentDetail: MediaDetail): Flow<DomainResult<ServerPartitionUpdate<MediaMatch>>>

    /** 只重新查询一台既有服务器；自动/手动重试不得重新扇出其他服务器。 */
    suspend fun findSameMediaPartition(
        currentDetail: MediaDetail,
        server: ServerProfile,
    ): ServerPartition<MediaMatch>
}

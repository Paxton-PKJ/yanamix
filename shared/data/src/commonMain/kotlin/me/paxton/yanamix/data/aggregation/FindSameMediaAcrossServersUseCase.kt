package me.paxton.yanamix.data.aggregation

import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef

/**
 * 详情页「其他服务器上的同一部」判同用例（ADR-0042）。
 *
 * 从当前打开的详情条目发起，向所有「参与聚合」的服务器查找同一部媒体，返回按服务器聚合的
 * [MediaMatch] 列表：
 * - 强键：用源条目的外部 provider id（TMDB / TVDB / IMDb）经各服务器
 *   [me.paxton.yanamix.domain.repository.MediaRepository.findByExternalIds] 精确命中；
 * - 弱键：源条目无 provider id、或某服务器不支持强键查询时，回退到归一化标题 + 制作年份 + 类型匹配。
 *
 * 当前服务器一定作为一条命中出现（[MediaMatch.isCurrentServer] = true），故结果永不为空（Q11）。
 */
interface FindSameMediaAcrossServersUseCase {
    /**
     * @param currentRef 详情页当前条目的 [MediaRef]，其 serverId 即「当前服务器」。
     * @return 外层 [DomainResult.Failure] 仅在连服务器清单/源条目详情都取不到时返回（无法发起判同）；
     *         成功时返回按服务器聚合的命中列表，单台服务器查找失败在实现内降级为「该服务器无命中」，
     *         不牵连其他服务器、不把失败伪造成成功命中。
     */
    suspend fun findSameMedia(currentRef: MediaRef): DomainResult<List<MediaMatch>>
}

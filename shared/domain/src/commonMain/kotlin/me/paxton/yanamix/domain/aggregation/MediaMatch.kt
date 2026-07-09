package me.paxton.yanamix.domain.aggregation

import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 详情页「其他服务器上的同一部」判同结果中的一条命中（ADR-0042）。
 *
 * 判同从当前打开的详情条目发起：用其 external id（强键）去各参与聚合的服务器精确查找，查不到再按
 * 归一化标题 + 制作年份 + 类型（弱键）回退打分。粒度在剧（series）层。
 *
 * [isCurrentServer] 标明该命中是否为详情页当前所属服务器自身——当前服务器一定作为一条命中出现，
 * 故该卡片区永不为空（ADR-0042 Q11）；当前服务器卡片打标记、点击不再导航。
 */
data class MediaMatch(
    val ref: MediaRef,
    val server: ServerProfile,
    val item: MediaItem,
    val confidence: MatchConfidence,
    val isCurrentServer: Boolean,
)

/**
 * 判同置信度。[Strong] = 外部 provider id 命中（TMDB / TVDB / IMDb，经 Emby `AnyProviderIdEquals`
 * 精确过滤）；[Weak] = 无 provider id，回退到标题 + 年份 + 类型的归一化匹配，UI 标注「可能是」。
 * 弱键判定阈值在实现期标定并记入 ADR-0042，不在此处硬编码无依据的数值。
 */
enum class MatchConfidence {
    Strong,
    Weak,
}

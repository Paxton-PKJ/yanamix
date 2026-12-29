package me.paxton.yanamix.danmaku.source.dandanplaycompatible

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// 与 danmaku-source-dandanplay 的 DTO 结构一致（danmu_api 兼容弹弹play 协议），但各持一份 internal
// 副本——两 provider 演化方向可能不同（官方加签名字段、danmu_api 加 source/mergedChild 等字段）。
// 见 ADR-0032 否决方案 2/3。

@Serializable
internal data class DandanplayCompatibleSearchResponse(
    @SerialName("animes") val animes: List<DandanplayCompatibleAnime> = emptyList(),
    @SerialName("errorCode") override val errorCode: Int = 0,
    @SerialName("errorMessage") override val errorMessage: String = "",
    @SerialName("success") override val success: Boolean? = null,
) : DandanplayCompatibleResponse

@Serializable
internal data class DandanplayCompatibleAnime(
    @SerialName("animeId") val animeId: Int,
    @SerialName("animeTitle") val animeTitle: String,
    @SerialName("type") val type: String = "",
    // danmu_api 的 search/anime 不返回 episodes（只有 episodeCount）；episodes 需调
    // /api/v2/bangumi/{animeId} 单独获取。保留字段默认空以兼容可能返回 episodes 的其他兼容源。
    @SerialName("episodes") val episodes: List<DandanplayCompatibleEpisode> = emptyList(),
)

// /api/v2/bangumi/{animeId} 响应：bangumi wrapper 内含 episodes 列表（带 episodeId）。
@Serializable
internal data class DandanplayCompatibleBangumiResponse(
    @SerialName("bangumi") val bangumi: DandanplayCompatibleBangumi? = null,
    @SerialName("errorCode") override val errorCode: Int = 0,
    @SerialName("errorMessage") override val errorMessage: String = "",
    @SerialName("success") override val success: Boolean? = null,
) : DandanplayCompatibleResponse

@Serializable
internal data class DandanplayCompatibleBangumi(
    @SerialName("animeId") val animeId: Int = 0,
    @SerialName("animeTitle") val animeTitle: String = "",
    @SerialName("episodes") val episodes: List<DandanplayCompatibleEpisode> = emptyList(),
)

@Serializable
internal data class DandanplayCompatibleEpisode(
    @SerialName("episodeId") val episodeId: Int,
    @SerialName("episodeTitle") val episodeTitle: String = "",
    // danmu_api 的 bangumi 端点对每集返回独立 episodeNumber（字符串，如 "1"）。优先用它定位集号，
    // 避免从 episodeTitle（如「剑来2_01」，首数字是季号 2）正则误抽。可空以兼容不返回该字段的源。
    @SerialName("episodeNumber") val episodeNumber: String? = null,
)

@Serializable
internal data class DandanplayCompatibleCommentResponse(
    @SerialName("count") val count: Int = 0,
    @SerialName("comments") val comments: List<DandanplayCompatibleComment> = emptyList(),
    @SerialName("errorCode") override val errorCode: Int = 0,
    @SerialName("errorMessage") override val errorMessage: String = "",
    @SerialName("success") override val success: Boolean? = null,
) : DandanplayCompatibleResponse

@Serializable
internal data class DandanplayCompatibleComment(
    @SerialName("cid") val cid: Long,
    @SerialName("p") val p: String,
    @SerialName("m") val m: String,
)

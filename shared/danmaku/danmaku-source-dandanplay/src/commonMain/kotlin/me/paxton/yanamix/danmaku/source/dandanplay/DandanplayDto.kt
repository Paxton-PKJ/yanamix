package me.paxton.yanamix.danmaku.source.dandanplay

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class DandanplaySearchResponse(
    @SerialName("animes") val animes: List<DandanplayAnime> = emptyList(),
    @SerialName("errorCode") override val errorCode: Int = 0,
    @SerialName("errorMessage") override val errorMessage: String = "",
    @SerialName("success") override val success: Boolean? = null,
) : DandanplayResponse

@Serializable
internal data class DandanplayAnime(
    @SerialName("animeId") val animeId: Int,
    @SerialName("animeTitle") val animeTitle: String,
    @SerialName("type") val type: String = "",
    @SerialName("episodes") val episodes: List<DandanplayEpisode> = emptyList(),
)

@Serializable
internal data class DandanplayEpisode(
    @SerialName("episodeId") val episodeId: Int,
    @SerialName("episodeTitle") val episodeTitle: String = "",
)

@Serializable
internal data class DandanplayCommentResponse(
    @SerialName("count") val count: Int = 0,
    @SerialName("comments") val comments: List<DandanplayComment> = emptyList(),
    @SerialName("errorCode") override val errorCode: Int = 0,
    @SerialName("errorMessage") override val errorMessage: String = "",
    @SerialName("success") override val success: Boolean? = null,
) : DandanplayResponse

@Serializable
internal data class DandanplayComment(
    @SerialName("cid") val cid: Long,
    @SerialName("p") val p: String,
    @SerialName("m") val m: String,
)

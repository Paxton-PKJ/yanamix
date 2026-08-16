package me.paxton.yanamix.datasource.emby.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `GET /Items/{Id}/ThumbnailSet` 响应（Emby SDK 4.9.5.0 的 `RokuMetadata.Api.ThumbnailSetInfo`，
 * tag `BifService`）。
 *
 * 服务端未为该媒体生成预览帧时，实测返回 **200 + `Thumbnails: []` + `AspectRatio: null`**，
 * 不是 404——因此「有没有帧」只能看列表长度，不能靠状态码。
 */
@Serializable
internal data class EmbyThumbnailSetDto(
    @SerialName("AspectRatio") val aspectRatio: Double? = null,
    @SerialName("Thumbnails") val thumbnails: List<EmbyThumbnailDto> = emptyList(),
)

/** 单帧信息（`RokuMetadata.Api.ThumbnailInfo`）。注意官方 DTO 不含帧序号，序号即数组下标。 */
@Serializable
internal data class EmbyThumbnailDto(
    @SerialName("PositionTicks") val positionTicks: Long? = null,
    @SerialName("ImageTag") val imageTag: String? = null,
)

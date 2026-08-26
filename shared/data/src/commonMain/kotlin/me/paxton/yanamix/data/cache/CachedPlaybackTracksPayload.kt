package me.paxton.yanamix.data.cache

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 一次 `PlaybackInfo` 响应里**文件固有**部分的缓存镜像（ADR-0057）。
 *
 * 与 [CachedMediaDetailPayload] 同一范式：镜像 DTO 落在 data 层，`shared/domain` 与
 * `video-player-api` 都不加 `@Serializable`。
 *
 * ## 刻意不存的字段，以及为什么
 *
 * `PlaybackInfo` 的响应把两类东西混在一起，只有第一类可以缓存：
 *
 * | 字段 | 为什么不存 |
 * |---|---|
 * | `PlayerMediaSource.uri`（DirectStreamUrl / TranscodingUrl） | 本次会话的流地址。存下来等于缓存一张过期即废的播放凭据 |
 * | `requiredHttpHeaders` | 同上，随会话签发 |
 * | `PlaySessionId` | 同上 |
 * | `delivery`（Direct / Transcoded） | **不是文件属性**：它是服务器拿本机 DeviceProfile 协商出来的结论。换个设备、换个播放器能力就变 |
 * | `PlayerSubtitleTrack.url`（DeliveryUrl） | 外挂字幕的下发地址，同为会话产物 |
 * | `selectedTracks` | 选轨结论由本地 resolver 依用户偏好 + 播放器能力算出，不该由缓存冒充 |
 *
 * 剩下的才是本 payload 存的东西：容器 / 文件大小 / 路径，以及逐轨的 codec / 分辨率 / 色彩 / 帧率 /
 * 声道 / 采样率等——这些是**文件本身**的属性，与谁在什么设备上播无关，故可以缓存。
 * 它们正好是详情页「选轨胶囊三段」与「媒体信息栏」渲染所需的全部字段。
 *
 * ## 为什么不直接缓存 `PlayerMediaSource`
 *
 * 因为 `PlayerMediaSource.uri` 是**非空**的。要把缓存内容塞回那个类型，就得为 uri 编一个空串——
 * 那会造出一个「看起来能播、实际一播就错」的对象，正是 AGENTS.md 禁止的埋雷式默认值。
 * 故本 payload 还原成 [CachedPlaybackSource]（无 uri），由 UI 侧的展示接口统一消费。
 */
@Serializable
internal data class CachedPlaybackTracksPayload(
    @SerialName("sources") val sources: List<SourcePayload> = emptyList(),
    @SerialName("durationMs") val durationMs: Long? = null,
) {
    companion object {
        /**
         * payload 结构版本。读取时与行里的值比较，**不等即当作未命中**（不是损坏）回源重建。
         * 改结构时递增这里即可，无需 ALTER TABLE、无需迁移业务值。
         */
        const val VERSION: Long = 1L
    }
}

@Serializable
internal data class SourcePayload(
    @SerialName("id") val id: String,
    @SerialName("container") val container: String? = null,
    @SerialName("mimeType") val mimeType: String? = null,
    @SerialName("path") val path: String? = null,
    @SerialName("sizeBytes") val sizeBytes: Long? = null,
    @SerialName("video") val video: List<VideoTrackPayload> = emptyList(),
    @SerialName("audio") val audio: List<AudioTrackPayload> = emptyList(),
    @SerialName("subtitles") val subtitles: List<SubtitleTrackPayload> = emptyList(),
)

@Serializable
internal data class VideoTrackPayload(
    @SerialName("id") val id: String,
    @SerialName("codec") val codec: String? = null,
    @SerialName("language") val language: String? = null,
    @SerialName("width") val width: Int? = null,
    @SerialName("height") val height: Int? = null,
    @SerialName("bitrate") val bitrate: Long? = null,
    @SerialName("videoRange") val videoRange: String? = null,
    @SerialName("profile") val profile: String? = null,
    @SerialName("level") val level: Double? = null,
    @SerialName("bitDepth") val bitDepth: Int? = null,
    @SerialName("aspectRatio") val aspectRatio: String? = null,
    @SerialName("pixelFormat") val pixelFormat: String? = null,
    @SerialName("colorSpace") val colorSpace: String? = null,
    @SerialName("colorTransfer") val colorTransfer: String? = null,
    @SerialName("colorPrimaries") val colorPrimaries: String? = null,
    @SerialName("videoRangeType") val videoRangeType: String? = null,
    @SerialName("frameRate") val frameRate: Double? = null,
    @SerialName("isAvc") val isAvc: Boolean = false,
    @SerialName("isInterlaced") val isInterlaced: Boolean = false,
    @SerialName("refFrames") val refFrames: Int? = null,
    @SerialName("title") val title: String? = null,
    @SerialName("displayName") val displayName: String? = null,
)

@Serializable
internal data class AudioTrackPayload(
    @SerialName("id") val id: String,
    @SerialName("codec") val codec: String? = null,
    @SerialName("language") val language: String? = null,
    @SerialName("displayName") val displayName: String? = null,
    @SerialName("channels") val channels: Int? = null,
    @SerialName("channelLayout") val channelLayout: String? = null,
    @SerialName("sampleRate") val sampleRate: Int? = null,
    @SerialName("bitrate") val bitrate: Long? = null,
    @SerialName("profile") val profile: String? = null,
    @SerialName("level") val level: Double? = null,
    @SerialName("bitDepth") val bitDepth: Int? = null,
    @SerialName("isDefault") val isDefault: Boolean = false,
)

/** 注意无 `url`：那是本次会话的字幕下发地址，不是文件属性（见类级说明的表格）。 */
@Serializable
internal data class SubtitleTrackPayload(
    @SerialName("id") val id: String,
    @SerialName("codec") val codec: String? = null,
    @SerialName("language") val language: String? = null,
    @SerialName("displayName") val displayName: String? = null,
    @SerialName("isForced") val isForced: Boolean = false,
    @SerialName("isExternal") val isExternal: Boolean = false,
    @SerialName("title") val title: String? = null,
    @SerialName("isDefault") val isDefault: Boolean = false,
)

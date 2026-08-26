package me.paxton.yanamix.videoplayer.api

/**
 * 一个**可播**的媒体源：除文件固有属性（见 [MediaSourceInfo]）外，还带本次会话的流地址 [uri]、
 * 鉴权头 [requiredHttpHeaders]，以及服务器按本机 DeviceProfile 协商出的 [delivery]。
 *
 * 实现 [MediaSourceInfo] 使它与缓存还原的 [CachedPlaybackSource] 共用同一套展示渲染（ADR-0057）。
 */
data class PlayerMediaSource(
    override val id: String,
    val uri: String,
    val delivery: PlayerMediaDelivery? = null,
    override val container: String? = null,
    override val mimeType: String? = null,
    override val path: String? = null,
    override val sizeBytes: Long? = null,
    override val tracks: PlayerTracks = PlayerTracks(),
    val requiredHttpHeaders: Map<String, String> = emptyMap(),
    val selectedTracks: SelectedTrackState = SelectedTrackState(sourceId = id),
) : MediaSourceInfo

enum class PlayerMediaDelivery {
    Direct,
    Transcoded,
}

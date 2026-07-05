package me.paxton.yanamix.datasource.emby.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class EmbyPlaybackInfoRequestDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("UserId") val userId: String? = null,
    @SerialName("MaxStreamingBitrate") val maxStreamingBitrate: Long? = null,
    @SerialName("DeviceProfile") val deviceProfile: EmbyDeviceProfileDto? = null,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
    @SerialName("StartTimeTicks") val startTimeTicks: Long? = null,
    @SerialName("AudioStreamIndex") val audioStreamIndex: Int? = null,
    @SerialName("SubtitleStreamIndex") val subtitleStreamIndex: Int? = null,
    @SerialName("EnableDirectPlay") val enableDirectPlay: Boolean? = null,
    @SerialName("EnableDirectStream") val enableDirectStream: Boolean? = null,
    @SerialName("EnableTranscoding") val enableTranscoding: Boolean? = null,
    @SerialName("AlwaysBurnInSubtitleWhenTranscoding") val alwaysBurnInSubtitleWhenTranscoding: Boolean? = null,
    @SerialName("CurrentPlaySessionId") val currentPlaySessionId: String? = null,
)

@Serializable
internal data class EmbyPlaybackInfoResponseDto(
    @SerialName("MediaSources") val mediaSources: List<EmbyMediaSourceInfoDto> = emptyList(),
    @SerialName("PlaySessionId") val playSessionId: String? = null,
    @SerialName("ErrorCode") val errorCode: String? = null,
)

@Serializable
internal data class EmbyMediaSourceInfoDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Path") val path: String? = null,
    @SerialName("Protocol") val protocol: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("SupportsDirectPlay") val supportsDirectPlay: Boolean? = null,
    @SerialName("SupportsDirectStream") val supportsDirectStream: Boolean? = null,
    @SerialName("SupportsTranscoding") val supportsTranscoding: Boolean? = null,
    @SerialName("DirectPlayErrorCode") val directPlayErrorCode: String? = null,
    @SerialName("TranscodingSubProtocol") val transcodingSubProtocol: String? = null,
    @SerialName("TranscodingContainer") val transcodingContainer: String? = null,
    @SerialName("TranscodingReasons") val transcodingReasons: List<String> = emptyList(),
    @SerialName("MediaStreams") val mediaStreams: List<EmbyMediaStreamDto> = emptyList(),
    @SerialName("DirectStreamUrl") val directStreamUrl: String? = null,
    @SerialName("AddApiKeyToDirectStreamUrl") val addApiKeyToDirectStreamUrl: Boolean? = null,
    @SerialName("TranscodingUrl") val transcodingUrl: String? = null,
    @SerialName("RequiredHttpHeaders") val requiredHttpHeaders: Map<String, String> = emptyMap(),
)

@Serializable
internal data class EmbyMediaStreamDto(
    @SerialName("Index") val index: Int? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("Codec") val codec: String? = null,
    @SerialName("Language") val language: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null,
    @SerialName("IsDefault") val isDefault: Boolean? = null,
    @SerialName("IsForced") val isForced: Boolean? = null,
    @SerialName("IsExternal") val isExternal: Boolean? = null,
    @SerialName("DeliveryUrl") val deliveryUrl: String? = null,
    @SerialName("DeliveryMethod") val deliveryMethod: String? = null,
    @SerialName("BitRate") val bitRate: Int? = null,
    @SerialName("Channels") val channels: Int? = null,
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
    @SerialName("VideoRange") val videoRange: String? = null,
    // 以下为 Emby MediaStream 其余可展示元信息：编解码配置 / 级别 / 位深 / 宽高比 / 像素格式 /
    // 色彩空间·传输·原色 / 动态范围类型 / 平均与真实帧率 / 采样率 / 声道布局 / AVC / 隔行扫描 / 参考帧。
    // 缺失时保持 null，不伪造（与既有字段一致），供「媒体信息」栏逐轨展示全部可用元信息。
    @SerialName("Profile") val profile: String? = null,
    @SerialName("Level") val level: Double? = null,
    @SerialName("BitDepth") val bitDepth: Int? = null,
    @SerialName("AspectRatio") val aspectRatio: String? = null,
    @SerialName("PixelFormat") val pixelFormat: String? = null,
    @SerialName("ColorSpace") val colorSpace: String? = null,
    @SerialName("ColorTransfer") val colorTransfer: String? = null,
    @SerialName("ColorPrimaries") val colorPrimaries: String? = null,
    @SerialName("VideoRangeType") val videoRangeType: String? = null,
    @SerialName("AverageFrameRate") val averageFrameRate: Double? = null,
    @SerialName("RealFrameRate") val realFrameRate: Double? = null,
    @SerialName("SampleRate") val sampleRate: Int? = null,
    @SerialName("ChannelLayout") val channelLayout: String? = null,
    @SerialName("IsAVC") val isAvc: Boolean? = null,
    @SerialName("IsInterlaced") val isInterlaced: Boolean? = null,
    @SerialName("RefFrames") val refFrames: Int? = null,
)

@Serializable
internal data class EmbyPlaybackStartInfoDto(
    @SerialName("ItemId") val itemId: String,
    @SerialName("PlaySessionId") val playSessionId: String? = null,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
    @SerialName("PositionTicks") val positionTicks: Long,
)

@Serializable
internal data class EmbyPlaybackProgressInfoDto(
    @SerialName("ItemId") val itemId: String,
    @SerialName("PlaySessionId") val playSessionId: String? = null,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
    @SerialName("PositionTicks") val positionTicks: Long,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("IsPaused") val isPaused: Boolean = false,
)

@Serializable
internal data class EmbyPlaybackStopInfoDto(
    @SerialName("ItemId") val itemId: String,
    @SerialName("PlaySessionId") val playSessionId: String? = null,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
    @SerialName("PositionTicks") val positionTicks: Long,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
)

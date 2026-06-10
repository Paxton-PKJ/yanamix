package me.paxton.yanamix.datasource.emby.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class EmbyDeviceProfileDto(
    @SerialName("DirectPlayProfiles") val directPlayProfiles: List<EmbyDirectPlayProfileDto> = emptyList(),
    @SerialName("TranscodingProfiles") val transcodingProfiles: List<EmbyTranscodingProfileDto> = emptyList(),
    @SerialName("CodecProfiles") val codecProfiles: List<EmbyCodecProfileDto> = emptyList(),
    @SerialName("SubtitleProfiles") val subtitleProfiles: List<EmbySubtitleProfileDto> = emptyList(),
)

@Serializable
internal data class EmbyDirectPlayProfileDto(
    @SerialName("Type") val type: String,
    @SerialName("Container") val container: String? = null,
    @SerialName("VideoCodec") val videoCodec: String? = null,
    @SerialName("AudioCodec") val audioCodec: String? = null,
)

@Serializable
internal data class EmbyTranscodingProfileDto(
    @SerialName("Type") val type: String,
    @SerialName("Container") val container: String,
    @SerialName("Protocol") val protocol: String,
    @SerialName("VideoCodec") val videoCodec: String? = null,
    @SerialName("AudioCodec") val audioCodec: String? = null,
    @SerialName("Context") val context: String? = null,
    @SerialName("TranscodeSeekInfo") val transcodeSeekInfo: String? = null,
)

@Serializable
internal data class EmbyCodecProfileDto(
    @SerialName("Type") val type: String,
    @SerialName("Codec") val codec: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("Conditions") val conditions: List<EmbyProfileConditionDto> = emptyList(),
)

@Serializable
internal data class EmbyProfileConditionDto(
    @SerialName("Condition") val condition: String,
    @SerialName("Property") val property: String,
    @SerialName("Value") val value: String,
    @SerialName("IsRequired") val isRequired: Boolean = false,
)

@Serializable
internal data class EmbySubtitleProfileDto(
    @SerialName("Format") val format: String,
    @SerialName("Method") val method: String,
)

package me.paxton.yanamix.datasource.emby.mapper

import me.paxton.yanamix.datasource.api.DatasourceAudioCodec
import me.paxton.yanamix.datasource.api.DatasourceMediaContainer
import me.paxton.yanamix.datasource.api.DatasourcePlaybackProfile
import me.paxton.yanamix.datasource.api.DatasourceStreamingProtocol
import me.paxton.yanamix.datasource.api.DatasourceSubtitleDelivery
import me.paxton.yanamix.datasource.api.DatasourceSubtitleFormat
import me.paxton.yanamix.datasource.api.DatasourceVideoDecoder
import me.paxton.yanamix.datasource.emby.dto.EmbyCodecProfileDto
import me.paxton.yanamix.datasource.emby.dto.EmbyDeviceProfileDto
import me.paxton.yanamix.datasource.emby.dto.EmbyDirectPlayProfileDto
import me.paxton.yanamix.datasource.emby.dto.EmbyProfileConditionDto
import me.paxton.yanamix.datasource.emby.dto.EmbySubtitleProfileDto
import me.paxton.yanamix.datasource.emby.dto.EmbyTranscodingProfileDto

internal fun DatasourcePlaybackProfile.toEmbyDeviceProfile(): EmbyDeviceProfileDto = EmbyDeviceProfileDto(
    directPlayProfiles = toEmbyDirectPlayProfiles(),
    transcodingProfiles = toEmbyTranscodingProfiles(),
    codecProfiles = toEmbyCodecProfiles(),
    subtitleProfiles = toEmbySubtitleProfiles(),
)

private fun DatasourcePlaybackProfile.toEmbyDirectPlayProfiles(): List<EmbyDirectPlayProfileDto> {
    val containers = containers.toEmbyContainersCsv() ?: return emptyList()
    return listOf(
        EmbyDirectPlayProfileDto(
            type = embyProfileTypeVideo,
            container = containers,
            videoCodec = video.decoders.toEmbyVideoCodecsCsv(),
            audioCodec = audio.decoders.toEmbyAudioCodecsCsv(),
        ),
    )
}

private fun DatasourcePlaybackProfile.toEmbyTranscodingProfiles(): List<EmbyTranscodingProfileDto> {
    if (DatasourceStreamingProtocol.Hls !in network.protocols) return emptyList()
    return listOf(
        EmbyTranscodingProfileDto(
            type = embyProfileTypeVideo,
            container = embyHlsTranscodeContainer,
            protocol = embyHlsProtocol,
            videoCodec = video.decoders.toEmbyVideoCodecsCsv(),
            audioCodec = audio.decoders.toEmbyAudioCodecsCsv(),
            context = embyStreamingContext,
            transcodeSeekInfo = if (controls.supportsSeek) embyAutoTranscodeSeekInfo else null,
        ),
    )
}

private fun DatasourcePlaybackProfile.toEmbyCodecProfiles(): List<EmbyCodecProfileDto> = buildList {
    hevcBitDepthLimit()?.let { maxBitDepth ->
        add(
            EmbyCodecProfileDto(
                type = embyCodecProfileTypeVideo,
                codec = embyHevcCodec,
                conditions = listOf(videoBitDepthAtMost(maxBitDepth)),
            ),
        )
    }

    val otherVideoCodecs = video.decoders
        .filterNot { it == DatasourceVideoDecoder.Hevc8Bit || it == DatasourceVideoDecoder.Hevc10Bit }
        .toSet()
        .toEmbyVideoCodecsCsv()
    if (otherVideoCodecs != null) {
        add(
            EmbyCodecProfileDto(
                type = embyCodecProfileTypeVideo,
                codec = otherVideoCodecs,
            ),
        )
    }

    audio.decoders.toEmbyAudioCodecsCsv()?.let { audioCodecs ->
        add(
            EmbyCodecProfileDto(
                type = embyCodecProfileTypeAudio,
                codec = audioCodecs,
            ),
        )
    }
}

private fun DatasourcePlaybackProfile.hevcBitDepthLimit(): Int? = when {
    DatasourceVideoDecoder.Hevc10Bit in video.decoders -> 10
    DatasourceVideoDecoder.Hevc8Bit in video.decoders -> 8
    else -> null
}

private fun videoBitDepthAtMost(maxBitDepth: Int): EmbyProfileConditionDto = EmbyProfileConditionDto(
    condition = embyConditionLessThanEqual,
    property = embyConditionPropertyVideoBitDepth,
    value = maxBitDepth.toString(),
)

private fun DatasourcePlaybackProfile.toEmbySubtitleProfiles(): List<EmbySubtitleProfileDto> = subtitles.profiles
    .sortedWith(compareBy({ it.format.ordinal }, { it.deliveries.minOfOrNull { delivery -> delivery.ordinal } ?: Int.MAX_VALUE }))
    .flatMap { subtitle ->
        subtitle.deliveries.sortedBy { it.ordinal }.map { delivery ->
            EmbySubtitleProfileDto(
                format = subtitle.format.toEmbySubtitleFormat(),
                method = delivery.toEmbySubtitleDeliveryMethod(),
            )
        }
    }
    .distinctBy { subtitle -> subtitle.format to subtitle.method }

private fun Set<DatasourceMediaContainer>.toEmbyContainersCsv(): String? = sortedBy { it.ordinal }
    .flatMap { it.toEmbyContainers() }
    .distinct()
    .toCsvOrNull()

private fun DatasourceMediaContainer.toEmbyContainers(): List<String> = when (this) {
    DatasourceMediaContainer.Mkv -> listOf("mkv")
    DatasourceMediaContainer.Mka -> listOf("mka")
    DatasourceMediaContainer.Mp4 -> listOf("mp4")
    DatasourceMediaContainer.M4v -> listOf("m4v")
    DatasourceMediaContainer.Mov -> listOf("mov")
    DatasourceMediaContainer.MpegTs -> listOf("ts")
    DatasourceMediaContainer.M2ts -> listOf("m2ts")
    DatasourceMediaContainer.WebM -> listOf("webm")
    DatasourceMediaContainer.Avi -> listOf("avi")
    DatasourceMediaContainer.Flv -> listOf("flv")
    DatasourceMediaContainer.Asf -> listOf("asf")
}

private fun Set<DatasourceVideoDecoder>.toEmbyVideoCodecsCsv(): String? = sortedBy { it.ordinal }
    .map { it.toEmbyVideoCodec() }
    .distinct()
    .toCsvOrNull()

private fun DatasourceVideoDecoder.toEmbyVideoCodec(): String = when (this) {
    DatasourceVideoDecoder.H264 -> "h264"
    DatasourceVideoDecoder.Hevc8Bit,
    DatasourceVideoDecoder.Hevc10Bit -> embyHevcCodec
    DatasourceVideoDecoder.Vp9 -> "vp9"
    DatasourceVideoDecoder.Av1 -> "av1"
    DatasourceVideoDecoder.Mpeg2 -> "mpeg2video"
    DatasourceVideoDecoder.Mpeg4Asp -> "mpeg4"
    DatasourceVideoDecoder.Vc1 -> "vc1"
}

private fun Set<DatasourceAudioCodec>.toEmbyAudioCodecsCsv(): String? = sortedBy { it.ordinal }
    .map { it.toEmbyAudioCodec() }
    .distinct()
    .toCsvOrNull()

private fun DatasourceAudioCodec.toEmbyAudioCodec(): String = when (this) {
    DatasourceAudioCodec.Aac -> "aac"
    DatasourceAudioCodec.Mp3 -> "mp3"
    DatasourceAudioCodec.Ac3 -> "ac3"
    DatasourceAudioCodec.Eac3 -> "eac3"
    DatasourceAudioCodec.Dts -> "dts"
    DatasourceAudioCodec.Flac -> "flac"
    DatasourceAudioCodec.Opus -> "opus"
    DatasourceAudioCodec.Vorbis -> "vorbis"
    DatasourceAudioCodec.Alac -> "alac"
    DatasourceAudioCodec.TrueHd -> "truehd"
}

private fun DatasourceSubtitleFormat.toEmbySubtitleFormat(): String = when (this) {
    DatasourceSubtitleFormat.Srt -> "srt"
    DatasourceSubtitleFormat.WebVtt -> "vtt"
    DatasourceSubtitleFormat.Ass -> "ass"
    DatasourceSubtitleFormat.Ssa -> "ssa"
    DatasourceSubtitleFormat.Pgs -> "pgssub"
    DatasourceSubtitleFormat.VobSub -> "vobsub"
    DatasourceSubtitleFormat.DvdSub -> "dvdsub"
    DatasourceSubtitleFormat.DvbSub -> "dvbsub"
}

private fun DatasourceSubtitleDelivery.toEmbySubtitleDeliveryMethod(): String = when (this) {
    DatasourceSubtitleDelivery.Embedded -> "Embed"
    DatasourceSubtitleDelivery.ExternalUrl -> "External"
    DatasourceSubtitleDelivery.HlsSegment -> "Hls"
    DatasourceSubtitleDelivery.BurnInRequired -> "Encode"
}

private fun List<String>.toCsvOrNull(): String? = takeIf { it.isNotEmpty() }?.joinToString(",")

private const val embyProfileTypeVideo = "Video"
private const val embyCodecProfileTypeVideo = "Video"
private const val embyCodecProfileTypeAudio = "Audio"
private const val embyHevcCodec = "hevc"
private const val embyHlsProtocol = "hls"
private const val embyHlsTranscodeContainer = "ts"
private const val embyStreamingContext = "Streaming"
private const val embyAutoTranscodeSeekInfo = "Auto"
private const val embyConditionLessThanEqual = "LessThanEqual"
private const val embyConditionPropertyVideoBitDepth = "VideoBitDepth"

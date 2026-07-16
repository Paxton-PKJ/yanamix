package me.paxton.yanamix.domain.settings

enum class CrossServerRecommendationMode {
    Basic,
    Detailed,
}

enum class CrossServerRecommendationPreset {
    VideoQuality,
    DirectPlayback,
    AudioQuality,
}

enum class CrossServerComparisonCriterion {
    Delivery,
    Resolution,
    Hdr,
    FrameRate,
    VideoBitrate,
    AudioCodec,
    AudioChannels,
    AudioBitrate,
}

enum class CrossServerHdrType {
    DolbyVision,
    Hdr10Plus,
    Hdr10,
    Hlg,
    Hdr,
    Sdr,
}

enum class CrossServerAudioCodec {
    TrueHd,
    Flac,
    Alac,
    Pcm,
    Mlp,
    DtsHdMaster,
    EAc3,
    Aac,
    Opus,
    DtsHdHra,
    DtsCore,
    Vorbis,
    Ac3,
    Mp3,
    MpegAudio,
}

data class CrossServerRecommendationPreferences(
    val automaticServerRecommendationEnabled: Boolean = true,
    val mode: CrossServerRecommendationMode = CrossServerRecommendationMode.Basic,
    val basicPreset: CrossServerRecommendationPreset = CrossServerRecommendationPreset.VideoQuality,
    val detailedOrder: List<CrossServerComparisonCriterion>? = null,
    val hdrOrder: List<CrossServerHdrType>? = null,
    val audioCodecOrder: List<CrossServerAudioCodec>? = null,
) {
    init {
        require(detailedOrder == null || detailedOrder.isCompleteCrossServerComparisonOrder()) {
            "Detailed cross-server comparison order must contain every criterion exactly once."
        }
        require(hdrOrder == null || hdrOrder.isCompleteOrder(CrossServerHdrType.entries)) {
            "Custom HDR order must contain every recognized HDR type exactly once."
        }
        require(audioCodecOrder == null || audioCodecOrder.isCompleteOrder(CrossServerAudioCodec.entries)) {
            "Custom audio codec order must contain every recognized codec exactly once."
        }
    }
}

fun CrossServerRecommendationPreset.comparisonOrder(): List<CrossServerComparisonCriterion> = when (this) {
    CrossServerRecommendationPreset.VideoQuality -> listOf(
        CrossServerComparisonCriterion.Resolution,
        CrossServerComparisonCriterion.Hdr,
        CrossServerComparisonCriterion.FrameRate,
        CrossServerComparisonCriterion.VideoBitrate,
        CrossServerComparisonCriterion.AudioCodec,
        CrossServerComparisonCriterion.AudioChannels,
        CrossServerComparisonCriterion.AudioBitrate,
        CrossServerComparisonCriterion.Delivery,
    )
    CrossServerRecommendationPreset.DirectPlayback -> listOf(
        CrossServerComparisonCriterion.Delivery,
        CrossServerComparisonCriterion.Resolution,
        CrossServerComparisonCriterion.Hdr,
        CrossServerComparisonCriterion.FrameRate,
        CrossServerComparisonCriterion.VideoBitrate,
        CrossServerComparisonCriterion.AudioCodec,
        CrossServerComparisonCriterion.AudioChannels,
        CrossServerComparisonCriterion.AudioBitrate,
    )
    CrossServerRecommendationPreset.AudioQuality -> listOf(
        CrossServerComparisonCriterion.AudioCodec,
        CrossServerComparisonCriterion.AudioChannels,
        CrossServerComparisonCriterion.AudioBitrate,
        CrossServerComparisonCriterion.Resolution,
        CrossServerComparisonCriterion.Hdr,
        CrossServerComparisonCriterion.FrameRate,
        CrossServerComparisonCriterion.VideoBitrate,
        CrossServerComparisonCriterion.Delivery,
    )
}

fun CrossServerRecommendationPreferences.comparisonOrder(): List<CrossServerComparisonCriterion> = when (mode) {
    CrossServerRecommendationMode.Basic -> basicPreset.comparisonOrder()
    CrossServerRecommendationMode.Detailed -> detailedOrder ?: basicPreset.comparisonOrder()
}

fun List<CrossServerComparisonCriterion>.isCompleteCrossServerComparisonOrder(): Boolean =
    size == CrossServerComparisonCriterion.entries.size && toSet() == CrossServerComparisonCriterion.entries.toSet()

private fun <T> List<T>.isCompleteOrder(entries: List<T>): Boolean =
    size == entries.size && toSet() == entries.toSet()

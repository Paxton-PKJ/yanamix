package me.paxton.yanamix.domain.aggregation

import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId

/** Pure display data for comparing the selected episode across matched servers. */
data class CrossServerEpisodeEvaluation(
    val sourceEpisodeRef: MediaRef,
    val candidates: List<CrossServerEpisodeCandidate>,
    val recommendedServerId: ServerId? = null,
    val recommendedEpisodeRef: MediaRef? = null,
    val recommendationReason: EpisodeRecommendationReason? = null,
)

data class CrossServerEpisodeCandidate(
    val match: MediaMatch,
    val episodeRef: MediaRef?,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val availability: CrossServerEpisodeAvailability,
)

sealed interface CrossServerEpisodeAvailability {
    /** The current server is displayed for context but is never evaluated or ranked. */
    data object CurrentServer : CrossServerEpisodeAvailability

    data class Available(val quality: EpisodeQualitySummary) : CrossServerEpisodeAvailability

    data class Unavailable(val reason: CrossServerEpisodeUnavailableReason) : CrossServerEpisodeAvailability
}

sealed interface CrossServerEpisodeUnavailableReason {
    data object MissingEpisode : CrossServerEpisodeUnavailableReason
    data class Authentication(val detail: String) : CrossServerEpisodeUnavailableReason
    data class Network(val detail: String) : CrossServerEpisodeUnavailableReason
    data class Response(val detail: String) : CrossServerEpisodeUnavailableReason
    data class Server(val detail: String) : CrossServerEpisodeUnavailableReason
    data object NoMediaSource : CrossServerEpisodeUnavailableReason
}

data class EpisodeQualitySummary(
    val sourceId: String,
    val delivery: EpisodeMediaDelivery,
    val width: Int? = null,
    val height: Int? = null,
    val videoBitrate: Long? = null,
    val videoCodec: String? = null,
    val frameRate: Double? = null,
    val bitDepth: Int? = null,
    val videoRange: String? = null,
    val videoRangeType: String? = null,
    val container: String? = null,
    val sizeBytes: Long? = null,
    val audioCodec: String? = null,
    val audioChannels: Int? = null,
    val audioChannelLayout: String? = null,
    val audioBitrate: Long? = null,
    val subtitleCount: Int = 0,
)

enum class EpisodeMediaDelivery {
    Direct,
    Transcoded,
    Unknown,
}

enum class EpisodeRecommendationReason {
    OnlyAvailable,
    DirectPlayback,
    HigherResolution,
    HigherBitrate,
    ServerOrder,
}

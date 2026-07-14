package me.paxton.yanamix.feature.details

import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeUnavailableReason
import me.paxton.yanamix.domain.aggregation.EpisodeMediaDelivery
import me.paxton.yanamix.domain.aggregation.EpisodeQualitySummary
import me.paxton.yanamix.domain.aggregation.EpisodeRecommendationReason
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

internal data class CrossServerCardPresentation(
    val serverName: String,
    val episodeLabel: String?,
    val status: String?,
    val qualityLines: List<String>,
    val isCurrentServer: Boolean,
    val isWeakMatch: Boolean,
    val recommendation: String?,
)

internal fun crossServerCardPresentation(
    match: MediaMatch,
    evaluationState: CrossServerEpisodeEvaluationState,
    language: AppDisplayLanguage,
): CrossServerCardPresentation {
    val candidate = (evaluationState as? CrossServerEpisodeEvaluationState.Ready)
        ?.evaluation
        ?.candidates
        ?.firstOrNull { it.match.ref == match.ref }
    val episodeIdentity = when (evaluationState) {
        is CrossServerEpisodeEvaluationState.Checking -> evaluationState.seasonNumber to evaluationState.episodeNumber
        is CrossServerEpisodeEvaluationState.Failed -> evaluationState.seasonNumber to evaluationState.episodeNumber
        is CrossServerEpisodeEvaluationState.Ready -> candidate?.let { it.seasonNumber to it.episodeNumber }
        CrossServerEpisodeEvaluationState.NotApplicable -> null
    }
    val availability = candidate?.availability
    val quality = (availability as? CrossServerEpisodeAvailability.Available)?.quality
    val status = when {
        match.isCurrentServer -> label(language, CardText.Current)
        evaluationState is CrossServerEpisodeEvaluationState.Checking -> label(language, CardText.Checking)
        evaluationState is CrossServerEpisodeEvaluationState.Failed ->
            label(language, CardText.UnavailableWithDetail, evaluationState.message)
        availability is CrossServerEpisodeAvailability.Available -> label(language, CardText.Available)
        availability is CrossServerEpisodeAvailability.Unavailable -> unavailableLabel(language, availability.reason)
        else -> null
    }
    val evaluation = (evaluationState as? CrossServerEpisodeEvaluationState.Ready)?.evaluation
    val recommendation = if (
        !match.isCurrentServer &&
        evaluation?.recommendedServerId == match.server.id &&
        evaluation.recommendedEpisodeRef == candidate?.episodeRef
    ) {
        evaluation.recommendationReason?.let { recommendationLabel(language, it) }
    } else {
        null
    }
    return CrossServerCardPresentation(
        serverName = match.server.name,
        episodeLabel = episodeIdentity?.let { (season, episode) -> episodeLabel(season, episode) },
        status = status,
        qualityLines = quality?.let { qualityLines(it, language) }.orEmpty(),
        isCurrentServer = match.isCurrentServer,
        isWeakMatch = match.confidence == MatchConfidence.Weak,
        recommendation = recommendation,
    )
}

private fun episodeLabel(season: Int?, episode: Int?): String? =
    if (season != null && episode != null) "S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}" else null

private fun qualityLines(quality: EpisodeQualitySummary, language: AppDisplayLanguage): List<String> = buildList {
    add(
        when (quality.delivery) {
            EpisodeMediaDelivery.Direct -> label(language, CardText.Direct)
            EpisodeMediaDelivery.Transcoded -> label(language, CardText.Transcoded)
            EpisodeMediaDelivery.Unknown -> label(language, CardText.UnknownDelivery)
        },
    )
    listOfNotNull(
        if (quality.width != null && quality.height != null) "${quality.width}×${quality.height}" else null,
        quality.videoRangeType?.takeIf { it.isNotBlank() } ?: quality.videoRange?.takeIf { it.isNotBlank() },
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ")?.let(::add)
    listOfNotNull(
        quality.videoCodec?.takeIf { it.isNotBlank() },
        quality.videoBitrate?.let(::formatBitrate),
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ")?.let(::add)
    listOfNotNull(
        quality.audioCodec?.takeIf { it.isNotBlank() },
        quality.audioChannelLayout?.takeIf { it.isNotBlank() }
            ?: quality.audioChannels?.let { label(language, CardText.AudioChannels, it.toString()) },
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ")?.let(::add)
}


private fun unavailableLabel(
    language: AppDisplayLanguage,
    reason: CrossServerEpisodeUnavailableReason,
): String = when (reason) {
    CrossServerEpisodeUnavailableReason.MissingEpisode -> label(language, CardText.MissingEpisode)
    is CrossServerEpisodeUnavailableReason.Authentication -> label(language, CardText.Authentication, reason.detail)
    is CrossServerEpisodeUnavailableReason.Network -> label(language, CardText.Network, reason.detail)
    is CrossServerEpisodeUnavailableReason.Response -> label(language, CardText.Response, reason.detail)
    is CrossServerEpisodeUnavailableReason.Server -> label(language, CardText.Server, reason.detail)
    CrossServerEpisodeUnavailableReason.NoMediaSource -> label(language, CardText.NoMediaSource)
}

private fun recommendationLabel(language: AppDisplayLanguage, reason: EpisodeRecommendationReason): String =
    label(
        language,
        when (reason) {
            EpisodeRecommendationReason.OnlyAvailable -> CardText.RecommendedOnlyAvailable
            EpisodeRecommendationReason.DirectPlayback -> CardText.RecommendedDirect
            EpisodeRecommendationReason.HigherResolution -> CardText.RecommendedResolution
            EpisodeRecommendationReason.HigherBitrate -> CardText.RecommendedBitrate
            EpisodeRecommendationReason.ServerOrder -> CardText.RecommendedServerOrder
        },
    )

private enum class CardText {
    Current, Checking, Available, UnavailableWithDetail, Direct, Transcoded, UnknownDelivery,
    MissingEpisode, Authentication, Network, Response, Server, NoMediaSource, AudioChannels,
    RecommendedOnlyAvailable, RecommendedDirect, RecommendedResolution, RecommendedBitrate, RecommendedServerOrder,
}

private fun label(language: AppDisplayLanguage, key: CardText, detail: String? = null): String =
    when (language) {
        AppDisplayLanguage.SimplifiedChinese -> when (key) {
            CardText.Current -> "当前"
            CardText.Checking -> "正在检测"
            CardText.Available -> "可用"
            CardText.UnavailableWithDetail -> "不可用：$detail"
            CardText.Direct -> "可直放"
            CardText.Transcoded -> "需转码"
            CardText.UnknownDelivery -> "播放方式未知"
            CardText.MissingEpisode -> "暂无对应剧集"
            CardText.Authentication -> "鉴权失败：$detail"
            CardText.Network -> "连接失败：$detail"
            CardText.Response -> "响应错误：$detail"
            CardText.Server -> "媒体解析失败：$detail"
            CardText.NoMediaSource -> "没有可播放媒体源"
            CardText.AudioChannels -> "${detail} 声道"
            CardText.RecommendedOnlyAvailable -> "自动优选 · 唯一可用"
            CardText.RecommendedDirect -> "自动优选 · 可直放"
            CardText.RecommendedResolution -> "自动优选 · 分辨率更高"
            CardText.RecommendedBitrate -> "自动优选 · 码率更高"
            CardText.RecommendedServerOrder -> "自动优选 · 服务器顺序"
        }
        else -> when (key) {
            CardText.Current -> "Current"
            CardText.Checking -> "Checking"
            CardText.Available -> "Available"
            CardText.UnavailableWithDetail -> "Unavailable: $detail"
            CardText.Direct -> "Direct play"
            CardText.Transcoded -> "Transcoded"
            CardText.UnknownDelivery -> "Delivery unknown"
            CardText.MissingEpisode -> "Episode unavailable"
            CardText.Authentication -> "Authentication failed: $detail"
            CardText.Network -> "Connection failed: $detail"
            CardText.Response -> "Response error: $detail"
            CardText.Server -> "Media resolution failed: $detail"
            CardText.NoMediaSource -> "No playable media source"
            CardText.AudioChannels -> "${detail} channels"
            CardText.RecommendedOnlyAvailable -> "Auto pick · only available"
            CardText.RecommendedDirect -> "Auto pick · direct play"
            CardText.RecommendedResolution -> "Auto pick · higher resolution"
            CardText.RecommendedBitrate -> "Auto pick · higher bitrate"
            CardText.RecommendedServerOrder -> "Auto pick · server order"
        }
    }

package me.paxton.yanamix.feature.details

import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeUnavailableReason
import me.paxton.yanamix.domain.aggregation.EpisodeMediaDelivery
import me.paxton.yanamix.domain.aggregation.EpisodeQualitySummary
import me.paxton.yanamix.domain.aggregation.EpisodeRecommendationReason
import me.paxton.yanamix.domain.aggregation.progressiveResolution
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

internal enum class CrossServerCardStatusKind {
    Checking,
    Unavailable,
}

internal enum class CrossServerMediaInfoKind {
    Resolution,
    FrameRate,
    Video,
    Audio,
}

internal data class CrossServerMediaInfoRow(
    val kind: CrossServerMediaInfoKind,
    val label: String,
    val value: String,
)

internal data class CrossServerCardPresentation(
    val serverName: String,
    val episodeLabel: String?,
    val status: String?,
    val statusKind: CrossServerCardStatusKind?,
    val deliveryLabel: String?,
    val mediaInfoRows: List<CrossServerMediaInfoRow>,
    val qualityLines: List<String>,
    val isCurrentServer: Boolean,
    val isWeakMatch: Boolean,
    val isRecommended: Boolean,
    val recommendationDescription: String?,
)

internal fun crossServerPosterUrl(match: MediaMatch): String? =
    match.item.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url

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
    val quality = when (availability) {
        is CrossServerEpisodeAvailability.CurrentServer -> availability.quality
        is CrossServerEpisodeAvailability.Available -> availability.quality
        else -> null
    }
    val statusKind = when {
        match.isCurrentServer -> null
        evaluationState is CrossServerEpisodeEvaluationState.Checking -> CrossServerCardStatusKind.Checking
        evaluationState is CrossServerEpisodeEvaluationState.Failed -> CrossServerCardStatusKind.Unavailable
        availability is CrossServerEpisodeAvailability.Unavailable -> CrossServerCardStatusKind.Unavailable
        else -> null
    }
    val status = when {
        match.isCurrentServer -> label(language, CardText.Current)
        evaluationState is CrossServerEpisodeEvaluationState.Checking -> label(language, CardText.Checking)
        evaluationState is CrossServerEpisodeEvaluationState.Failed ->
            label(language, CardText.UnavailableWithDetail, evaluationState.message)
        availability is CrossServerEpisodeAvailability.Available -> label(language, CardText.Available)
        availability is CrossServerEpisodeAvailability.Unavailable -> unavailableLabel(language, availability.reason)
        else -> null
    }
    val deliveryLabel = quality?.let { deliveryLabel(it.delivery, language) }
    val mediaInfoRows = quality?.let { mediaInfoRows(it, language) }.orEmpty()
    val evaluation = (evaluationState as? CrossServerEpisodeEvaluationState.Ready)?.evaluation
    val isRecommended =
        evaluation?.recommendedServerId == match.server.id &&
        evaluation.recommendedEpisodeRef == candidate?.episodeRef
    val recommendationDescription = if (isRecommended) {
        evaluation.recommendationReason?.let { recommendationLabel(language, it) }
    } else {
        null
    }
    return CrossServerCardPresentation(
        serverName = match.server.name,
        episodeLabel = episodeIdentity?.let { (season, episode) -> episodeLabel(season, episode) },
        status = status,
        statusKind = statusKind,
        deliveryLabel = deliveryLabel,
        mediaInfoRows = mediaInfoRows,
        qualityLines = buildList {
            deliveryLabel?.let { add(it) }
            addAll(mediaInfoRows.map(CrossServerMediaInfoRow::value))
        },
        isCurrentServer = match.isCurrentServer,
        isWeakMatch = match.confidence == MatchConfidence.Weak,
        isRecommended = isRecommended,
        recommendationDescription = recommendationDescription,
    )
}

private fun episodeLabel(season: Int?, episode: Int?): String? =
    if (season != null && episode != null) "S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}" else null

private fun deliveryLabel(delivery: EpisodeMediaDelivery, language: AppDisplayLanguage): String =
    when (delivery) {
        EpisodeMediaDelivery.Direct -> label(language, CardText.Direct)
        EpisodeMediaDelivery.Transcoded -> label(language, CardText.Transcoded)
        EpisodeMediaDelivery.Unknown -> label(language, CardText.UnknownDelivery)
    }

private fun mediaInfoRows(
    quality: EpisodeQualitySummary,
    language: AppDisplayLanguage,
): List<CrossServerMediaInfoRow> = buildList {
    listOfNotNull(
        quality.progressiveResolution()?.let { "${it}p" },
        quality.videoRangeType?.takeIf { it.isNotBlank() } ?: quality.videoRange?.takeIf { it.isNotBlank() },
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ")?.let { value ->
        add(
            CrossServerMediaInfoRow(
                kind = CrossServerMediaInfoKind.Resolution,
                label = label(language, CardText.Resolution),
                value = value,
            ),
        )
    }
    quality.frameRate?.let { frameRate ->
        add(
            CrossServerMediaInfoRow(
                kind = CrossServerMediaInfoKind.FrameRate,
                label = label(language, CardText.FrameRate),
                value = "${formatNumber(frameRate)} fps",
            ),
        )
    }
    listOfNotNull(
        quality.videoCodec?.takeIf { it.isNotBlank() },
        quality.videoBitrate?.let(::formatBitrate),
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ")?.let { value ->
        add(
            CrossServerMediaInfoRow(
                kind = CrossServerMediaInfoKind.Video,
                label = label(language, CardText.Video),
                value = value,
            ),
        )
    }
    listOfNotNull(
        quality.audioCodec?.takeIf { it.isNotBlank() },
        quality.audioChannelLayout?.takeIf { it.isNotBlank() }
            ?: quality.audioChannels?.let { label(language, CardText.AudioChannels, it.toString()) },
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ")?.let { value ->
        add(
            CrossServerMediaInfoRow(
                kind = CrossServerMediaInfoKind.Audio,
                label = label(language, CardText.Audio),
                value = value,
            ),
        )
    }
}


private fun unavailableLabel(
    language: AppDisplayLanguage,
    reason: CrossServerEpisodeUnavailableReason,
): String = when (reason) {
    CrossServerEpisodeUnavailableReason.MissingEpisode -> crossServerMissingEpisodeLabel(language)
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
            EpisodeRecommendationReason.Hdr -> CardText.RecommendedHdr
            EpisodeRecommendationReason.HigherFrameRate -> CardText.RecommendedFrameRate
            EpisodeRecommendationReason.HigherVideoBitrate -> CardText.RecommendedVideoBitrate
            EpisodeRecommendationReason.BetterAudioCodec -> CardText.RecommendedAudioCodec
            EpisodeRecommendationReason.MoreAudioChannels -> CardText.RecommendedAudioChannels
            EpisodeRecommendationReason.HigherAudioBitrate -> CardText.RecommendedAudioBitrate
            EpisodeRecommendationReason.ServerOrder -> CardText.RecommendedServerOrder
        },
    )

private enum class CardText {
    Current, Checking, Available, UnavailableWithDetail, Direct, Transcoded, UnknownDelivery,
    MissingEpisode, Authentication, Network, Response, Server, NoMediaSource, AudioChannels, Resolution, FrameRate, Video, Audio,
    RecommendedOnlyAvailable, RecommendedDirect, RecommendedResolution, RecommendedHdr, RecommendedFrameRate,
    RecommendedVideoBitrate, RecommendedAudioCodec, RecommendedAudioChannels, RecommendedAudioBitrate,
    RecommendedServerOrder,
}

internal fun crossServerMissingEpisodeLabel(language: AppDisplayLanguage): String =
    label(language, CardText.MissingEpisode)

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
            CardText.MissingEpisode -> "缺少该集"
            CardText.Authentication -> "鉴权失败：$detail"
            CardText.Network -> "连接失败：$detail"
            CardText.Response -> "响应错误：$detail"
            CardText.Server -> "媒体解析失败：$detail"
            CardText.NoMediaSource -> "没有可播放媒体源"
            CardText.AudioChannels -> "${detail} 声道"
            CardText.Resolution -> "分辨率"
            CardText.FrameRate -> "帧率"
            CardText.Video -> "编码"
            CardText.Audio -> "音频"
            CardText.RecommendedOnlyAvailable -> "自动优选"
            CardText.RecommendedDirect -> "自动优选 · 可直放"
            CardText.RecommendedResolution -> "自动优选 · 分辨率更高"
            CardText.RecommendedHdr -> "自动优选 · HDR"
            CardText.RecommendedFrameRate -> "自动优选 · 帧率更高"
            CardText.RecommendedVideoBitrate -> "自动优选 · 视频码率更高"
            CardText.RecommendedAudioCodec -> "自动优选 · 音频编码更优"
            CardText.RecommendedAudioChannels -> "自动优选 · 音频声道更多"
            CardText.RecommendedAudioBitrate -> "自动优选 · 音频码率更高"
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
            CardText.MissingEpisode -> "Missing this episode"
            CardText.Authentication -> "Authentication failed: $detail"
            CardText.Network -> "Connection failed: $detail"
            CardText.Response -> "Response error: $detail"
            CardText.Server -> "Media resolution failed: $detail"
            CardText.NoMediaSource -> "No playable media source"
            CardText.AudioChannels -> "${detail} channels"
            CardText.Resolution -> "Resolution"
            CardText.FrameRate -> "Frame rate"
            CardText.Video -> "Video"
            CardText.Audio -> "Audio"
            CardText.RecommendedOnlyAvailable -> "Auto pick"
            CardText.RecommendedDirect -> "Auto pick · direct play"
            CardText.RecommendedResolution -> "Auto pick · higher resolution"
            CardText.RecommendedHdr -> "Auto pick · HDR"
            CardText.RecommendedFrameRate -> "Auto pick · higher frame rate"
            CardText.RecommendedVideoBitrate -> "Auto pick · higher video bitrate"
            CardText.RecommendedAudioCodec -> "Auto pick · better audio codec"
            CardText.RecommendedAudioChannels -> "Auto pick · more audio channels"
            CardText.RecommendedAudioBitrate -> "Auto pick · higher audio bitrate"
            CardText.RecommendedServerOrder -> "Auto pick · server order"
        }
    }

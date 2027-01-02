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
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.ui.strings.AppStrings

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
    val label: UiText,
    val value: UiText,
)

internal data class CrossServerCardPresentation(
    val serverName: String,
    val episodeLabel: String?,
    val status: UiText?,
    val statusKind: CrossServerCardStatusKind?,
    val deliveryLabel: UiText?,
    val mediaInfoRows: List<CrossServerMediaInfoRow>,
    val qualityLines: List<UiText>,
    val isCurrentServer: Boolean,
    val isWeakMatch: Boolean,
    val isRecommended: Boolean,
    val recommendationDescription: UiText?,
)

internal fun crossServerPosterUrl(match: MediaMatch): String? =
    match.item.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url

internal fun crossServerCardPresentation(
    match: MediaMatch,
    evaluationState: CrossServerEpisodeEvaluationState,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): CrossServerCardPresentation {
    val evaluation = evaluationState.evaluationOrNull()
    val candidate = evaluation
        ?.candidates
        ?.firstOrNull { it.match.ref == match.ref }
    val isMatchChecking = evaluationState is CrossServerEpisodeEvaluationState.Checking &&
        candidate == null &&
        (evaluationState.checkingMatchRefs.isEmpty() || match.ref in evaluationState.checkingMatchRefs)
    val episodeIdentity = when (evaluationState) {
        is CrossServerEpisodeEvaluationState.Checking ->
            candidate?.let { it.seasonNumber to it.episodeNumber }
                ?: (evaluationState.seasonNumber to evaluationState.episodeNumber)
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
        isMatchChecking -> CrossServerCardStatusKind.Checking
        evaluationState is CrossServerEpisodeEvaluationState.Failed -> CrossServerCardStatusKind.Unavailable
        availability is CrossServerEpisodeAvailability.Unavailable -> CrossServerCardStatusKind.Unavailable
        else -> null
    }
    val status = when {
        match.isCurrentServer -> UiText.Resource(AppStrings.details_cross_server_current)
        isMatchChecking ->
            UiText.Resource(AppStrings.details_cross_server_checking_server)
        evaluationState is CrossServerEpisodeEvaluationState.Failed ->
            UiText.Resource(
                AppStrings.details_cross_server_unavailable_detail,
                presentDomainError(evaluationState.error, language),
            )
        availability is CrossServerEpisodeAvailability.Available ->
            UiText.Resource(AppStrings.details_cross_server_available)
        availability is CrossServerEpisodeAvailability.Unavailable -> unavailableLabel(availability.reason)
        else -> null
    }
    val deliveryLabel = quality?.let { deliveryLabel(it.delivery) }
    val mediaInfoRows = quality?.let { mediaInfoRows(it) }.orEmpty()
    val isRecommended =
        candidate != null &&
        evaluation.recommendedServerId == match.server.id &&
        evaluation.recommendedEpisodeRef == candidate.episodeRef
    val recommendationDescription = if (isRecommended) {
        evaluation.recommendationReason?.let { recommendationLabel(it) }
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

private fun deliveryLabel(delivery: EpisodeMediaDelivery): UiText =
    when (delivery) {
        EpisodeMediaDelivery.Direct -> UiText.Resource(AppStrings.details_cross_server_direct)
        EpisodeMediaDelivery.Transcoded -> UiText.Resource(AppStrings.details_cross_server_transcoded)
        EpisodeMediaDelivery.Unknown -> UiText.Resource(AppStrings.details_cross_server_unknown_delivery)
    }

private fun mediaInfoRows(
    quality: EpisodeQualitySummary,
): List<CrossServerMediaInfoRow> = buildList {
    listOfNotNull(
        quality.progressiveResolution()?.let { "${it}p" },
        quality.videoRangeType?.takeIf { it.isNotBlank() } ?: quality.videoRange?.takeIf { it.isNotBlank() },
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ")?.let { value ->
        add(
            CrossServerMediaInfoRow(
                kind = CrossServerMediaInfoKind.Resolution,
                label = UiText.Resource(AppStrings.details_media_info_field_resolution),
                value = UiText.Raw(value),
            ),
        )
    }
    quality.frameRate?.let { frameRate ->
        add(
            CrossServerMediaInfoRow(
                kind = CrossServerMediaInfoKind.FrameRate,
                label = UiText.Resource(AppStrings.details_media_info_field_frame_rate),
                value = UiText.Raw("${formatNumber(frameRate)} fps"),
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
                label = UiText.Resource(AppStrings.details_cross_server_video),
                value = UiText.Raw(value),
            ),
        )
    }
    val audioCodec = quality.audioCodec?.takeIf { it.isNotBlank() }
    val audioLayout = quality.audioChannelLayout?.takeIf { it.isNotBlank() }
    val audioChannels = quality.audioChannels
    val audioValue: UiText? = when {
        audioCodec != null && audioLayout != null -> UiText.Raw("$audioCodec · $audioLayout")
        audioCodec != null && audioChannels != null ->
            UiText.Resource(AppStrings.details_cross_server_audio_codec_channels, audioCodec, audioChannels)
        audioCodec != null -> UiText.Raw(audioCodec)
        audioLayout != null -> UiText.Raw(audioLayout)
        audioChannels != null ->
            UiText.Resource(AppStrings.details_cross_server_audio_channels, audioChannels.toString())
        else -> null
    }
    audioValue?.let { value ->
        add(
            CrossServerMediaInfoRow(
                kind = CrossServerMediaInfoKind.Audio,
                label = UiText.Resource(AppStrings.details_media_info_track_audio),
                value = value,
            ),
        )
    }
}

private fun unavailableLabel(
    reason: CrossServerEpisodeUnavailableReason,
): UiText = when (reason) {
    CrossServerEpisodeUnavailableReason.MissingEpisode -> crossServerMissingEpisodeLabel()
    is CrossServerEpisodeUnavailableReason.Authentication ->
        UiText.Resource(AppStrings.details_cross_server_auth_failed, reason.detail)
    is CrossServerEpisodeUnavailableReason.Network ->
        UiText.Resource(AppStrings.details_cross_server_network_failed, reason.detail)
    is CrossServerEpisodeUnavailableReason.Response ->
        UiText.Resource(AppStrings.details_cross_server_response_error, reason.detail)
    is CrossServerEpisodeUnavailableReason.Server ->
        UiText.Resource(AppStrings.details_cross_server_server_error, reason.detail)
    CrossServerEpisodeUnavailableReason.NoMediaSource ->
        UiText.Resource(AppStrings.details_cross_server_no_media_source)
}

private fun recommendationLabel(reason: EpisodeRecommendationReason): UiText =
    UiText.Resource(
        when (reason) {
            EpisodeRecommendationReason.OnlyAvailable -> AppStrings.details_cross_server_rec_only_available
            EpisodeRecommendationReason.DirectPlayback -> AppStrings.details_cross_server_rec_direct
            EpisodeRecommendationReason.HigherResolution -> AppStrings.details_cross_server_rec_resolution
            EpisodeRecommendationReason.Hdr -> AppStrings.details_cross_server_rec_hdr
            EpisodeRecommendationReason.HigherFrameRate -> AppStrings.details_cross_server_rec_frame_rate
            EpisodeRecommendationReason.HigherVideoBitrate -> AppStrings.details_cross_server_rec_video_bitrate
            EpisodeRecommendationReason.BetterAudioCodec -> AppStrings.details_cross_server_rec_audio_codec
            EpisodeRecommendationReason.MoreAudioChannels -> AppStrings.details_cross_server_rec_audio_channels
            EpisodeRecommendationReason.HigherAudioBitrate -> AppStrings.details_cross_server_rec_audio_bitrate
            EpisodeRecommendationReason.ServerOrder -> AppStrings.details_cross_server_rec_server_order
        },
    )

internal fun crossServerMissingEpisodeLabel(): UiText =
    UiText.Resource(AppStrings.details_cross_server_missing_episode)

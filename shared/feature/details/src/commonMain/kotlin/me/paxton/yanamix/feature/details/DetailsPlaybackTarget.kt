package me.paxton.yanamix.feature.details

import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.WatchStatus

/**
 * Pure layout/selection helpers for the details page. The cross-feature resume-target rule lives in
 * `ResolvePlaybackTargetUseCase` (shared/data); these helpers only derive per-season UI state once a
 * target episode is known.
 */

internal fun MediaDetail.episodesForSeason(seasonNumber: Int?): List<EpisodeSummary> =
    if (type != MediaType.Series) {
        emptyList()
    } else {
        episodes
            .filter { seasonNumber == null || it.seasonNumber == seasonNumber }
            .sortedBy { it.episodeNumber ?: Int.MAX_VALUE }
    }

internal fun MediaDetail.overviewForSeason(seasonNumber: Int?): String? {
    val seasonOverview = seasons.firstOrNull { it.seasonNumber == seasonNumber }?.overview
    return seasonOverview?.takeIf { it.isNotBlank() } ?: overview
}

internal fun MediaDetail.overviewForEpisode(episodeRef: MediaRef): String? {
    val episode = episodes.firstOrNull { it.id == episodeRef.mediaId } ?: return overview
    return episode.overview?.takeIf { it.isNotBlank() }
        ?: overviewForSeason(episode.seasonNumber)
}

// Within a season: continue the most-recently-played unfinished episode, else the first episode.
internal fun List<EpisodeSummary>.resumeTargetEpisode(): EpisodeSummary? {
    val continueTarget = filter { it.watchedState?.status != WatchStatus.Watched }
        .filter { it.watchedState?.lastPlayedDate != null }
        .maxByOrNull { it.watchedState!!.lastPlayedDate!! }
    return continueTarget ?: minWithOrNull(compareBy { it.episodeNumber ?: Int.MAX_VALUE })
}

internal fun List<EpisodeSummary>.firstPlayableEpisode(): EpisodeSummary? = minWithOrNull(
    compareBy({ it.seasonNumber ?: Int.MAX_VALUE }, { it.episodeNumber ?: Int.MAX_VALUE }),
)

internal fun List<EpisodeSummary>.previewTargetEpisode(): EpisodeSummary? =
    resumeTargetEpisode() ?: firstPlayableEpisode()

internal fun MediaDetail.seasonNumberOf(episodeRef: MediaRef): Int? =
    episodes.firstOrNull { it.id == episodeRef.mediaId }?.seasonNumber

internal fun MediaDetail.playbackButtonState(targetRef: MediaRef?): PlaybackButtonState {
    if (type == MediaType.Movie || type == MediaType.Episode) {
        val state = watchedState
        val resuming = state?.status == WatchStatus.InProgress && state.position != null
        return PlaybackButtonState(
            text = if (resuming) "继续" else "播放",
            progressFraction = state?.progressFraction(),
            enabled = true,
        )
    }
    if (type != MediaType.Series) {
        return PlaybackButtonState(text = "暂不可播放", enabled = false)
    }
    val targetEpisode = targetRef?.let { ref -> episodes.firstOrNull { it.id == ref.mediaId } }
        ?: return PlaybackButtonState(text = "暂无可播放剧集", enabled = false)
    val label = targetEpisode.episodeLabel()
    val state = targetEpisode.watchedState
    val resuming = state?.status == WatchStatus.InProgress && state.position != null
    return PlaybackButtonState(
        text = if (resuming) "继续 $label" else "播放 $label",
        progressFraction = state?.progressFraction(),
        enabled = true,
    )
}

private fun EpisodeSummary.episodeLabel(): String {
    val season = seasonNumber?.let { "季$it" }
    val episode = episodeNumber?.let { "集$it" }
    return listOfNotNull(season, episode).joinToString(" - ").ifBlank { title }
}

private fun me.paxton.yanamix.domain.playback.WatchedState.progressFraction(): Float? {
    val pos = position ?: return null
    val duration = pos.duration ?: return null
    if (duration.inWholeMilliseconds <= 0) return null
    return (pos.position.inWholeMilliseconds.toFloat() / duration.inWholeMilliseconds.toFloat())
        .coerceIn(0f, 1f)
}

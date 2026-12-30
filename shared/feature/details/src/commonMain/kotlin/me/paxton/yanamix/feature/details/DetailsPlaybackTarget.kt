package me.paxton.yanamix.feature.details

import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.ui.foundation.i18n.resolveAppString
import me.paxton.yanamix.ui.foundation.resources.Res
import me.paxton.yanamix.ui.foundation.resources.details_episode_number
import me.paxton.yanamix.ui.foundation.resources.details_playback_no_episodes
import me.paxton.yanamix.ui.foundation.resources.details_playback_play
import me.paxton.yanamix.ui.foundation.resources.details_playback_play_episode
import me.paxton.yanamix.ui.foundation.resources.details_playback_resume
import me.paxton.yanamix.ui.foundation.resources.details_playback_resume_episode
import me.paxton.yanamix.ui.foundation.resources.details_playback_unavailable
import me.paxton.yanamix.ui.foundation.resources.details_season_number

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
            text = resolveAppString(
                if (resuming) Res.string.details_playback_resume else Res.string.details_playback_play,
            ),
            progressFraction = state?.progressFraction(),
            enabled = true,
        )
    }
    if (type != MediaType.Series) {
        return PlaybackButtonState(
            text = resolveAppString(Res.string.details_playback_unavailable),
            enabled = false,
        )
    }
    val targetEpisode = targetRef?.let { ref -> episodes.firstOrNull { it.id == ref.mediaId } }
        ?: return PlaybackButtonState(
            text = resolveAppString(Res.string.details_playback_no_episodes),
            enabled = false,
        )
    val label = targetEpisode.episodeLabel()
    val state = targetEpisode.watchedState
    val resuming = state?.status == WatchStatus.InProgress && state.position != null
    return PlaybackButtonState(
        text = resolveAppString(
            if (resuming) {
                Res.string.details_playback_resume_episode
            } else {
                Res.string.details_playback_play_episode
            },
            label,
        ),
        progressFraction = state?.progressFraction(),
        enabled = true,
    )
}

private fun EpisodeSummary.episodeLabel(): String {
    val season = seasonNumber?.let { resolveAppString(Res.string.details_season_number, it) }
    val episode = episodeNumber?.let { resolveAppString(Res.string.details_episode_number, it) }
    return listOfNotNull(season, episode).joinToString(" - ").ifBlank { title }
}

private fun me.paxton.yanamix.domain.playback.WatchedState.progressFraction(): Float? {
    val pos = position ?: return null
    val duration = pos.duration ?: return null
    if (duration.inWholeMilliseconds <= 0) return null
    return (pos.position.inWholeMilliseconds.toFloat() / duration.inWholeMilliseconds.toFloat())
        .coerceIn(0f, 1f)
}

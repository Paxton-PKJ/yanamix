package me.paxton.yanamix.data.playback

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.repository.MediaRepository

class RealResolvePlaybackTargetUseCase(
    private val mediaRepository: MediaRepository,
) : ResolvePlaybackTargetUseCase {
    override suspend fun resolve(ref: MediaRef): DomainResult<MediaRef> =
        when (val result = mediaRepository.details(ref)) {
            is DomainResult.Success -> DomainResult.Success(resolve(result.value, ref))
            is DomainResult.Failure -> result
        }

    override fun resolve(detail: MediaDetail, seriesRef: MediaRef): MediaRef =
        detail.resolveTargetRef(seriesRef)

    private fun MediaDetail.resolveTargetRef(seriesRef: MediaRef): MediaRef {
        if (type != MediaType.Series) return ref
        val continueTarget = episodes
            .filter { it.watchedState?.status != WatchStatus.Watched }
            .filter { it.watchedState?.lastPlayedDate != null }
            .maxByOrNull { it.watchedState!!.lastPlayedDate!! }
        val target = continueTarget ?: episodes.firstPlayableEpisode()
        return target?.let { MediaRef(seriesRef.serverId, it.id) } ?: ref
    }

    // No watch history → first episode by season/episode order; falls back to list order.
    private fun List<EpisodeSummary>.firstPlayableEpisode(): EpisodeSummary? = minWithOrNull(
        compareBy({ it.seasonNumber ?: Int.MAX_VALUE }, { it.episodeNumber ?: Int.MAX_VALUE }),
    )
}

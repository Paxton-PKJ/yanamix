package me.paxton.yanamix.domain.media

import kotlin.time.Duration
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.WatchedState

data class MediaDetail(
    val ref: MediaRef,
    val title: String,
    val type: MediaType,
    // For an episode, the id of its parent series (Emby SeriesId). Lets the player resolve the sibling
    // episode list for prev/next navigation without re-deriving the parent from navigation state.
    val seriesId: MediaId? = null,
    val libraryId: LibraryId? = null,
    val overview: String? = null,
    val runtime: Duration? = null,
    val productionYear: Int? = null,
    val contentRating: String? = null,
    val communityRating: Double? = null,
    val genres: List<String> = emptyList(),
    val externalIds: Map<ExternalIdSource, String> = emptyMap(),
    val images: List<MediaImage> = emptyList(),
    val credits: List<MediaCredit> = emptyList(),
    val watchedState: WatchedState? = null,
    val isFavorite: Boolean = false,
    val seasons: List<SeasonSummary> = emptyList(),
    val episodes: List<EpisodeSummary> = emptyList(),
)

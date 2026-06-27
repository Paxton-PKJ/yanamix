package me.paxton.yanamix.domain.media

import kotlin.time.Duration
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.WatchedState

data class MediaItem(
    val ref: MediaRef,
    val title: String,
    val type: MediaType,
    val libraryId: LibraryId? = null,
    val overview: String? = null,
    val runtime: Duration? = null,
    val productionYear: Int? = null,
    val images: List<MediaImage> = emptyList(),
    val watchedState: WatchedState? = null,
    val seriesTitle: String? = null,
    val seriesRef: MediaRef? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val contentRating: String? = null,
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val episodeCount: Int? = null,
    val isFavorite: Boolean = false,
    val productionEndYear: Int? = null,
    val communityRating: Double? = null,
)

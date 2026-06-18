package me.paxton.yanamix.domain.media

import kotlin.time.Duration
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.WatchedState

data class MediaDetail(
    val ref: MediaRef,
    val title: String,
    val type: MediaType,
    val libraryId: LibraryId? = null,
    val overview: String? = null,
    val runtime: Duration? = null,
    val productionYear: Int? = null,
    val externalIds: Map<ExternalIdSource, String> = emptyMap(),
    val images: List<MediaImage> = emptyList(),
    val watchedState: WatchedState? = null,
    val isFavorite: Boolean = false,
    val seasons: List<SeasonSummary> = emptyList(),
    val episodes: List<EpisodeSummary> = emptyList(),
)

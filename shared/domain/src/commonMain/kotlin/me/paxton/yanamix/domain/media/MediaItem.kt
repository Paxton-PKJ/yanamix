package me.paxton.yanamix.domain.media

import kotlin.time.Duration
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId

data class MediaItem(
    val id: MediaId,
    val serverId: ServerId,
    val title: String,
    val type: MediaType,
    val libraryId: LibraryId? = null,
    val overview: String? = null,
    val runtime: Duration? = null,
    val images: List<MediaImage> = emptyList(),
)

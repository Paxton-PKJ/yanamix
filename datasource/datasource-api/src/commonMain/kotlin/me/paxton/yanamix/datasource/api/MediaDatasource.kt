package me.paxton.yanamix.datasource.api

import me.paxton.yanamix.domain.MediaItem

interface MediaDatasource {
    val id: String

    suspend fun latest(): List<MediaItem>
}

data class DatasourceCapabilities(
    val supportsSearch: Boolean = false,
    val supportsPlaybackReporting: Boolean = false,
)

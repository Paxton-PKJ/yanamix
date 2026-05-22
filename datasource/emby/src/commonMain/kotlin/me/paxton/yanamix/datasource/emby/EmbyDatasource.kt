package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.media.MediaItem

class EmbyDatasource : MediaDatasource {
    override val id: String = "emby"

    override suspend fun latest(): List<MediaItem> = emptyList()
}

package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.ui.foundation.media.libraryMediaCardSubtitle

class LibraryMediaCardSubtitleTest {
    private val serverId = ServerId("server-1")

    @Test
    fun movieSubtitleUsesTypeAndSingleYear() {
        val item = item(type = MediaType.Movie, productionYear = 2024)

        assertEquals("电影 · 2024", item.libraryMediaCardSubtitle())
    }

    @Test
    fun seriesSubtitleUsesTypeAndYearRangeWhenEndYearDiffers() {
        val item = item(
            type = MediaType.Series,
            productionYear = 2008,
            productionEndYear = 2013,
        )

        assertEquals("剧集 · 2008-2013", item.libraryMediaCardSubtitle())
    }

    @Test
    fun seriesSubtitleUsesPresentWhenEndYearIsMissing() {
        val item = item(
            type = MediaType.Series,
            productionYear = 2008,
        )

        assertEquals("剧集 · 2008-至今", item.libraryMediaCardSubtitle())
    }

    @Test
    fun movieSubtitleDoesNotUsePresentWhenEndYearIsMissing() {
        val item = item(
            type = MediaType.Movie,
            productionYear = 2024,
        )

        assertEquals("电影 · 2024", item.libraryMediaCardSubtitle())
    }

    @Test
    fun sameEndYearDoesNotRepeatYear() {
        val item = item(
            type = MediaType.Series,
            productionYear = 2024,
            productionEndYear = 2024,
        )

        assertEquals("剧集 · 2024", item.libraryMediaCardSubtitle())
    }

    @Test
    fun missingYearFallsBackToTypeOnly() {
        val item = item(type = MediaType.Folder)

        assertEquals("文件夹", item.libraryMediaCardSubtitle())
    }

    private fun item(
        type: MediaType,
        productionYear: Int? = null,
        productionEndYear: Int? = null,
    ): MediaItem = MediaItem(
        ref = MediaRef(serverId, MediaId("media-${type.name}")),
        title = "Title",
        type = type,
        productionYear = productionYear,
        productionEndYear = productionEndYear,
    )
}

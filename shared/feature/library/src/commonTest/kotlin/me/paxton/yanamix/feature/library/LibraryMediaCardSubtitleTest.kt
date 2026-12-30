package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.media.resolveLibraryMediaCardSubtitle

class LibraryMediaCardSubtitleTest {
    private val serverId = ServerId("server-1")

    @Test
    fun movieSubtitleUsesTypeAndSingleYear() = runTest {
        val item = item(type = MediaType.Movie, productionYear = 2024)

        assertEquals("电影 · 2024", item.resolveLibraryMediaCardSubtitle(AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun seriesSubtitleUsesTypeAndYearRangeWhenEndYearDiffers() = runTest {
        val item = item(
            type = MediaType.Series,
            productionYear = 2008,
            productionEndYear = 2013,
        )

        assertEquals("剧集 · 2008-2013", item.resolveLibraryMediaCardSubtitle(AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun seriesSubtitleUsesPresentWhenEndYearIsMissing() = runTest {
        val item = item(
            type = MediaType.Series,
            productionYear = 2008,
        )

        assertEquals("剧集 · 2008-至今", item.resolveLibraryMediaCardSubtitle(AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun movieSubtitleDoesNotUsePresentWhenEndYearIsMissing() = runTest {
        val item = item(
            type = MediaType.Movie,
            productionYear = 2024,
        )

        assertEquals("电影 · 2024", item.resolveLibraryMediaCardSubtitle(AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun sameEndYearDoesNotRepeatYear() = runTest {
        val item = item(
            type = MediaType.Series,
            productionYear = 2024,
            productionEndYear = 2024,
        )

        assertEquals("剧集 · 2024", item.resolveLibraryMediaCardSubtitle(AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun missingYearFallsBackToTypeOnly() = runTest {
        val item = item(type = MediaType.Folder)

        assertEquals("文件夹", item.resolveLibraryMediaCardSubtitle(AppDisplayLanguage.SimplifiedChinese))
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

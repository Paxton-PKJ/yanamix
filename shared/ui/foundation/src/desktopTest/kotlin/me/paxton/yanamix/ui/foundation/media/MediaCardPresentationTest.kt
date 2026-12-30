package me.paxton.yanamix.ui.foundation.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class MediaCardPresentationTest {
    private val series = MediaItem(
        ref = MediaRef(ServerId("server"), MediaId("series")),
        title = "Series",
        type = MediaType.Series,
    )

    @Test
    fun yearProjectionKeepsExistingLocalizedAndNumericLabels() = runTest {
        val chinese = AppDisplayLanguage.SimplifiedChinese
        assertNull(series.resolveProductionYearRangeLabel(chinese))
        assertEquals("2024", series.copy(productionEndYear = 2024).resolveProductionYearRangeLabel(chinese))
        assertEquals("2020-至今", series.copy(productionYear = 2020).resolveProductionYearRangeLabel(chinese))
        assertEquals("2020-Present", series.copy(productionYear = 2020).resolveProductionYearRangeLabel(AppDisplayLanguage.English))
        assertEquals(
            "2020-2024",
            series.copy(productionYear = 2020, productionEndYear = 2024).resolveProductionYearRangeLabel(chinese),
        )
        assertEquals(
            "2024",
            series.copy(productionYear = 2024, productionEndYear = 2024).resolveProductionYearRangeLabel(chinese),
        )
        assertEquals(
            "2020",
            series.copy(type = MediaType.Movie, productionYear = 2020).resolveProductionYearRangeLabel(chinese),
        )
    }

    @Test
    fun librarySubtitleKeepsTypeAndYearSeparator() = runTest {
        assertEquals("剧集", series.resolveLibraryMediaCardSubtitle(AppDisplayLanguage.SimplifiedChinese))
        assertEquals(
            "剧集 · 2020-至今",
            series.copy(productionYear = 2020).resolveLibraryMediaCardSubtitle(AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals("Series · 2020-Present", series.copy(productionYear = 2020).resolveLibraryMediaCardSubtitle(AppDisplayLanguage.English))
    }
}

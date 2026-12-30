package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class DetailsTrackSegmentFormatTest {
    @Test
    fun cjkLocalesUseFullwidthColon() {
        assertEquals(
            "版本：4K HDR",
            formatTrackSegmentLabel("版本", "4K HDR", AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals(
            "版本：4K HDR",
            formatTrackSegmentLabel("版本", "4K HDR", AppDisplayLanguage.TraditionalChinese),
        )
        assertEquals(
            "字幕：日本語",
            formatTrackSegmentLabel("字幕", "日本語", AppDisplayLanguage.Japanese),
        )
    }

    @Test
    fun nonCjkLocalesUseAsciiColonWithSpace() {
        val nonCjk = listOf(
            AppDisplayLanguage.English,
            AppDisplayLanguage.Korean,
            AppDisplayLanguage.French,
            AppDisplayLanguage.German,
            AppDisplayLanguage.Spanish,
            AppDisplayLanguage.Portuguese,
            AppDisplayLanguage.Russian,
            AppDisplayLanguage.Italian,
        )
        nonCjk.forEach { language ->
            assertEquals(
                "Subtitle: English",
                formatTrackSegmentLabel("Subtitle", "English", language),
                "Expected ASCII colon with space for $language",
            )
        }
    }
}

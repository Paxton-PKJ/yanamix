package me.paxton.yanamix.ui.mediaselect

import kotlin.test.Test
import kotlin.test.assertEquals

class SubtitleLanguageCodeFormatterTest {
    @Test
    fun keepsExplicitChineseScriptCodes() {
        assertEquals("zh-Hans", subtitleLanguageCodeSummary("zh-Hans", "Chinese Simplified PGS"))
        assertEquals("zh-Hant", subtitleLanguageCodeSummary("zh-Hant", "Chinese Traditional PGS"))
    }

    @Test
    fun infersChineseScriptFromDisplayNameWhenLanguageIsGeneric() {
        assertEquals("zh-Hans", subtitleLanguageCodeSummary("zho", "Chinese Simplified PGS"))
        assertEquals("zh-Hant", subtitleLanguageCodeSummary("chi", "Chinese Traditional PGS"))
    }

    @Test
    fun includesEnglishForChineseEnglishBilingualSubtitles() {
        assertEquals("zh-Hans / eng", subtitleLanguageCodeSummary("zho", "简英 PGS"))
        assertEquals("zh-Hant / eng", subtitleLanguageCodeSummary("zho", "繁英 PGS"))
        assertEquals("zh-Hans / eng", subtitleLanguageCodeSummary("zho", "中英 PGS"))
    }

    @Test
    fun formatsKnownSubtitleCombinationsFromTrackTitles() {
        assertEquals("eng", subtitleLanguageCodeSummary("eng", "英文"))
        assertEquals("zh-Hans", subtitleLanguageCodeSummary("zho", "六区简中"))
        assertEquals("zh-Hans", subtitleLanguageCodeSummary("zho", "简中"))
        assertEquals("zh-Hant", subtitleLanguageCodeSummary("zho", "繁中"))
        assertEquals("zh-Hans / eng", subtitleLanguageCodeSummary("zho", "简英"))
        assertEquals("zh-Hant / eng", subtitleLanguageCodeSummary("zho", "繁英"))
    }

    @Test
    fun formatsBilingualSubtitleTitlesAsTwoCodes() {
        assertEquals("zh-Hans / eng", subtitleLanguageCodeSummary("zho", "Chinese Simplified & English"))
        assertEquals("zh-Hant / eng", subtitleLanguageCodeSummary("zho", "Chinese Traditional + English"))
        assertEquals("zh-Hans / eng", subtitleLanguageCodeSummary("zho", "中英"))
    }

    @Test
    fun preservesNonChineseLanguageCodes() {
        assertEquals("eng", subtitleLanguageCodeSummary("en", "English SRT"))
        assertEquals("jpn", subtitleLanguageCodeSummary("jpn", "Japanese ASS"))
    }

    @Test
    fun formatsAudioTrackLanguageCombinations() {
        assertEquals("jpn / eng", trackLanguageCodeSummary("jpn", "Japanese / English Commentary"))
        assertEquals("zh-Hant / eng", trackLanguageCodeSummary("zh-TW", "繁英 DTS"))
    }

}

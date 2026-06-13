package me.paxton.yanamix.ui.mediaselect

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack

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

    @Test
    fun audioTrackLabelPrefersDisplayTitle() {
        val track = PlayerAudioTrack(
            id = "1",
            codec = "dts",
            language = "eng",
            displayName = "English DTS 5.1",
        )

        assertEquals("English DTS 5.1", audioTrackDisplayLabel(track))
    }

    @Test
    fun audioTrackLabelFallsBackToTrackIdWhenDisplayTitleIsMissing() {
        val track = PlayerAudioTrack(
            id = "1",
            codec = "dts",
            language = "eng",
        )

        assertEquals("1", audioTrackDisplayLabel(track))
    }

    @Test
    fun videoTrackLabelPrefersDisplayTitle() {
        val track = PlayerVideoTrack(
            id = "0",
            codec = "hevc",
            width = 3840,
            height = 2160,
            displayName = "4K HEVC HDR10",
        )

        assertEquals("4K HEVC HDR10", videoTrackDisplayLabel(track))
    }

    @Test
    fun videoTrackLabelFallsBackToResolutionWhenDisplayTitleIsMissing() {
        val track = PlayerVideoTrack(
            id = "0",
            codec = "h264",
            width = 1920,
            height = 1080,
        )

        assertEquals("1920x1080", videoTrackDisplayLabel(track))
    }
}

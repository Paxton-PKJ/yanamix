package me.paxton.yanamix.feature.servermanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

/**
 * Acceptance test for [resolveServerCardStatusStrings] alternate line counts across 0/1/2 in both
 * Simplified Chinese and English via the existing explicit-language entry point.
 */
class ServerCardAlternateLinesAcceptanceTest {

    @Test
    fun alternateLinesCoversZeroOneTwoInChineseAndEnglish() {
        val zh = resolveServerCardStatusStrings(AppDisplayLanguage.SimplifiedChinese)
        assertEquals("另有 0 条备选线路", zh.alternateLines(0))
        assertEquals("另有 1 条备选线路", zh.alternateLines(1))
        assertEquals("另有 2 条备选线路", zh.alternateLines(2))

        val en = resolveServerCardStatusStrings(AppDisplayLanguage.English)
        assertEquals("0 alternate lines", en.alternateLines(0))
        assertEquals("1 alternate line", en.alternateLines(1))
        assertEquals("2 alternate lines", en.alternateLines(2))
    }
}

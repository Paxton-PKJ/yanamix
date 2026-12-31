package me.paxton.yanamix.domain.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppDisplayLanguageTest {

    @Test
    fun lockedDisplayLanguageRemainsSimplifiedChinese() {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)
    }

    @Test
    fun fromTagMatchesCaseInsensitivelyAndReturnsNullForUnknown() {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppDisplayLanguage.fromTag("zh-Hans"))
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppDisplayLanguage.fromTag("zh_hans"))
        assertEquals(AppDisplayLanguage.TraditionalChinese, AppDisplayLanguage.fromTag("ZH-HANT"))
        assertEquals(AppDisplayLanguage.English, AppDisplayLanguage.fromTag("EN"))
        assertNull(AppDisplayLanguage.fromTag("xx-YY"))
        assertNull(AppDisplayLanguage.fromTag(""))
    }

    @Test
    fun explicitChineseScriptTakesPriorityOverRegion() {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppDisplayLanguage.resolveFromLanguageTag("zh-Hans-HK"))
        assertEquals(AppDisplayLanguage.TraditionalChinese, AppDisplayLanguage.resolveFromLanguageTag("zh-Hant-CN"))
    }

    @Test
    fun resolveFromLanguageTagMapsBcp47VariantsDeterministically() {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppDisplayLanguage.resolveFromLanguageTag("zh-CN"))
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppDisplayLanguage.resolveFromLanguageTag("zh-Hans-CN"))
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppDisplayLanguage.resolveFromLanguageTag("zh-Hans-SG"))
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppDisplayLanguage.resolveFromLanguageTag("zh_SG"))
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppDisplayLanguage.resolveFromLanguageTag("zh"))

        assertEquals(AppDisplayLanguage.TraditionalChinese, AppDisplayLanguage.resolveFromLanguageTag("zh-TW"))
        assertEquals(AppDisplayLanguage.TraditionalChinese, AppDisplayLanguage.resolveFromLanguageTag("zh-Hant-TW"))
        assertEquals(AppDisplayLanguage.TraditionalChinese, AppDisplayLanguage.resolveFromLanguageTag("zh-HK"))
        assertEquals(AppDisplayLanguage.TraditionalChinese, AppDisplayLanguage.resolveFromLanguageTag("zh-Hant-HK"))
        assertEquals(AppDisplayLanguage.TraditionalChinese, AppDisplayLanguage.resolveFromLanguageTag("zh-MO"))

        assertEquals(AppDisplayLanguage.English, AppDisplayLanguage.resolveFromLanguageTag("en-US"))
        assertEquals(AppDisplayLanguage.English, AppDisplayLanguage.resolveFromLanguageTag("en-GB"))
        assertEquals(AppDisplayLanguage.Japanese, AppDisplayLanguage.resolveFromLanguageTag("ja-JP"))
        assertEquals(AppDisplayLanguage.Korean, AppDisplayLanguage.resolveFromLanguageTag("ko-KR"))
        assertEquals(AppDisplayLanguage.French, AppDisplayLanguage.resolveFromLanguageTag("fr-CA"))
        assertEquals(AppDisplayLanguage.German, AppDisplayLanguage.resolveFromLanguageTag("de-AT"))
        assertEquals(AppDisplayLanguage.Spanish, AppDisplayLanguage.resolveFromLanguageTag("es-MX"))
        assertEquals(AppDisplayLanguage.Portuguese, AppDisplayLanguage.resolveFromLanguageTag("pt-BR"))
        assertEquals(AppDisplayLanguage.Russian, AppDisplayLanguage.resolveFromLanguageTag("ru-RU"))
        assertEquals(AppDisplayLanguage.Italian, AppDisplayLanguage.resolveFromLanguageTag("it-IT"))

        // Deterministic fallback for unsupported/empty tags
        assertEquals(AppDisplayLanguage.English, AppDisplayLanguage.resolveFromLanguageTag("ar-SA"))
        assertEquals(AppDisplayLanguage.English, AppDisplayLanguage.resolveFromLanguageTag("sv-SE"))
        assertEquals(AppDisplayLanguage.English, AppDisplayLanguage.resolveFromLanguageTag(""))
        assertEquals(AppDisplayLanguage.English, AppDisplayLanguage.resolveFromLanguageTag(null))
    }
}

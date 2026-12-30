package me.paxton.yanamix.domain.settings

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppDisplayLanguageTest {

    @AfterTest
    fun tearDown() {
        AppLanguageSettings.updateCurrentDisplayLanguage(AppDisplayLanguage.SimplifiedChinese)
    }

    @Test
    fun storageRoundTripCoversSystemDefaultAndAllExplicitLanguages() {
        assertEquals(
            AppDisplayLanguageSelection.SystemDefault,
            AppDisplayLanguageSelection.fromStorageValue(AppDisplayLanguageSelection.SystemDefault.toStorageValue()),
        )
        assertEquals(
            AppDisplayLanguageSelection.SystemDefault,
            AppDisplayLanguageSelection.fromStorageValue(null),
        )
        assertEquals(
            AppDisplayLanguageSelection.SystemDefault,
            AppDisplayLanguageSelection.fromStorageValue("   "),
        )
        assertEquals(
            AppDisplayLanguageSelection.SystemDefault,
            AppDisplayLanguageSelection.fromStorageValue("unsupported-tag"),
        )

        AppDisplayLanguage.entries.forEach { language ->
            val selection = AppDisplayLanguageSelection.Explicit(language)
            assertEquals(language.tag, selection.toStorageValue())
            assertEquals(
                selection,
                AppDisplayLanguageSelection.fromStorageValue(selection.toStorageValue()),
            )
        }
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

    @Test
    fun updateCurrentDisplayLanguageUpdatesFlowAndCurrentProperty() {
        AppLanguageSettings.updateCurrentDisplayLanguage(AppDisplayLanguage.English)
        assertEquals(AppDisplayLanguage.English, AppLanguageSettings.currentDisplayLanguage)
        assertEquals(AppDisplayLanguage.English, AppLanguageSettings.currentDisplayLanguageFlow.value)

        AppLanguageSettings.updateCurrentDisplayLanguage(AppDisplayLanguage.Japanese)
        assertEquals(AppDisplayLanguage.Japanese, AppLanguageSettings.currentDisplayLanguage)
        assertEquals(AppDisplayLanguage.Japanese, AppLanguageSettings.currentDisplayLanguageFlow.value)
    }
}

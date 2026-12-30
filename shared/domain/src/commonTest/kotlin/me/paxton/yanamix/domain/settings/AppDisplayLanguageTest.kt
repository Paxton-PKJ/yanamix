package me.paxton.yanamix.domain.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppDisplayLanguageTest {
    @Test
    fun traditionalChineseUsesTraditionalCharacters() {
        val traditionalOption = AppLanguageSettings.commonDisplayLanguageOptions
            .first { it.language == AppDisplayLanguage.TraditionalChinese }
        assertEquals("繁體中文", traditionalOption.label)
    }

    @Test
    fun koreanLanguageOptionIsPresent() {
        assertTrue(
            AppLanguageSettings.commonDisplayLanguageOptions.any {
                it.language == AppDisplayLanguage.Korean && it.label == "한국어"
            },
        )
    }
}

package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.ui.text.font.FontFamily
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class TypographyLocaleFallbackTest {
    @Test
    fun coveredScriptsKeepMiSansFontFamily() {
        val coveredLocales = listOf("zh", "zh-Hans", "zh-Hant", "ja", "en", "en-US", "fr", "de", "es", "pt", "ru", "it")
        coveredLocales.forEach { locale ->
            assertTrue(
                shouldUseMiSansForLocale(locale, AppDisplayLanguage.SimplifiedChinese),
                "Expected MiSans to be kept for locale $locale",
            )
        }

        val fakeMiSans = FontFamily.Serif
        assertSame(
            fakeMiSans,
            resolveYanamixFontFamily(fakeMiSans, "en", AppDisplayLanguage.English),
        )
        assertSame(
            fakeMiSans,
            resolveYanamixFontFamily(fakeMiSans, "zh-Hant", AppDisplayLanguage.TraditionalChinese),
        )
    }

    @Test
    fun koreanArabicAndThaiFallbackToPlatformSansSerif() {
        val unsupportedLocales = listOf("ko", "ko-KR", "ar", "ar-SA", "th", "th-TH", "KO_kr")
        val fakeMiSans = FontFamily.Serif

        unsupportedLocales.forEach { locale ->
            assertFalse(
                shouldUseMiSansForLocale(locale, AppDisplayLanguage.English),
                "Expected fallback font for locale $locale",
            )
            assertEquals(
                FontFamily.SansSerif,
                resolveYanamixFontFamily(fakeMiSans, locale, AppDisplayLanguage.English),
            )
        }

        assertFalse(shouldUseMiSansForLocale("en", AppDisplayLanguage.Korean))
        assertEquals(
            FontFamily.SansSerif,
            resolveYanamixFontFamily(fakeMiSans, "en", AppDisplayLanguage.Korean),
        )
    }
}

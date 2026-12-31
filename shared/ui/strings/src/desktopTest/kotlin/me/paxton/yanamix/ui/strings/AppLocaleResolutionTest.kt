package me.paxton.yanamix.ui.strings

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

@OptIn(ExperimentalTestApi::class)
class AppLocaleResolutionTest {

    @Test
    fun settingsTitlesAndMpvHintsRetainTheirOriginalWording() {
        val language = AppDisplayLanguage.SimplifiedChinese
        assertEquals("外观", resolveAppString(language, AppStrings.app_shell_subpage_appearance))
        assertEquals("聚合与优选", resolveAppString(language, AppStrings.app_shell_subpage_aggregation))
        assertEquals("媒体库", resolveAppString(language, AppStrings.app_shell_subpage_media_library))
        assertEquals("弹幕", resolveAppString(language, AppStrings.app_shell_subpage_danmaku))
        assertEquals("交互与界面选项", resolveAppString(language, AppStrings.app_shell_subpage_player_interaction))
        assertEquals(
            "编辑器按纯文本保存，不校验参数格式；参数是否存在、值是否有效以及是否能在当前阶段设置，由播放器 backend 调用 mpv 时决定。",
            resolveAppString(language, AppStrings.app_shell_mpv_options_hint),
        )
        assertEquals(
            "这里按纯文本保存 mpv 参数，不做格式检查。参数是否被接受由播放器 backend 调用 mpv 时决定。",
            resolveAppString(language, AppStrings.mpv_options_editor_hint),
        )
    }

    @Test
    fun resolvesThreeTranslatedLanguagesAndNeverMutatesProcessLocale() {
        val initialLocale = Locale.getDefault()

        assertEquals(
            "应用语言",
            resolveAppString(AppDisplayLanguage.SimplifiedChinese, AppStrings.settings_app_language),
        )
        assertEquals(
            "應用程式語言",
            resolveAppString(AppDisplayLanguage.TraditionalChinese, AppStrings.settings_app_language),
        )
        assertEquals(
            "App language",
            resolveAppString(AppDisplayLanguage.English, AppStrings.settings_app_language),
        )

        assertEquals(initialLocale, Locale.getDefault())
    }

    @Test
    fun untranslatedLanguagesFallBackToEnglishForStringsAndPlurals() {
        val initialLocale = Locale.getDefault()
        val untranslated = AppDisplayLanguage.entries.filter { it !in AvailableAppStringLanguages }
        assertTrue(untranslated.isNotEmpty())

        for (lang in untranslated) {
            assertEquals(AppDisplayLanguage.English, resolveAvailableStringLanguage(lang))
            assertEquals(
                "App language",
                resolveAppString(lang, AppStrings.settings_app_language),
            )
            assertEquals(
                "1 sync failure",
                resolveAppPluralString(lang, AppPlurals.shell_sync_failed_summary, 1, 1),
            )
            assertEquals(
                "3 sync failures",
                resolveAppPluralString(lang, AppPlurals.shell_sync_failed_summary, 3, 3),
            )
        }

        assertEquals(initialLocale, Locale.getDefault())
    }

    @Test
    fun pluralsAndPositionalFormattingResolveDeterministically() {
        assertEquals(
            "0 sync failures",
            resolveAppPluralString(AppDisplayLanguage.English, AppPlurals.shell_sync_failed_summary, 0, 0),
        )
        assertEquals(
            "1 sync failure",
            resolveAppPluralString(AppDisplayLanguage.English, AppPlurals.shell_sync_failed_summary, 1, 1),
        )
        assertEquals(
            "2 sync failures",
            resolveAppPluralString(AppDisplayLanguage.English, AppPlurals.shell_sync_failed_summary, 2, 2),
        )
        assertEquals(
            "有 1 条同步失败记录",
            resolveAppPluralString(AppDisplayLanguage.SimplifiedChinese, AppPlurals.shell_sync_failed_summary, 1, 1),
        )
        assertEquals(
            "有 1 條同步失敗記錄",
            resolveAppPluralString(AppDisplayLanguage.TraditionalChinese, AppPlurals.shell_sync_failed_summary, 1, 1),
        )

        assertEquals(
            "1 item (in flight), will not be cleared",
            resolveAppPluralString(
                AppDisplayLanguage.English,
                AppPlurals.sync_center_retained_in_flight,
                1,
                1,
                "(in flight)",
            ),
        )
        assertEquals(
            "2 items (in flight), will not be cleared",
            resolveAppPluralString(
                AppDisplayLanguage.English,
                AppPlurals.sync_center_retained_in_flight,
                2,
                2,
                "(in flight)",
            ),
        )
        assertEquals(", ", resolveAppString(AppDisplayLanguage.English, AppStrings.common_list_separator))
        assertEquals("、", resolveAppString(AppDisplayLanguage.SimplifiedChinese, AppStrings.common_list_separator))
        assertEquals("、", resolveAppString(AppDisplayLanguage.TraditionalChinese, AppStrings.common_list_separator))
    }

    @Test
    fun uiTextComparesByValueAndResolvesPurely() {
        val a = UiText.Resource(AppStrings.details_track_segment_format, "Audio", "Japanese")
        val b = UiText.Resource(AppStrings.details_track_segment_format, listOf("Audio", "Japanese"))
        val c = UiText.Resource(AppStrings.details_track_segment_format, "Audio", "English")

        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
        assertEquals("Audio: Japanese", a.resolve(AppDisplayLanguage.English))
        assertEquals("Audio：Japanese", a.resolve(AppDisplayLanguage.SimplifiedChinese))

        val p1 = UiText.Plural(AppPlurals.shell_sync_failed_summary, 1, 1)
        val p2 = UiText.Plural(AppPlurals.shell_sync_failed_summary, 1, listOf(1))
        val p3 = UiText.Plural(AppPlurals.shell_sync_failed_summary, 2, 2)
        assertEquals(p1, p2)
        assertNotEquals(p1, p3)
        assertEquals("1 sync failure", p1.resolve(AppDisplayLanguage.English))
        assertEquals("2 sync failures", p3.resolve(AppDisplayLanguage.English))

        assertEquals("raw", UiText.Raw("raw").resolve(AppDisplayLanguage.English))
    }

    @Test
    fun defaultCompositionUsesLockedSimplifiedChineseAndSwitchingPreservesSubtreeState() = runComposeUiTest {
        val initialLocale = Locale.getDefault()
        var activeLanguage by mutableStateOf(AppLanguageSettings.lockedDisplayLanguage)
        var capturedToken: Any? = null
        var compositionTokenCount = 0

        setContent {
            ProvideAppDisplayLanguage(activeLanguage) {
                val rememberedState = remember {
                    compositionTokenCount++
                    Any()
                }
                if (capturedToken == null) {
                    capturedToken = rememberedState
                } else {
                    assertSame(capturedToken, rememberedState, "Subtree state must not be recreated on language change")
                }
                Text(appStringResource(AppStrings.settings_app_language))
                Text(UiText.Plural(AppPlurals.shell_sync_failed_summary, 1, 1).asString())
            }
        }

        onNodeWithText("应用语言").assertIsDisplayed()
        onNodeWithText("有 1 条同步失败记录").assertIsDisplayed()
        assertEquals(1, compositionTokenCount)

        activeLanguage = AppDisplayLanguage.English
        waitForIdle()
        onNodeWithText("App language").assertIsDisplayed()
        onNodeWithText("1 sync failure").assertIsDisplayed()
        assertEquals(1, compositionTokenCount)

        activeLanguage = AppDisplayLanguage.TraditionalChinese
        waitForIdle()
        onNodeWithText("應用程式語言").assertIsDisplayed()
        onNodeWithText("有 1 條同步失敗記錄").assertIsDisplayed()
        assertEquals(1, compositionTokenCount)

        activeLanguage = AppDisplayLanguage.Japanese
        waitForIdle()
        onNodeWithText("App language").assertIsDisplayed()
        onNodeWithText("1 sync failure").assertIsDisplayed()
        assertEquals(1, compositionTokenCount)

        assertEquals(initialLocale, Locale.getDefault())
    }

    @Test
    fun siblingSubtreesWithDifferentLanguagesAreIsolated() = runComposeUiTest {
        val initialLocale = Locale.getDefault()
        setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.SimplifiedChinese) {
                Text(appStringResource(AppStrings.settings_app_language))
            }
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                Text(appStringResource(AppStrings.settings_app_language))
            }
            ProvideAppDisplayLanguage(AppDisplayLanguage.TraditionalChinese) {
                Text(appStringResource(AppStrings.settings_app_language))
            }
        }

        onNodeWithText("应用语言").assertIsDisplayed()
        onNodeWithText("App language").assertIsDisplayed()
        onNodeWithText("應用程式語言").assertIsDisplayed()
        assertEquals(initialLocale, Locale.getDefault())
    }
}

package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import me.paxton.yanamix.data.cache.CacheSizeMeasurement
import me.paxton.yanamix.data.cache.ClearableCacheSizeMeasurement
import me.paxton.yanamix.data.cache.UserContentSizeMeasurement
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppDisplayLanguageSelection
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import me.paxton.yanamix.ui.foundation.i18n.LocalAppDisplayLanguage
import org.junit.Rule
import org.junit.Test

class RuntimeLanguageSwitchingDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun languageDialogIsUnlockedAndSwitchesSettingsScreenAtRuntime() {
        var selection by mutableStateOf<AppDisplayLanguageSelection>(AppDisplayLanguageSelection.SystemDefault)
        var resolvedLanguage by mutableStateOf(AppDisplayLanguage.SimplifiedChinese)
        val selectedEvents = mutableListOf<AppDisplayLanguageSelection>()

        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppDisplayLanguage provides resolvedLanguage) {
                    Surface(modifier = Modifier.size(width = 720.dp, height = 820.dp)) {
                        SettingsScreen(
                            state = SettingsUiState.Content(
                                themeMode = ThemeMode.Auto,
                                selectedPalette = ThemePalette.Default,
                                amoledBlack = false,
                                dynamicColorEnabled = false,
                                libraryDynamicThemeEnabled = false,
                                detailDynamicThemeEnabled = false,
                                diagnosticsAvailable = true,
                                aggregationEnabled = false,
                                crossServerRecommendationPreferences = CrossServerRecommendationPreferences(),
                                appDisplayLanguage = resolvedLanguage,
                                appDisplayLanguageSelection = selection,
                                preferredAudioLanguage = null,
                                preferredSubtitleLanguage = null,
                                cacheSize = CacheSizeMeasurement(
                                    clearable = ClearableCacheSizeMeasurement(0L, 0L, 0L, 0L),
                                    userContent = UserContentSizeMeasurement(0L, 0L),
                                ),
                            ),
                            onNavigateToAppearance = {},
                            onNavigateToMediaLibrary = {},
                            onNavigateToInteraction = {},
                            onNavigateToPlayerSettings = null,
                            onNavigateToDanmaku = {},
                            onNavigateToAggregation = {},
                            onAppDisplayLanguageSelected = { next ->
                                selectedEvents += next
                                selection = next
                                resolvedLanguage = when (next) {
                                    AppDisplayLanguageSelection.SystemDefault -> AppDisplayLanguage.SimplifiedChinese
                                    is AppDisplayLanguageSelection.Explicit -> next.language
                                }
                            },
                            onPreferredAudioLanguageSelected = {},
                            onPreferredSubtitleLanguageSelected = {},
                            onClearCache = {},
                            onNavigateToDiagnostics = {},
                            onNavigateToLogViewer = {},
                            onNavigateToAbout = {},
                        )
                    }
                }
            }
        }

        // Initially Chinese
        composeRule.onNodeWithText("应用语言").assertIsDisplayed()

        // Open display language dialog
        composeRule.onNodeWithTag(
            settingsHomeEntryRowTestTag(SettingsHomeEntry.AppLanguage),
            useUnmergedTree = true,
        ).performClick()

        // Lock banner is gone; System Default and English are displayed & enabled
        composeRule.onNodeWithText("当前锁定为简体中文").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("跟随系统语言").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithText("English").assertIsDisplayed().assertIsEnabled()

        if (System.getenv("YANAMIX_CAPTURE_LANGUAGE_SCREENSHOTS") == "true") {
            val dialogImage = composeRule.onNode(isDialog()).captureToImage().toAwtImage()
            ImageIO.write(dialogImage, "png", File("/tmp/settings-language-dialog-zh.png"))
        }

        // Click English -> live recomposition to English
        composeRule.onNodeWithText("English").performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf<AppDisplayLanguageSelection>(AppDisplayLanguageSelection.Explicit(AppDisplayLanguage.English)),
            selectedEvents,
        )
        composeRule.onNodeWithText("App language").assertIsDisplayed()
        composeRule.onNodeWithText("Appearance").assertIsDisplayed()

        if (System.getenv("YANAMIX_CAPTURE_LANGUAGE_SCREENSHOTS") == "true") {
            val switchedImage = composeRule.onRoot().captureToImage().toAwtImage()
            ImageIO.write(switchedImage, "png", File("/tmp/settings-language-switched-en.png"))
        }
    }

    @Test
    fun rememberedStringBundleScreensRecomposeWhenLocalAppDisplayLanguageChanges() {
        var activeLanguage by mutableStateOf(AppDisplayLanguage.SimplifiedChinese)

        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppDisplayLanguage provides activeLanguage) {
                    Surface(modifier = Modifier.size(width = 720.dp, height = 820.dp)) {
                        AggregationSettingsScreen(
                            state = AggregationSettingsUiState(
                                aggregationEnabled = false,
                                preferences = CrossServerRecommendationPreferences(),
                            ),
                            onAggregationEnabledChange = {},
                            onAutomaticRecommendationEnabledChange = {},
                            onModeSelected = {},
                            onPresetSelected = {},
                            onDetailedOrderChanged = {},
                            onMoveCriterion = { _, _ -> },
                            onResetDetailedOrder = {},
                            onHdrOrderChanged = {},
                            onAudioCodecOrderChanged = {},
                            onDismissError = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("聚合模式").assertIsDisplayed()
        activeLanguage = AppDisplayLanguage.English
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Aggregation mode").assertIsDisplayed()
    }

    @Test
    fun aboutLicensesAndMediaLibraryScreensRecomposeOnLanguageSwitch() {
        var activeLanguage by mutableStateOf(AppDisplayLanguage.SimplifiedChinese)
        var screenIndex by mutableStateOf(0)

        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppDisplayLanguage provides activeLanguage) {
                    Surface(modifier = Modifier.size(width = 720.dp, height = 820.dp)) {
                        when (screenIndex) {
                            0 -> AboutScreen(
                                info = AboutInfo(
                                    appVersion = "1.0.0",
                                    platformType = "Desktop",
                                    playerBackend = "mpv",
                                    mediaDataSource = "Emby",
                                ),
                                onNavigateToLicenses = {},
                            )
                            1 -> OpenSourceLicensesScreen()
                            else -> MediaLibrarySettingsScreen(
                                state = MediaLibrarySettingsUiState(),
                                onQualitySelected = {},
                                onDismissError = {},
                            )
                        }
                    }
                }
            }
        }

        // AboutScreen
        composeRule.onNodeWithText("版本信息").assertIsDisplayed()
        activeLanguage = AppDisplayLanguage.English
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Version").assertIsDisplayed()

        // OpenSourceLicensesScreen
        screenIndex = 1
        activeLanguage = AppDisplayLanguage.SimplifiedChinese
        composeRule.waitForIdle()
        composeRule.onNodeWithText("本应用界面字体采用 MiSans（小米公司版权所有），并使用了以下开源组件，谨此致谢。点击条目可打开对应项目主页。").assertIsDisplayed()
        activeLanguage = AppDisplayLanguage.English
        composeRule.waitForIdle()
        composeRule.onNodeWithText("The UI font of this app is MiSans (© Xiaomi). This app also uses the following open source components. Thanks to their authors. Tap an entry to open its project page.").assertIsDisplayed()

        // MediaLibrarySettingsScreen
        screenIndex = 2
        activeLanguage = AppDisplayLanguage.SimplifiedChinese
        composeRule.waitForIdle()
        composeRule.onNodeWithText("媒体图片质量").assertIsDisplayed()
        activeLanguage = AppDisplayLanguage.English
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Media image quality").assertIsDisplayed()
    }
}

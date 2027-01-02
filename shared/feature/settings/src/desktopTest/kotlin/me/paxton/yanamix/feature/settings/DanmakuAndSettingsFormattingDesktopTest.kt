package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import me.paxton.yanamix.data.cache.CacheSizeMeasurement
import me.paxton.yanamix.data.cache.ClearableCacheSizeMeasurement
import me.paxton.yanamix.data.cache.UserContentSizeMeasurement
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import org.junit.Rule
import org.junit.Test

/**
 * Business-level UI acceptance tests for count and positional error formatting in
 * [DanmakuSettingsScreen] and [SettingsScreen] via their real public composables.
 */
class DanmakuAndSettingsFormattingDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun danmakuSourceSummaryCoversZeroOneTwoAndDistinctEnabledCount() {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)

        var state by mutableStateOf(DanmakuSettingsUiState(sources = emptyList()))
        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 640.dp, height = 480.dp)) {
                    DanmakuSettingsScreen(
                        state = state,
                        onToggleEnabled = {},
                        onToggleSource = { _, _ -> },
                        onDeleteSource = {},
                        onAddSource = { _, _ -> },
                        onAddBlocklistEntry = { _, _ -> },
                        onRemoveBlocklistEntry = {},
                        onToggleBlocklistEntry = { _, _ -> },
                        onImportFont = { _, _ -> },
                        onDeleteFont = {},
                        onSelectFont = {},
                        onDismissFontError = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("0 个源 · 0 个启用").assertExists()

        state = DanmakuSettingsUiState(
            sources = listOf(
                DanmakuSourceEntry(providerId = "p1", name = "Source 1", enabled = true),
            ),
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 个源 · 1 个启用").assertExists()

        // Distinct total (2) vs enabled (1) verifies argument order (%1$d vs %2$d).
        state = DanmakuSettingsUiState(
            sources = listOf(
                DanmakuSourceEntry(providerId = "p1", name = "Source 1", enabled = true),
                DanmakuSourceEntry(providerId = "p2", name = "Source 2", enabled = false),
            ),
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2 个源 · 1 个启用").assertExists()

        state = DanmakuSettingsUiState(
            sources = listOf(
                DanmakuSourceEntry(providerId = "p1", name = "Source 1", enabled = false),
                DanmakuSourceEntry(providerId = "p2", name = "Source 2", enabled = false),
            ),
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2 个源 · 0 个启用").assertExists()
    }

    @Test
    fun settingsCacheClearErrorPreservesPercentArgumentVerbatim() {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)
        val rawError = "磁盘空间 100% 已满 (%s / %d / %1\$s)"

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                MaterialTheme {
                    Surface(modifier = Modifier.size(width = 480.dp, height = 640.dp)) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            SettingsScreen(
                                state = SettingsUiState.Content(
                                    themeMode = ThemeMode.Auto,
                                    selectedPalette = ThemePalette.Default,
                                    amoledBlack = false,
                                    dynamicColorEnabled = false,
                                    libraryDynamicThemeEnabled = false,
                                    detailDynamicThemeEnabled = false,
                                    diagnosticsAvailable = true,
                                    aggregationEnabled = true,
                                    crossServerRecommendationPreferences = CrossServerRecommendationPreferences(),
                                    appDisplayLanguage = AppDisplayLanguage.SimplifiedChinese,
                                    preferredAudioLanguage = null,
                                    preferredSubtitleLanguage = null,
                                    cacheSize = CacheSizeMeasurement(
                                        clearable = ClearableCacheSizeMeasurement(
                                            sqlDatabaseBytes = 1024L,
                                            imageDiskBytes = 1024L,
                                            playerDiskBytes = 1024L,
                                            serverCardDetailsBytes = 1024L,
                                        ),
                                        userContent = UserContentSizeMeasurement(
                                            danmakuFontBytes = 0L,
                                            iconPackBytes = 0L,
                                        ),
                                    ),
                                    cacheClearError = rawError,
                                ),
                                onNavigateToAppearance = {},
                                onPreferredAudioLanguageSelected = {},
                                onPreferredSubtitleLanguageSelected = {},
                                onNavigateToDiagnostics = {},
                                onNavigateToInteraction = {},
                                onNavigateToDanmaku = {},
                                onNavigateToAggregation = {},
                                onNavigateToPlayerSettings = {},
                                onNavigateToAbout = {},
                                onClearCache = {},
                            )
                            AppSnackbarHost(
                                manager = snackbarManager,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("缓存清理失败：$rawError").assertIsDisplayed()
    }
}

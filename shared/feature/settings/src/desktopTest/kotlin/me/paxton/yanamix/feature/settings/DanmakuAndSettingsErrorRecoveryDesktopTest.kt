package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.data.cache.CacheSizeMeasurement
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.storage.TokenStore
import org.junit.Rule
import org.junit.Test

class DanmakuAndSettingsErrorRecoveryDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun danmakuSettingsRouteReloadsStoredSettingsAndClearsInlineErrorBanner() {
        val delegate = FakeDanmakuSettingsRepository(
            initialConfig = DanmakuConfig(enabled = false),
            initialBlocklist = listOf(BlocklistEntry("recovered-pattern", isRegex = false, enabled = true)),
        )
        var failReads = true
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun getSources(): List<DanmakuSourceEntry> {
                if (failReads) throw IllegalStateException("storage unavailable")
                return delegate.getSources()
            }
        }
        val holderScope = CoroutineScope(Dispatchers.Unconfined + Job())
        val holder = DanmakuSettingsStateHolder(
            danmakuSettingsRepository = repository,
            danmakuFontStore = object : DanmakuFontStore {
                override suspend fun saveFont(fileName: String, bytes: ByteArray) = Unit
                override suspend fun deleteFont(fileName: String) = Unit
                override fun fontFile(fileName: String) = FileRef(fileName)
            },
            tokenStore = object : TokenStore {
                override suspend fun read(key: String): String? = null
                override suspend fun write(key: String, value: String?) = Unit
            },
            scope = holderScope,
        )

        try {
            composeRule.setContent {
                MaterialTheme {
                    Surface(modifier = Modifier.size(640.dp, 520.dp).testTag("danmaku-settings-root")) {
                        DanmakuSettingsRoute(holder = holder)
                    }
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("重新加载").assertIsDisplayed()
            saveScreenshot("danmaku-settings-root", "/tmp/danmaku-settings-error-banner.png")

            failReads = false
            composeRule.onNodeWithText("重新加载").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithText("重新加载").assertDoesNotExist()
            composeRule.onNodeWithText("recovered-pattern").assertIsDisplayed()
        } finally {
            holderScope.cancel()
        }
    }

    @Test
    fun settingsScreenRendersDistinctCacheMeasureAndClearErrorBannersWithRetryAndDismiss() {
        var retryMeasureClicks = 0
        var clearCacheClicks = 0
        var dismissMeasureClicks = 0
        var dismissClearClicks = 0
        var state by mutableStateOf(
            SettingsUiState.Content(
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
                cacheSize = CacheSizeMeasurement.Empty,
                cacheMeasureError = "disk stat failed",
                cacheClearError = "permission denied",
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(480.dp, 640.dp).testTag("settings-error-root")) {
                    SettingsScreen(
                        state = state,
                        onNavigateToAppearance = {},
                        onPreferredAudioLanguageSelected = {},
                        onPreferredSubtitleLanguageSelected = {},
                        onNavigateToDiagnostics = {},
                        onClearCache = { clearCacheClicks += 1 },
                        onRetryMeasureCache = { retryMeasureClicks += 1 },
                        onDismissCacheMeasureError = {
                            dismissMeasureClicks += 1
                            state = state.copy(cacheMeasureError = null)
                        },
                        onDismissCacheClearError = {
                            dismissClearClicks += 1
                            state = state.copy(cacheClearError = null)
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("缓存大小读取失败：disk stat failed").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("缓存清理失败：permission denied").performScrollTo().assertIsDisplayed()
        saveScreenshot("settings-error-root", "/tmp/settings-cache-error-banners.png")

        // First Retry button corresponds to cacheMeasureError; clicking it must NOT open Clear Cache dialog.
        composeRule.onAllNodesWithText("重试")[0].performClick()
        composeRule.waitForIdle()
        assertEquals(1, retryMeasureClicks)
        assertEquals(0, clearCacheClicks)
        composeRule.onNodeWithText("确认清理").assertDoesNotExist()

        // First Dismiss button dismisses cacheMeasureError without opening Clear Cache dialog.
        composeRule.onAllNodesWithText("关闭")[0].performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissMeasureClicks)
        composeRule.onNodeWithText("缓存大小读取失败：disk stat failed").assertDoesNotExist()
        composeRule.onNodeWithText("确认清理").assertDoesNotExist()

        // Remaining Retry button retries clearCache(), and Dismiss clears cacheClearError.
        composeRule.onNodeWithText("重试").performClick()
        composeRule.waitForIdle()
        assertEquals(1, clearCacheClicks)

        composeRule.onNodeWithText("关闭").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissClearClicks)
        composeRule.onNodeWithText("缓存清理失败：permission denied").assertDoesNotExist()
    }

    private fun saveScreenshot(tag: String, path: String) {
        val image = composeRule.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toAwtImage()
        val file = File(path)
        file.parentFile?.mkdirs()
        ImageIO.write(image, "png", file)
    }
}

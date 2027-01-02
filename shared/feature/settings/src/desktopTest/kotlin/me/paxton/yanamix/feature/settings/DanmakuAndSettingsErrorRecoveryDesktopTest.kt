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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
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
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import org.junit.Rule
import org.junit.Test

class DanmakuAndSettingsErrorRecoveryDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun danmakuSettingsRouteReloadsStoredSettingsFromErrorSnackbar() {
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
            composeRule.mainClock.autoAdvance = false
            composeRule.setContent {
                val snackbarManager = remember { AppSnackbarManager() }
                CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                    MaterialTheme {
                        Surface(modifier = Modifier.size(640.dp, 520.dp)) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                DanmakuSettingsRoute(holder = holder)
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

            composeRule.onNodeWithText("重新加载").assertIsDisplayed()

            failReads = false
            composeRule.onNodeWithText("重新加载").performClick()
            composeRule.mainClock.advanceTimeBy(500)
            composeRule.waitForIdle()

            composeRule.onNodeWithText("重新加载").assertDoesNotExist()
            composeRule.onNodeWithText("recovered-pattern").assertIsDisplayed()
        } finally {
            holderScope.cancel()
        }
    }

    @Test
    fun settingsScreenEmitsDistinctCacheMeasureAndClearErrorSnackbarsWithRetryAndConsume() {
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

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                MaterialTheme {
                    Surface(modifier = Modifier.size(480.dp, 640.dp)) {
                        Box(modifier = Modifier.fillMaxSize()) {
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

        // Both one-shot errors are consumed immediately after enqueueing to the snackbar queue.
        assertEquals(1, dismissMeasureClicks)
        assertEquals(1, dismissClearClicks)

        // First queued snackbar corresponds to cacheMeasureError; clicking Retry must NOT open Clear Cache dialog.
        composeRule.onNodeWithText("缓存大小读取失败：disk stat failed").assertIsDisplayed()
        composeRule.onNodeWithText("重试").performClick()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
        assertEquals(1, retryMeasureClicks)
        assertEquals(0, clearCacheClicks)
        composeRule.onNodeWithText("确认清理").assertDoesNotExist()

        // Second queued snackbar corresponds to cacheClearError; clicking Retry retries clearCache().
        composeRule.onNodeWithText("缓存清理失败：permission denied").assertIsDisplayed()
        composeRule.onNodeWithText("重试").performClick()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
        assertEquals(1, clearCacheClicks)
        composeRule.onNodeWithText("缓存清理失败：permission denied").assertDoesNotExist()
    }
}

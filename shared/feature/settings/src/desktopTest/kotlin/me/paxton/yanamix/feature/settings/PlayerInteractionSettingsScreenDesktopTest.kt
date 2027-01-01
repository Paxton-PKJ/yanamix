package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.data.player.PlayerAutoHideTimeout
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.appStringResource
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class PlayerInteractionSettingsScreenDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun autoHideTimeoutSelectorUpdatesConfigInChineseAndEnglish() {
        runComposeUiTest {
            var latestConfig = PlayerInteractionConfig()
            setContent {
                CompositionLocalProvider(LocalAppDisplayLanguage provides AppDisplayLanguage.SimplifiedChinese) {
                    YanamixTheme {
                        var config by remember { mutableStateOf(PlayerInteractionConfig()) }
                        PlayerInteractionSettingsScreen(
                            config = config,
                            onConfigChange = { transform ->
                                config = transform(config)
                                latestConfig = config
                            },
                        )
                    }
                }
            }

            onNodeWithText("控件自动隐藏").assertExists().performClick()
            waitForIdle()
            onNodeWithText("关闭").assertExists().performClick()
            waitForIdle()
            assertEquals(PlayerAutoHideTimeout.Off, latestConfig.autoHideTimeout)

            onNodeWithText("控件自动隐藏").performClick()
            waitForIdle()
            onNodeWithText("30 秒").assertExists().performClick()
            waitForIdle()
            assertEquals(PlayerAutoHideTimeout.Seconds30, latestConfig.autoHideTimeout)
        }

        runComposeUiTest {
            var latestConfig = PlayerInteractionConfig()
            setContent {
                CompositionLocalProvider(LocalAppDisplayLanguage provides AppDisplayLanguage.English) {
                    YanamixTheme {
                        var config by remember { mutableStateOf(PlayerInteractionConfig()) }
                        PlayerInteractionSettingsScreen(
                            config = config,
                            onConfigChange = { transform ->
                                config = transform(config)
                                latestConfig = config
                            },
                        )
                    }
                }
            }

            onNodeWithText("Controls auto-hide").assertExists().performClick()
            waitForIdle()
            onNodeWithText("Off").assertExists().performClick()
            waitForIdle()
            assertEquals(PlayerAutoHideTimeout.Off, latestConfig.autoHideTimeout)

            onNodeWithText("Controls auto-hide").performClick()
            waitForIdle()
            onNodeWithText("30 seconds").assertExists().performClick()
            waitForIdle()
            assertEquals(PlayerAutoHideTimeout.Seconds30, latestConfig.autoHideTimeout)
        }
    }

    @Test
    fun pointerProfileShowsSeekPreviewThumbnailToggle() {
        var seekPreviewTitle = ""
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInputProfile provides InputProfile.Pointer) {
                    seekPreviewTitle = appStringResource(AppStrings.interaction_seek_preview_title)
                    Surface(Modifier.size(width = 640.dp, height = 900.dp)) {
                        PlayerInteractionSettingsScreen(
                            config = PlayerInteractionConfig(),
                            onConfigChange = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(seekPreviewTitle).assertIsDisplayed()
    }

    @Test
    fun remoteProfileHidesSeekPreviewThumbnailToggle() {
        var seekPreviewTitle = ""
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInputProfile provides InputProfile.Remote) {
                    seekPreviewTitle = appStringResource(AppStrings.interaction_seek_preview_title)
                    Surface(Modifier.size(width = 640.dp, height = 900.dp)) {
                        PlayerInteractionSettingsScreen(
                            config = PlayerInteractionConfig(),
                            onConfigChange = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertTrue(
            composeRule.onAllNodesWithText(seekPreviewTitle).fetchSemanticsNodes().isEmpty(),
            "Seek preview thumbnail toggle must be hidden on InputProfile.Remote",
        )
    }

    @Test
    fun touchProfileHidesSeekPreviewThumbnailToggle() {
        var seekPreviewTitle = ""
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInputProfile provides InputProfile.Touch) {
                    seekPreviewTitle = appStringResource(AppStrings.interaction_seek_preview_title)
                    Surface(Modifier.size(width = 640.dp, height = 900.dp)) {
                        PlayerInteractionSettingsScreen(
                            config = PlayerInteractionConfig(),
                            onConfigChange = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertTrue(
            composeRule.onAllNodesWithText(seekPreviewTitle).fetchSemanticsNodes().isEmpty(),
            "Seek preview thumbnail toggle must be hidden on InputProfile.Touch",
        )
    }
}

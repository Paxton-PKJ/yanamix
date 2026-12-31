package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.data.player.PlayerAutoHideTimeout
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage

@OptIn(ExperimentalTestApi::class)
class PlayerInteractionSettingsScreenDesktopTest {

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
}

package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import kotlin.test.assertTrue
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import org.junit.Rule
import org.junit.Test

class PlayerInteractionSettingsScreenDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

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

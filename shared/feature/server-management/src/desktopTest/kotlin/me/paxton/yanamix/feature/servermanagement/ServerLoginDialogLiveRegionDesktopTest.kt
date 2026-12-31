package me.paxton.yanamix.feature.servermanagement

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Rule
import org.junit.Test

class ServerLoginDialogLiveRegionDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun hasLiveRegion(mode: LiveRegionMode): SemanticsMatcher =
        SemanticsMatcher("liveRegion == $mode") { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) == mode
        }

    @Test
    fun statusMessageSlotStaysMountedAndExposesPoliteLiveRegion() {
        var operation by mutableStateOf(ServerManagementOperation.Idle)
        var message by mutableStateOf<ServerManagementDialogMessage?>(null)

        composeRule.setContent {
            MaterialTheme {
                ServerLoginDialog(
                    title = "Add Server",
                    initialServerUrl = "https://example.invalid",
                    initialServerName = "Demo",
                    operation = operation,
                    message = message,
                    confirmText = "Sign In",
                    onDismiss = {},
                    onDialogMessageCleared = {},
                    onTestConnection = {},
                    onLogin = { _, _, _, _, _ -> },
                )
            }
        }

        // Status live-region container is mounted even before any status message appears.
        composeRule.onNodeWithTag(ServerLoginStatusLiveRegionTag)
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        message = ServerManagementDialogMessage(
            text = "Invalid credentials",
            type = ServerManagementDialogMessageType.Error,
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ServerLoginStatusLiveRegionTag)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assert(hasText("Invalid credentials"))
    }
}

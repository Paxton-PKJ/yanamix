package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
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
    fun statusAndErrorMessagesEmitInsideDialogWindowWithoutLeakingToOuterHost() {
        var showDialog by mutableStateOf(true)
        var operation by mutableStateOf(ServerManagementOperation.Idle)
        var message by mutableStateOf<ServerManagementDialogMessage?>(null)
        var clearedCalls = 0
        val outerSnackbarManager = AppSnackbarManager()

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(
                LocalAppDisplayLanguage provides AppDisplayLanguage.English,
                LocalAppSnackbarManager provides outerSnackbarManager,
            ) {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (showDialog) {
                            ServerLoginDialog(
                                title = "Add Server",
                                initialServerUrl = "https://example.invalid",
                                initialServerName = "Demo",
                                operation = operation,
                                message = message,
                                confirmText = "Sign In",
                                onDismiss = { showDialog = false },
                                onDialogMessageCleared = {
                                    clearedCalls++
                                    message = null
                                },
                                onTestConnection = {},
                                onLogin = { _, _, _, _, _ -> },
                            )
                        }
                        AppSnackbarHost(
                            manager = outerSnackbarManager,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        assertNull(
            composeRule.onNodeWithText("Test connection")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.LiveRegion),
        )

        operation = ServerManagementOperation.TestingConnection
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
        composeRule.onNode(hasText("Testing connection…") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodes(
                hasLiveRegion(LiveRegionMode.Polite) and hasAnyAncestor(isDialog()),
                useUnmergedTree = true,
            )
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )

        operation = ServerManagementOperation.Idle
        message = ServerManagementDialogMessage(
            text = "Invalid credentials",
            type = ServerManagementDialogMessageType.Error,
        )
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
        composeRule.onNode(hasText("Invalid credentials") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        assertEquals(1, clearedCalls)
        assertNull(message)
        assertTrue(
            composeRule.onAllNodes(
                hasLiveRegion(LiveRegionMode.Assertive) and hasAnyAncestor(isDialog()),
                useUnmergedTree = true,
            )
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
        assertNull(
            composeRule.onNodeWithText("Test connection")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.LiveRegion),
        )

        // Closing the dialog must not leave or rebroadcast the error in the background window.
        showDialog = false
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Invalid credentials").assertDoesNotExist()
        assertFalse(runBlocking { outerSnackbarManager.dismissCurrent() })
    }
}

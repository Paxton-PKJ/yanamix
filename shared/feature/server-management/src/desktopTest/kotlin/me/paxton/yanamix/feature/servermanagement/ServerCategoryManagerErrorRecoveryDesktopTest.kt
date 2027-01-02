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
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import org.junit.Rule
import org.junit.Test

class ServerCategoryManagerErrorRecoveryDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun errorPhaseEmitsSnackbarInsideDialogWindowAndRetriesInPlaceWithoutLeakingToOuterHost() {
        var retryClicks = 0
        var dismissClicks = 0
        val outerSnackbarManager = AppSnackbarManager()
        var manager by mutableStateOf(
            ServerCategoryManagerUiState(
                serverId = ServerId("srv-1"),
                serverName = "Home Emby",
                phase = ServerCategoryManagerPhase.Error("Network unreachable"),
            ),
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalAppSnackbarManager provides outerSnackbarManager) {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        ServerCategoryManagerSheet(
                            manager = manager,
                            onVisibleChange = { _, _ -> },
                            onReorder = {},
                            onRetry = {
                                retryClicks += 1
                                manager = manager.copy(
                                    phase = ServerCategoryManagerPhase.Ready(
                                        categories = listOf(
                                            ServerLibraryCategory(
                                                library = LibrarySummary(
                                                    id = LibraryId("lib-movies"),
                                                    serverId = ServerId("srv-1"),
                                                    name = "Movies",
                                                ),
                                                visible = true,
                                            ),
                                        ),
                                    ),
                                )
                            },
                            onDismiss = { dismissClicks += 1 },
                        )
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

        // Error snackbar must render inside the dialog window, not behind it in the outer window.
        composeRule.onNode(hasText("Network unreachable") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        assertFalse(runBlocking { outerSnackbarManager.dismissCurrent() })

        // Both the in-place retry button and the snackbar retry action live inside the dialog window.
        val dialogRetryButtons = composeRule.onAllNodes(hasText("重试") and hasAnyAncestor(isDialog()))
        dialogRetryButtons.assertCountEquals(2)
        composeRule.onNodeWithText("关闭").assertIsDisplayed()

        // Click the snackbar's retry action inside the dialog window.
        dialogRetryButtons[1].performClick()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Movies").assertIsDisplayed()
        composeRule.onNodeWithText("Network unreachable").assertDoesNotExist()
        assertEquals(1, retryClicks)
        assertEquals(0, dismissClicks)
        assertFalse(runBlocking { outerSnackbarManager.dismissCurrent() })
    }

    @Test
    fun closingDialogWithErrorDoesNotRebroadcastInOuterSnackbarHost() {
        val outerSnackbarManager = AppSnackbarManager()
        var showDialog by mutableStateOf(true)
        val manager = ServerCategoryManagerUiState(
            serverId = ServerId("srv-1"),
            serverName = "Home Emby",
            phase = ServerCategoryManagerPhase.Error("Network unreachable"),
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalAppSnackbarManager provides outerSnackbarManager) {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (showDialog) {
                            ServerCategoryManagerSheet(
                                manager = manager,
                                onVisibleChange = { _, _ -> },
                                onReorder = {},
                                onRetry = {},
                                onDismiss = { showDialog = false },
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

        composeRule.onNode(hasText("Network unreachable") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()

        composeRule.onNode(hasText("关闭") and hasAnyAncestor(isDialog())).performClick()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Network unreachable").assertDoesNotExist()
        assertFalse(runBlocking { outerSnackbarManager.dismissCurrent() })
    }
}

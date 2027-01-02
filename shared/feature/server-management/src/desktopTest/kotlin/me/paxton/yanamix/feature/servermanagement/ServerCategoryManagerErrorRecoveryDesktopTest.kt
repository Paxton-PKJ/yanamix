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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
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
    fun errorPhaseEmitsSnackbarAndRetriesInPlaceWithoutClosingDialog() {
        var retryClicks = 0
        var dismissClicks = 0
        var manager by mutableStateOf(
            ServerCategoryManagerUiState(
                serverId = ServerId("srv-1"),
                serverName = "Home Emby",
                phase = ServerCategoryManagerPhase.Error("Network unreachable"),
            ),
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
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
                            manager = snackbarManager,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Network unreachable").assertIsDisplayed()
        val dialogRetryButton = composeRule.onNode(hasText("重试") and hasAnyAncestor(isDialog()))
        dialogRetryButton.assertIsDisplayed()
        composeRule.onNodeWithText("关闭").assertIsDisplayed()

        dialogRetryButton.performClick()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Movies").assertIsDisplayed()
        assertEquals(1, retryClicks)
        assertEquals(0, dismissClicks)
    }
}

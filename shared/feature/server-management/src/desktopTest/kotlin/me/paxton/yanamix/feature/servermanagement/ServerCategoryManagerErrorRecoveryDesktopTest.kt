package me.paxton.yanamix.feature.servermanagement

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibrarySummary
import org.junit.Rule
import org.junit.Test

class ServerCategoryManagerErrorRecoveryDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun errorPhaseRendersInlineErrorBannerAndRetriesInPlaceWithoutClosingDialog() {
        var retryClicks = 0
        var dismissClicks = 0
        var manager by mutableStateOf(
            ServerCategoryManagerUiState(
                serverId = ServerId("srv-1"),
                serverName = "Home Emby",
                phase = ServerCategoryManagerPhase.Error("Network unreachable"),
            ),
        )

        composeRule.setContent {
            MaterialTheme {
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
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Network unreachable").assertIsDisplayed()
        composeRule.onNodeWithText("重试").assertIsDisplayed()
        composeRule.onNodeWithText("关闭").assertIsDisplayed()

        val image = composeRule.onNode(isDialog()).captureToImage().toAwtImage()
        File("/tmp/server-category-manager-error.png").let { file ->
            file.parentFile?.mkdirs()
            ImageIO.write(image, "png", file)
        }

        composeRule.onNodeWithText("重试").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Movies").assertIsDisplayed()
        composeRule.onNodeWithText("Network unreachable").assertDoesNotExist()
        assertEquals(1, retryClicks)
        assertEquals(0, dismissClicks)
    }
}

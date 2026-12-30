package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import org.junit.Rule
import org.junit.Test

class ServerLocaleLayoutDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun serverCardMetadataRowDisplaysAuthStateAndLastPlayedWithoutOverlap() {
        val englishStrings = ServerCardStatusStrings(
            aggregation = "Aggregate",
            pinned = "Pinned",
            showUsername = "Show username",
            showLastPlayed = "Show last watched",
            signedOut = "Signed out",
            loginExpired = "Login expired",
            lastPlayedDays = { days -> "$days days ago" },
            movies = "Movie count",
            series = "Series count",
            type = { "Emby" },
            alternateLines = { "$it alternate lines" },
        )
        val loggedInServer = ServerProfile(
            id = ServerId("srv-1"),
            name = "Home Emby",
            baseUrl = "https://emby.example.test",
            type = ServerType.Emby,
            loggedIn = true,
        )
        val details = ServerCardDetails(
            username = ServerCardFieldState.Ready("long.username.account"),
            lastPlayedDate = ServerCardFieldState.Ready(Clock.System.now() - 125.days),
        )

        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(ServerListInformationColumnWidth + 32.dp).padding(16.dp)) {
                    Column(
                        modifier = Modifier.width(ServerListInformationColumnWidth),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.testTag("metadata-active")) {
                            ServerCardMetadataRow(
                                server = loggedInServer,
                                details = details,
                                blocked = false,
                                usernameVisible = true,
                                lastPlayedVisible = true,
                                strings = englishStrings,
                            )
                        }
                        Box(Modifier.testTag("metadata-expired")) {
                            ServerCardMetadataRow(
                                server = loggedInServer,
                                details = details,
                                blocked = true,
                                usernameVisible = true,
                                lastPlayedVisible = true,
                                strings = englishStrings,
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val activeRowBounds = composeRule.onNodeWithTag("metadata-active").getUnclippedBoundsInRoot()
        val lastPlayedBounds = composeRule.onAllNodesWithText("125 days ago")[0]
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            lastPlayedBounds.right <= activeRowBounds.right,
            "lastPlayed must stay within widened information column bounds: $lastPlayedBounds vs $activeRowBounds",
        )
        composeRule.onNodeWithText("Login expired").assertIsDisplayed()
        maybeSaveScreenshot("server-card-metadata-row.png")
    }

    @Test
    fun loginDialogPortFieldGrowsBeyond104dpOnDesktop() {
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Box(Modifier.width(720.dp)) {
                    ServerLoginDialog(
                        title = "Add Server",
                        initialServerUrl = "https://example.test:8096",
                        initialServerName = "Home",
                        operation = ServerManagementOperation.Idle,
                        message = null,
                        confirmText = "Sign in",
                        onDismiss = {},
                        onDialogMessageCleared = {},
                        onTestConnection = {},
                        onLogin = { _, _, _, _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val portBounds = composeRule.onNodeWithText("端口").getUnclippedBoundsInRoot()
        val addressBounds = composeRule.onNodeWithText("服务器地址").getUnclippedBoundsInRoot()
        assertTrue(
            portBounds.left > addressBounds.right,
            "Port field must not overlap address field: address=$addressBounds port=$portBounds",
        )
        maybeSaveScreenshot("server-login-dialog-port.png", dialogTitle = "Add Server")
    }

    private fun maybeSaveScreenshot(fileName: String, dialogTitle: String? = null) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val targetNode = if (dialogTitle != null) {
            composeRule.onNode(isRoot() and hasAnyDescendant(hasText(dialogTitle)))
        } else {
            composeRule.onRoot()
        }
        val image = targetNode.captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}

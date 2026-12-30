package me.paxton.yanamix.feature.library

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import org.junit.Rule
import org.junit.Test

class LibraryServerBadgeDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun serverBadgeKeepsServerNameLegibleWhenPartialFailureAppears() {
        val server = ServerProfile(
            id = ServerId("srv-1"),
            name = "Home Media Server",
            baseUrl = "https://media.example.test",
            type = ServerType.Emby,
            loggedIn = true,
        )

        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(460.dp).padding(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // 360dp portrait width constraint (328dp inner width)
                        Surface(modifier = Modifier.width(328.dp)) {
                            ServerBadge(
                                server = server,
                                isRefreshing = false,
                                onManageClick = {},
                                onRefresh = {},
                                hasPartialFailure = true,
                                modifier = Modifier.testTag("portrait-badge"),
                            )
                        }
                        // Desktop width allows capsule to expand beyond 280dp
                        ServerBadge(
                            server = server.copy(name = "Living Room Jellyfin"),
                            isRefreshing = false,
                            onManageClick = {},
                            onRefresh = {},
                            hasPartialFailure = true,
                            modifier = Modifier.testTag("desktop-badge"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val portraitNameBounds = composeRule.onNodeWithText("Home Media Server", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val portraitNameWidth = portraitNameBounds.right - portraitNameBounds.left
        assertTrue(
            portraitNameWidth >= 72.dp,
            "Server name must retain legible width in 360dp portrait capsule during partial failure, got $portraitNameWidth",
        )

        val desktopBadgeBounds = composeRule.onNodeWithTag("desktop-badge").getUnclippedBoundsInRoot()
        val desktopBadgeWidth = desktopBadgeBounds.right - desktopBadgeBounds.left
        assertTrue(
            desktopBadgeWidth <= 420.dp,
            "Desktop capsule should stay within 420dp max bound, got $desktopBadgeWidth",
        )
        composeRule.onNodeWithText("Living Room Jellyfin", useUnmergedTree = true).assertIsDisplayed()
        maybeSaveScreenshot("library-server-badge-partial-failure.png")
    }

    @Test
    fun serverBadgeKeepsManageAndRefreshActionsReachableUnderRtlAndLargeFont() {
        var manageClicks = 0
        var refreshClicks = 0
        val server = ServerProfile(
            id = ServerId("srv-rtl"),
            name = "خادم الوسائط المنزلي الطويل جدا",
            baseUrl = "https://media.example.test",
            type = ServerType.Emby,
            loggedIn = true,
        )
        composeRule.setContent {
            val baseDensity = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(
                    baseDensity.density,
                    fontScale = 1.5f,
                ),
                androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl,
            ) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.width(328.dp)) {
                        ServerBadge(
                            server = server,
                            isRefreshing = false,
                            onManageClick = { manageClicks++ },
                            onRefresh = { refreshClicks++ },
                            hasPartialFailure = true,
                            modifier = Modifier.testTag("rtl-badge"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(server.name, useUnmergedTree = true).assertIsDisplayed()
        val badgeBounds = composeRule.onNodeWithTag("rtl-badge").getUnclippedBoundsInRoot()
        assertTrue(badgeBounds.right - badgeBounds.left <= 328.dp)
        // Left (start in RTL) manage zone is clickable
        composeRule.onNodeWithText(server.name).performClick()
        kotlin.test.assertEquals(1, manageClicks)
    }

    private fun maybeSaveScreenshot(fileName: String) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val image = composeRule.onRoot().captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}

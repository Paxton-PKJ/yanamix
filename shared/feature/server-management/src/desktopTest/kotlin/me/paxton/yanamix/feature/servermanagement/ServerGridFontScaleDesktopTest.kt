package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import org.junit.Rule
import org.junit.Test

class ServerGridFontScaleDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testIconStrings = ServerManagementIconStrings(
        iconManagement = "Icon Management",
        customIcon = "Custom Icon",
        editTags = "Edit Tags",
        switchToLeadingIconPresentation = "Leading Icon",
        switchToBackgroundIconPresentation = "Background Icon",
        manageLibraries = "Manage Libraries",
        aggregationManagement = "Aggregation",
    )

    private val testPinStrings = ServerSidebarPinStrings(pinToSidebar = "Pin to sidebar")

    private val serverA = ServerProfile(
        id = ServerId("grid-a"),
        name = "Home Media",
        baseUrl = "https://home.example.test",
        type = ServerType.Emby,
        serverVersion = "4.8.11.0",
        loggedIn = true,
        participatesInAggregation = true,
        customTags = listOf("4K", "HDR"),
    )

    private val serverB = ServerProfile(
        id = ServerId("grid-b"),
        name = "Backup Node",
        baseUrl = "https://backup.example.test",
        type = ServerType.Jellyfin,
        serverVersion = "10.10.7",
        loggedIn = true,
        customTags = listOf("Anime"),
    )

    private val detailsA = ServerCardDetails(
        username = ServerCardFieldState.Ready("alice"),
        lastPlayedDate = ServerCardFieldState.Ready(Clock.System.now() - 2.days),
        collectionCounts = ServerCardFieldState.Ready(
            ServerCardCollectionCounts(movieCount = 42, seriesCount = 15),
        ),
    )

    private val detailsB = ServerCardDetails(
        username = ServerCardFieldState.Ready("bob"),
        lastPlayedDate = ServerCardFieldState.Ready(Clock.System.now() - 5.days),
        collectionCounts = ServerCardFieldState.Ready(
            ServerCardCollectionCounts(movieCount = 99, seriesCount = 7),
        ),
    )

    @Test
    fun gridCardsKeep160dpUniformBaselineAtDefaultFontScale() {
        renderGridCards(fontScale = 1.0f)

        val cardA = composeRule.onNodeWithTag("grid-card-a").getUnclippedBoundsInRoot()
        val cardB = composeRule.onNodeWithTag("grid-card-b").getUnclippedBoundsInRoot()
        assertEquals(cardA.bottom - cardA.top, cardB.bottom - cardB.top)
        assertEquals(ServerGridCardHeight, serverGridCardHeight(1.0f))
        // YanamixCard adds vertical content padding (spacingS * 2 = 16dp) around the 160dp inner box.
        assertEquals(ServerGridCardHeight + 16.dp, cardA.bottom - cardA.top)
    }

    @Test
    fun gridCardsScaleToUniformTallerHeightWithoutClippingAt200PercentFontScale() {
        renderGridCards(fontScale = 2.0f)

        val cardA = composeRule.onNodeWithTag("grid-card-a").getUnclippedBoundsInRoot()
        val cardB = composeRule.onNodeWithTag("grid-card-b").getUnclippedBoundsInRoot()
        val heightA = cardA.bottom - cardA.top
        val heightB = cardB.bottom - cardB.top

        assertEquals(heightA, heightB, "Grid cards must maintain uniform height at 200% font scale")
        assertTrue(
            heightA >= ServerGridCardHeight * 2f,
            "Grid card height must scale at 200% font scale, got $heightA",
        )

        val titleBounds = composeRule.onNodeWithText("Home Media", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val countBounds = composeRule.onNodeWithText("42", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            titleBounds.top >= cardA.top && countBounds.bottom <= cardA.bottom,
            "Title and collection counts must fit inside scaled grid card: card=$cardA title=$titleBounds counts=$countBounds",
        )
        assertTrue(
            countBounds.top >= titleBounds.bottom,
            "Collection counts must sit below identity without overlap: title=$titleBounds counts=$countBounds",
        )
        maybeSaveScreenshot("server-grid-font-scale-2x.png")
    }

    private fun renderGridCards(fontScale: Float) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.width(680.dp).padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ServerCardItem(
                                server = serverA,
                                displayMode = ServerDisplayMode.Grid,
                                isActive = true,
                                onEdit = {},
                                onClick = {},
                                onDeleteRequested = {},
                                onPickServerIcon = {},
                                onManageCategories = {},
                                onEditTags = {},
                                onRefresh = {},
                                canMoveBackward = false,
                                canMoveForward = true,
                                moveBackwardLabel = "Move earlier",
                                moveForwardLabel = "Move later",
                                onMoveBackward = {},
                                onMoveForward = {},
                                pinnedToSidebar = false,
                                pinUpdateInProgress = false,
                                onPinnedToSidebarChanged = {},
                                details = detailsA,
                                usernameVisible = true,
                                usernameVisibilityEnabled = true,
                                onUsernameVisibleChanged = {},
                                lastPlayedVisible = true,
                                lastPlayedVisibilityEnabled = true,
                                onLastPlayedVisibleChanged = {},
                                iconPresentation = ServerIconPresentation.Leading,
                                iconStrings = testIconStrings,
                                sidebarPinStrings = testPinStrings,
                                blocked = false,
                                modifier = Modifier.weight(1f).testTag("grid-card-a"),
                            )
                            ServerCardItem(
                                server = serverB,
                                displayMode = ServerDisplayMode.Grid,
                                isActive = false,
                                onEdit = {},
                                onClick = {},
                                onDeleteRequested = {},
                                onPickServerIcon = {},
                                onManageCategories = {},
                                onEditTags = {},
                                onRefresh = {},
                                canMoveBackward = true,
                                canMoveForward = false,
                                moveBackwardLabel = "Move earlier",
                                moveForwardLabel = "Move later",
                                onMoveBackward = {},
                                onMoveForward = {},
                                pinnedToSidebar = false,
                                pinUpdateInProgress = false,
                                onPinnedToSidebarChanged = {},
                                details = detailsB,
                                usernameVisible = true,
                                usernameVisibilityEnabled = true,
                                onUsernameVisibleChanged = {},
                                lastPlayedVisible = true,
                                lastPlayedVisibilityEnabled = true,
                                onLastPlayedVisibleChanged = {},
                                iconPresentation = ServerIconPresentation.Leading,
                                iconStrings = testIconStrings,
                                sidebarPinStrings = testPinStrings,
                                blocked = false,
                                modifier = Modifier.weight(1f).testTag("grid-card-b"),
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun maybeSaveScreenshot(fileName: String) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val image = composeRule.onRoot().captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}

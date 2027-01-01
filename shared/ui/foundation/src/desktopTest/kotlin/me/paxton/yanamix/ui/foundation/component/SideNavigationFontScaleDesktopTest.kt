package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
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
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import org.junit.Rule
import org.junit.Test

class SideNavigationFontScaleDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sideNavigationActionSurfacePreserves56dpAnd48dpAtDefaultFontScale() {
        val singleLineItem = YanamixNavigationItem(
            id = "library",
            label = "Library",
            icon = Icons.Filled.Home,
            selected = true,
            placement = YanamixNavigationPlacement.Main,
        )
        val twoLineItem = YanamixNavigationItem(
            id = "settings",
            label = "Settings",
            icon = Icons.Filled.Settings,
            selected = false,
            enabled = false,
            disabledLabel = "Unavailable",
            placement = YanamixNavigationPlacement.Bottom,
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.0f)) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.size(width = 260.dp, height = 300.dp)) {
                        Column {
                            SideNavigationActionSurface(
                                selected = true,
                                enabled = true,
                                contentDescription = "Library",
                                onClick = {},
                                currentWidth = SideNavigationExpandedWidth,
                                itemHeight = 56.dp,
                                labelAlpha = 1f,
                                contentOverlap = 0.dp,
                                modifier = Modifier.testTag("expanded-single"),
                                label = { NavigationItemLabel(singleLineItem, singleLine = true) },
                                icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                            )
                            SideNavigationActionSurface(
                                selected = false,
                                enabled = false,
                                contentDescription = "Settings",
                                onClick = {},
                                currentWidth = SideNavigationExpandedWidth,
                                itemHeight = 56.dp,
                                labelAlpha = 1f,
                                contentOverlap = 0.dp,
                                modifier = Modifier.testTag("expanded-two-line"),
                                label = { NavigationItemLabel(twoLineItem, singleLine = true) },
                                icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                            )
                            SideNavigationActionSurface(
                                selected = false,
                                enabled = true,
                                contentDescription = "Collapsed",
                                onClick = {},
                                currentWidth = 80.dp,
                                itemHeight = 48.dp,
                                labelAlpha = 0f,
                                contentOverlap = 0.dp,
                                modifier = Modifier.testTag("collapsed-single"),
                                label = { NavigationItemLabel(singleLineItem, singleLine = true) },
                                icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val expandedSingle = composeRule.onNodeWithTag("expanded-single").getUnclippedBoundsInRoot()
        val expandedTwoLine = composeRule.onNodeWithTag("expanded-two-line").getUnclippedBoundsInRoot()
        val collapsedSingle = composeRule.onNodeWithTag("collapsed-single").getUnclippedBoundsInRoot()

        assertEquals(56.dp, expandedSingle.bottom - expandedSingle.top)
        assertEquals(56.dp, expandedTwoLine.bottom - expandedTwoLine.top)
        assertEquals(48.dp, collapsedSingle.bottom - collapsedSingle.top)
    }

    @Test
    fun sideNavigationActionSurfaceExpandsWithoutClippingAt200PercentFontScale() {
        val singleLineItem = YanamixNavigationItem(
            id = "library",
            label = "Library",
            icon = Icons.Filled.Home,
            selected = true,
            placement = YanamixNavigationPlacement.Main,
        )
        val twoLineItem = YanamixNavigationItem(
            id = "settings",
            label = "Settings",
            icon = Icons.Filled.Settings,
            selected = false,
            enabled = false,
            disabledLabel = "Offline",
            placement = YanamixNavigationPlacement.Bottom,
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.size(width = 280.dp, height = 320.dp)) {
                        Column {
                            SideNavigationActionSurface(
                                selected = true,
                                enabled = true,
                                contentDescription = "Library",
                                onClick = {},
                                currentWidth = SideNavigationExpandedMaxWidth,
                                itemHeight = 56.dp,
                                labelAlpha = 1f,
                                contentOverlap = 0.dp,
                                modifier = Modifier.testTag("scaled-single"),
                                label = { NavigationItemLabel(singleLineItem, singleLine = true) },
                                icon = {
                                    Icon(
                                        Icons.Filled.Home,
                                        contentDescription = null,
                                        modifier = Modifier.testTag("scaled-single-icon"),
                                    )
                                },
                            )
                            SideNavigationActionSurface(
                                selected = false,
                                enabled = false,
                                contentDescription = "Settings",
                                onClick = {},
                                currentWidth = SideNavigationExpandedMaxWidth,
                                itemHeight = 56.dp,
                                labelAlpha = 1f,
                                contentOverlap = 0.dp,
                                modifier = Modifier.testTag("scaled-two-line"),
                                label = { NavigationItemLabel(twoLineItem, singleLine = true) },
                                icon = {
                                    Icon(
                                        Icons.Filled.Settings,
                                        contentDescription = null,
                                        modifier = Modifier.testTag("scaled-two-line-icon"),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val singleRow = composeRule.onNodeWithTag("scaled-single").getUnclippedBoundsInRoot()
        val singleLabel = composeRule.onNodeWithText("Library", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val twoLineRow = composeRule.onNodeWithTag("scaled-two-line").getUnclippedBoundsInRoot()
        val twoLineTitle = composeRule.onNodeWithText("Settings", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val twoLineSubtitle = composeRule.onNodeWithText("Offline", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val twoLineIcon = composeRule.onNodeWithTag("scaled-two-line-icon", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        assertTrue(
            singleLabel.top >= singleRow.top && singleLabel.bottom <= singleRow.bottom,
            "Single-line label must fit vertically inside row at 200% font scale: row=$singleRow label=$singleLabel",
        )
        assertTrue(
            twoLineRow.bottom - twoLineRow.top > 56.dp,
            "Two-line navigation row must grow past 56dp at 200% font scale, got ${twoLineRow.bottom - twoLineRow.top}",
        )
        assertTrue(
            twoLineTitle.top >= twoLineRow.top && twoLineSubtitle.bottom <= twoLineRow.bottom,
            "Two-line labels must not be clipped vertically: row=$twoLineRow title=$twoLineTitle subtitle=$twoLineSubtitle",
        )
        val rowCenterY = (twoLineRow.top.value + twoLineRow.bottom.value) / 2f
        val iconCenterY = (twoLineIcon.top.value + twoLineIcon.bottom.value) / 2f
        assertTrue(
            abs(rowCenterY - iconCenterY) <= 2f,
            "Leading icon must remain vertically centered when row expands: rowCenterY=$rowCenterY iconCenterY=$iconCenterY",
        )
        maybeSaveScreenshot("side-navigation-font-scale-2x.png")
    }

    private fun maybeSaveScreenshot(fileName: String) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val image = composeRule.onRoot().captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}

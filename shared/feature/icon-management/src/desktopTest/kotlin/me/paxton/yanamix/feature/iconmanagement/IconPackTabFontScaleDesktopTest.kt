package me.paxton.yanamix.feature.iconmanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackId
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import org.junit.Rule
import org.junit.Test

class IconPackTabFontScaleDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun iconPackTabsPreserve58dpAnd220dpBaselineAt1xFontScale() {
        renderScreen(fontScale = 1.0f)

        val tab = composeRule.onNodeWithTag(iconPackTabTestTag("pack-a")).getUnclippedBoundsInRoot()
        assertEquals(IconPackTabHeight, tab.bottom - tab.top)
        assertEquals(IconPackTabMinWidth, tab.right - tab.left)
    }

    @Test
    fun iconPackTabsGrowVerticallyWithoutClippingAndSupportDragReorderAt2xFontScale() {
        val commits = mutableListOf<List<IconPackId>>()
        renderScreen(fontScale = 2.0f, onReorderPacks = { commits += it })

        val strip = composeRule.onNodeWithTag(IconPackTabStripTestTag).getUnclippedBoundsInRoot()
        val tabA = composeRule.onNodeWithTag(iconPackTabTestTag("pack-a")).getUnclippedBoundsInRoot()
        val labelA = composeRule.onNodeWithText("Media Icons", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertTrue(
            tabA.bottom - tabA.top > IconPackTabHeight,
            "IconPackTab must grow vertically past 58dp at 200% font scale, got ${tabA.bottom - tabA.top}",
        )
        assertTrue(
            tabA.top - strip.top >= 4.dp,
            "IconPackTabStrip must preserve top shadow room at 200% font scale: strip=$strip tab=$tabA",
        )
        assertTrue(
            labelA.top >= tabA.top && labelA.bottom <= tabA.bottom,
            "Tab titleMedium label must fit vertically inside tab at 200% font scale: tab=$tabA label=$labelA",
        )
        maybeSaveScreenshot("icon-pack-tabs-font-scale-2x.png")

        // Verify drag-to-reorder still commits reordered packs at 200% font scale.
        val tabNode = composeRule.onNodeWithTag(iconPackTabTestTag("pack-a"))
        tabNode.performTouchInput {
            down(center)
            repeat(40) { moveTo(center) }
            moveBy(Offset(12f, 0f))
        }
        composeRule.waitForIdle()
        repeat(8) {
            tabNode.performTouchInput { repeat(5) { moveBy(Offset(12f, 0f)) } }
            composeRule.waitForIdle()
        }
        tabNode.performTouchInput { up() }
        composeRule.waitForIdle()

        assertEquals(listOf(listOf(IconPackId("pack-b"), IconPackId("pack-a"))), commits)
    }

    private fun renderScreen(
        fontScale: Float,
        onReorderPacks: (List<IconPackId>) -> Unit = {},
    ) {
        val state = IconManagementUiState.Content(
            packs = listOf(
                IconPack(
                    id = IconPackId("pack-a"),
                    sourceUrl = "https://example.test/a.json",
                    name = "Media Icons",
                    description = null,
                    icons = emptyList(),
                ),
                IconPack(
                    id = IconPackId("pack-b"),
                    sourceUrl = "https://example.test/b.json",
                    name = "Server Icons",
                    description = null,
                    icons = emptyList(),
                ),
            ),
            selectedPackId = "pack-b",
        )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Box(modifier = Modifier.width(800.dp).height(480.dp)) {
                        IconManagementScreen(
                            mode = IconManagementMode.ManageOnly,
                            state = state,
                            onRetry = {},
                            onBack = {},
                            onUpdatePack = {},
                            onDeleteSelectedPack = {},
                            onSelectPack = {},
                            onReorderPacks = onReorderPacks,
                            onQueryChange = {},
                            onPickIcon = {},
                            onVisibleIconsChanged = { _, _ -> },
                        )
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

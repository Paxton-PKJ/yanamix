package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import org.junit.Rule
import org.junit.Test

class YanamixWindowChromeDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun allFourCaptionStatesRenderSemanticsInvokeCallbacksAndReportBounds() {
        var isMaximized by mutableStateOf(false)
        var minimizeClicks = 0
        var toggleMaximizeClicks = 0
        var closeClicks = 0
        var reportedSceneSize = 0 to 0
        var reportedBounds: List<YanamixWindowControlBounds> = emptyList()

        composeRule.setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                Surface(modifier = Modifier.size(width = 400.dp, height = 80.dp)) {
                    YanamixDesktopWindowControlsOverlay(
                        isMaximized = isMaximized,
                        onMinimize = { minimizeClicks++ },
                        onToggleMaximize = { toggleMaximizeClicks++ },
                        onClose = { closeClicks++ },
                        onSceneSizeChanged = { widthPx, heightPx ->
                            reportedSceneSize = widthPx to heightPx
                        },
                        onButtonBoundsChanged = { bounds ->
                            reportedBounds = bounds
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val buttonRoleMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

        composeRule.onNodeWithContentDescription(MinimizeDescription)
            .assertIsDisplayed()
            .assert(buttonRoleMatcher)
            .performClick()
        composeRule.onNodeWithContentDescription(MaximizeDescription)
            .assertIsDisplayed()
            .assert(buttonRoleMatcher)
            .performClick()
        composeRule.onNodeWithContentDescription(RestoreDescription)
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(CloseDescription)
            .assertIsDisplayed()
            .assert(buttonRoleMatcher)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, minimizeClicks)
        assertEquals(1, toggleMaximizeClicks)
        assertEquals(1, closeClicks)

        assertTrue(reportedSceneSize.first > 0, "Expected positive scene width, got $reportedSceneSize")
        assertTrue(reportedSceneSize.second > 0, "Expected positive scene height, got $reportedSceneSize")
        assertEquals(3, reportedBounds.size, "Expected 3 reported caption button bounds")
        val sortedBounds = reportedBounds.sortedBy { it.left }
        sortedBounds.forEach { bounds ->
            assertTrue(bounds.right > bounds.left, "Expected non-empty width for $bounds")
            assertTrue(bounds.bottom > bounds.top, "Expected non-empty height for $bounds")
        }
        assertTrue(
            sortedBounds[0].right <= sortedBounds[1].left + 0.5f &&
                sortedBounds[1].right <= sortedBounds[2].left + 0.5f,
            "Caption buttons should be laid out left-to-right without overlap: $sortedBounds",
        )

        isMaximized = true
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(MaximizeDescription)
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(RestoreDescription)
            .assertIsDisplayed()
            .assert(buttonRoleMatcher)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, toggleMaximizeClicks)
    }

    @Test
    fun vectorCaptionIconsRenderVisiblePixelsAcrossThemesAndDpiScales() {
        val dpiScales = listOf(1.0f, 1.25f, 1.5f, 2.0f)
        val themes = listOf(
            "light" to lightColorScheme(),
            "dark" to darkColorScheme(),
        )

        var currentScale by mutableStateOf(1.0f)
        var currentTheme by mutableStateOf(themes.first().second)
        var isMaximized by mutableStateOf(false)
        var reportedBounds: List<YanamixWindowControlBounds> = emptyList()

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = currentScale)) {
                MaterialTheme(colorScheme = currentTheme) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .size(width = 200.dp, height = 40.dp)
                            .testTag(OverlayHostTag),
                    ) {
                        Box {
                            YanamixDesktopWindowControlsOverlay(
                                isMaximized = isMaximized,
                                onMinimize = {},
                                onToggleMaximize = {},
                                onClose = {},
                                onButtonBoundsChanged = { reportedBounds = it },
                            )
                        }
                    }
                }
            }
        }

        for ((themeName, scheme) in themes) {
            currentTheme = scheme
            val bgArgb = scheme.surface.toArgb()

            for (scale in dpiScales) {
                currentScale = scale

                isMaximized = false
                composeRule.waitForIdle()
                val floatingImage = composeRule.onNodeWithTag(OverlayHostTag).captureToImage().toAwtImage()
                val floatingBounds = reportedBounds.sortedBy { it.left }
                assertEquals(3, floatingBounds.size, "Expected 3 button bounds at $themeName scale=$scale")

                val minInkFloating = countForegroundPixels(floatingImage, floatingBounds[0], bgArgb)
                val maxInkFloating = countForegroundPixels(floatingImage, floatingBounds[1], bgArgb)
                val closeInkFloating = countForegroundPixels(floatingImage, floatingBounds[2], bgArgb)

                assertTrue(minInkFloating > 0, "Minimize icon drew no pixels ($themeName, scale=$scale)")
                assertTrue(maxInkFloating > 0, "Maximize icon drew no pixels ($themeName, scale=$scale)")
                assertTrue(closeInkFloating > 0, "Close icon drew no pixels ($themeName, scale=$scale)")

                isMaximized = true
                composeRule.waitForIdle()
                val maximizedImage = composeRule.onNodeWithTag(OverlayHostTag).captureToImage().toAwtImage()
                val maximizedBounds = reportedBounds.sortedBy { it.left }
                val restoreInk = countForegroundPixels(maximizedImage, maximizedBounds[1], bgArgb)
                assertTrue(restoreInk > 0, "Restore icon drew no pixels ($themeName, scale=$scale)")

                val middleRegionDiff = countDifferingPixels(floatingImage, maximizedImage, maximizedBounds[1])
                assertNotEquals(
                    0,
                    middleRegionDiff,
                    "Maximize and Restore vector icons should render distinct geometry ($themeName, scale=$scale)",
                )
            }
        }
    }

    private fun countForegroundPixels(
        image: BufferedImage,
        bounds: YanamixWindowControlBounds,
        backgroundArgb: Int,
    ): Int {
        val xStart = bounds.left.toInt().coerceIn(0, image.width - 1)
        val xEnd = bounds.right.toInt().coerceIn(xStart, image.width)
        val yStart = bounds.top.toInt().coerceIn(0, image.height - 1)
        val yEnd = bounds.bottom.toInt().coerceIn(yStart, image.height)

        var count = 0
        for (y in yStart until yEnd) {
            for (x in xStart until xEnd) {
                if (colorDistance(image.getRGB(x, y), backgroundArgb) > 24) {
                    count++
                }
            }
        }
        return count
    }

    private fun countDifferingPixels(
        first: BufferedImage,
        second: BufferedImage,
        bounds: YanamixWindowControlBounds,
    ): Int {
        val width = minOf(first.width, second.width)
        val height = minOf(first.height, second.height)
        val xStart = bounds.left.toInt().coerceIn(0, width - 1)
        val xEnd = bounds.right.toInt().coerceIn(xStart, width)
        val yStart = bounds.top.toInt().coerceIn(0, height - 1)
        val yEnd = bounds.bottom.toInt().coerceIn(yStart, height)

        var diffs = 0
        for (y in yStart until yEnd) {
            for (x in xStart until xEnd) {
                if (colorDistance(first.getRGB(x, y), second.getRGB(x, y)) > 16) {
                    diffs++
                }
            }
        }
        return diffs
    }

    private fun colorDistance(a: Int, b: Int): Int {
        val dr = abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF))
        val dg = abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF))
        val db = abs((a and 0xFF) - (b and 0xFF))
        return dr + dg + db
    }

    private companion object {
        const val OverlayHostTag = "window-chrome-overlay-host"

        val MinimizeDescription: String
            get() = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.window_control_minimize)
        val MaximizeDescription: String
            get() = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.window_control_maximize)
        val RestoreDescription: String
            get() = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.window_control_restore)
        val CloseDescription: String
            get() = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.window_control_close)
    }
}

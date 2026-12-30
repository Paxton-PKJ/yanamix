package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight
import me.paxton.yanamix.ui.foundation.theme.rememberYanamixTypography
import org.junit.Rule
import org.junit.Test

class LayoutClippingAndTypographyDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun yanamixButtonsPreserveMinHeightAndExpandVerticallyWhenLabelsWrap() {
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(260.dp).padding(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            YanamixButton(
                                text = "Re-match",
                                onClick = {},
                                modifier = Modifier.weight(1f).testTag("short-btn"),
                            )
                            YanamixTonalButton(
                                text = "Pick manually from source",
                                onClick = {},
                                modifier = Modifier.weight(1f).testTag("wrapped-tonal-btn"),
                            )
                        }
                        YanamixTextButton(
                            text = "Configure advanced subtitle preferences",
                            onClick = {},
                            modifier = Modifier.width(120.dp).testTag("wrapped-text-btn"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val shortBounds = composeRule.onNodeWithTag("short-btn").getUnclippedBoundsInRoot()
        val wrappedTonalBounds = composeRule.onNodeWithTag("wrapped-tonal-btn").getUnclippedBoundsInRoot()
        val wrappedTextBounds = composeRule.onNodeWithTag("wrapped-text-btn").getUnclippedBoundsInRoot()

        assertTrue(
            shortBounds.bottom - shortBounds.top >= buttonMinHeight,
            "Single-line button must preserve 48dp minimum touch height, got ${shortBounds.bottom - shortBounds.top}",
        )
        assertTrue(
            wrappedTonalBounds.bottom - wrappedTonalBounds.top > buttonMinHeight,
            "Wrapped two-line tonal button should expand vertically beyond 48dp, got ${wrappedTonalBounds.bottom - wrappedTonalBounds.top}",
        )
        assertTrue(
            wrappedTextBounds.bottom - wrappedTextBounds.top > buttonMinHeight,
            "Wrapped text button should expand vertically beyond 48dp, got ${wrappedTextBounds.bottom - wrappedTextBounds.top}",
        )
        maybeSaveScreenshot("foundation-wrapped-buttons.png")
    }

    @Test
    fun expandedSideNavigationReservesWidthForLongLabelsAndSorting() {
        val longItemLabel = "Server Management"
        val extremeServerName = "Ultra Long Home Media Library Server Name 2026"
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.size(width = 360.dp, height = 420.dp)) {
                    Box {
                        SideNavigation(
                            items = listOf(
                                YanamixNavigationItem(
                                    id = "home",
                                    label = "Media Library",
                                    icon = Icons.Filled.Home,
                                    selected = true,
                                    placement = YanamixNavigationPlacement.Main,
                                ),
                                YanamixNavigationItem(
                                    id = "servers",
                                    label = longItemLabel,
                                    icon = Icons.Filled.Settings,
                                    selected = false,
                                    placement = YanamixNavigationPlacement.Bottom,
                                ),
                            ),
                            expanded = true,
                            backLabel = null,
                            onBack = null,
                            onExpandedChange = {},
                            onItemSelected = {},
                            contentOverlap = 24.dp,
                            sidebarServers = listOf(
                                YanamixNavigationServerItem(
                                    id = "srv-1",
                                    name = extremeServerName,
                                    icon = null,
                                    loggedIn = true,
                                    selected = false,
                                ),
                            ),
                            sidebarSorting = true,
                            modifier = Modifier.testTag("side-nav"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val navBounds = composeRule.onNodeWithTag("side-nav").getUnclippedBoundsInRoot()
        val navWidth = navBounds.right - navBounds.left
        assertTrue(
            navWidth > 220.dp && navWidth <= 280.dp,
            "Expanded sidebar should reserve extra width for long labels and sorting (220..280dp), got $navWidth",
        )
        composeRule.onNodeWithContentDescription(longItemLabel).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(extremeServerName).assertIsDisplayed()
        maybeSaveScreenshot("foundation-side-navigation-sorting.png")
    }

    @Test
    fun typographyFallbackRendersKoreanArabicThaiWithoutErrors() {
        composeRule.setContent {
            val koreanTypography = rememberYanamixTypography(
                localeLanguage = "ko",
                displayLanguage = AppDisplayLanguage.Korean,
            )
            assertEquals(
                androidx.compose.ui.text.font.FontFamily.SansSerif,
                koreanTypography.bodyLarge.fontFamily,
            )
            MaterialTheme(
                colorScheme = DarkColorScheme,
                typography = koreanTypography,
            ) {
                Surface(modifier = Modifier.width(360.dp).padding(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(text = "繁體中文 · 简体中文 · English", style = MaterialTheme.typography.titleMedium)
                        Text(text = "한국어 · 미디어 라이브러리 재생", style = MaterialTheme.typography.bodyLarge)
                        Text(text = "العربية · مكتبة الوسائط", style = MaterialTheme.typography.bodyLarge)
                        Text(text = "ภาษาไทย · คลังสื่อ", style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        maybeSaveScreenshot("foundation-typography-fallback.png")
    }

    private fun maybeSaveScreenshot(fileName: String) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val image = composeRule.onRoot().captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}

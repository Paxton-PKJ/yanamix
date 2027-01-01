package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.LightColorScheme
import me.paxton.yanamix.ui.foundation.theme.MinNonTextContrastRatio
import me.paxton.yanamix.ui.foundation.theme.MinReadableContrastRatio
import me.paxton.yanamix.ui.foundation.theme.contrastRatio
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.resolveAppString
import androidx.compose.runtime.CompositionLocalProvider

@OptIn(ExperimentalTestApi::class)
class AppBannerDesktopTest {
    @Test
    fun bannerColorsMeetWcagContrastAcrossLightDarkAndAmoledSchemes() {
        val amoledScheme = DarkColorScheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceContainerHigh = Color(0xFF141414),
        )
        val schemes = listOf("Light" to LightColorScheme, "Dark" to DarkColorScheme, "AMOLED" to amoledScheme)
        for ((schemeName, scheme) in schemes) {
            for (severity in AppBannerSeverity.entries) {
                val colors = resolveAppBannerColors(severity, scheme)
                val textRatio = contrastRatio(colors.contentColor, colors.containerColor)
                val iconRatio = contrastRatio(colors.iconColor, colors.containerColor)
                assertTrue(
                    textRatio >= MinReadableContrastRatio,
                    "$schemeName/$severity text contrast $textRatio < $MinReadableContrastRatio",
                )
                assertTrue(
                    iconRatio >= MinNonTextContrastRatio,
                    "$schemeName/$severity icon contrast $iconRatio < $MinNonTextContrastRatio",
                )
            }
        }
    }

    @Test
    fun errorBannerExposesAlertLiveRegionAndInvokesRetryAndDismiss() = runComposeUiTest {
        var retryClicks = 0
        var dismissClicks = 0
        val retryLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.common_retry)
        val dismissLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.common_dismiss)

        setContent {
            CompositionLocalProvider(LocalAppDisplayLanguage provides AppDisplayLanguage.English) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.width(360.dp).padding(16.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            AppBanner(
                                message = "Failed to load danmaku comments.",
                                severity = AppBannerSeverity.Error,
                                onRetry = { retryClicks++ },
                                onDismiss = { dismissClicks++ },
                            )
                            AppBanner(
                                message = "Font import warning.",
                                severity = AppBannerSeverity.Warning,
                            )
                        }
                    }
                }
            }
        }
        waitForIdle()

        onNodeWithText("Failed to load danmaku comments.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        onNodeWithText("Font import warning.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        onNodeWithText(retryLabel).assertIsDisplayed().performClick()
        onNodeWithText(dismissLabel).assertIsDisplayed().performClick()
        assertEquals(1, retryClicks)
        assertEquals(1, dismissClicks)

        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR")
        if (dir != null) {
            val image = onRoot().captureToImage().toAwtImage()
            val output = File(dir, "app-banner-variants.png")
            output.parentFile?.mkdirs()
            assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
        }
    }
}

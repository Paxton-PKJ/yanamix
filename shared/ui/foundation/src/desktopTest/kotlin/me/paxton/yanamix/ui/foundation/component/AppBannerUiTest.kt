package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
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
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.LightColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme

@OptIn(ExperimentalTestApi::class)
class AppBannerUiTest {

    @Test
    fun rendersAllSeveritiesWithLiveRegionsAndCallbacksInDarkAndLightThemes() = runComposeUiTest {
        var actionClicks = 0
        var secondaryClicks = 0
        var dismissClicks = 0

        setContent {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.width(520.dp)) {
                YanamixTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AppBanner(
                                message = "Dark info notice",
                                severity = AppBannerSeverity.Info,
                            )
                            AppBanner(
                                message = "Dark success notice",
                                severity = AppBannerSeverity.Success,
                            )
                            AppBanner(
                                message = "Dark warning notice",
                                severity = AppBannerSeverity.Warning,
                                density = AppBannerDensity.Compact,
                            )
                            AppBanner(
                                message = "Dark error notice",
                                severity = AppBannerSeverity.Error,
                                actionLabel = "Retry",
                                onAction = { actionClicks++ },
                                secondaryActionLabel = "Discard",
                                onSecondaryAction = { secondaryClicks++ },
                                onDismiss = { dismissClicks++ },
                                dismissContentDescription = "Dismiss dark error",
                            )
                        }
                    }
                }
                YanamixTheme(colorScheme = LightColorScheme) {
                    Surface(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AppBanner(
                                message = "Light info notice",
                                severity = AppBannerSeverity.Info,
                                density = AppBannerDensity.Compact,
                            )
                            AppBanner(
                                message = "Light error notice",
                                severity = AppBannerSeverity.Error,
                            )
                        }
                    }
                }
            }
        }

        waitForIdle()

        onNodeWithText("Dark info notice")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        onNodeWithText("Dark success notice")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        onNodeWithText("Dark warning notice")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        onNodeWithText("Dark error notice")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        onNodeWithText("Light info notice").assertIsDisplayed()
        onNodeWithText("Light error notice")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        onNodeWithText("Retry").performClick()
        onNodeWithText("Discard").performClick()
        onNodeWithContentDescription("Dismiss dark error").performClick()
        waitForIdle()

        assertEquals(1, actionClicks)
        assertEquals(1, secondaryClicks)
        assertEquals(1, dismissClicks)

        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR")
        if (dir != null) {
            val image = onRoot().captureToImage().toAwtImage()
            val output = File(dir, "app-banner-light-dark.png")
            output.parentFile?.mkdirs()
            assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
        }
    }

    @Test
    fun localAppSnackbarManagerProvidesManagerToChildComposables() = runComposeUiTest {
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
                val manager = remember { AppSnackbarManager() }
                CompositionLocalProvider(LocalAppSnackbarManager provides manager) {
                    val provided = LocalAppSnackbarManager.current
                    LaunchedEffect(provided) {
                        provided?.show(
                            AppSnackbarMessage(
                                text = "Snackbar from LocalAppSnackbarManager",
                                severity = AppSnackbarSeverity.Warning,
                            ),
                        )
                    }
                    AppSnackbarHost(manager = manager)
                }
            }
        }

        waitForIdle()
        onNodeWithText("Snackbar from LocalAppSnackbarManager").assertIsDisplayed()
    }
}

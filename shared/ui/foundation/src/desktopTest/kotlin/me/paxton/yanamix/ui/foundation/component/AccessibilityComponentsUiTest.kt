package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.LightColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.semanticColors
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import me.paxton.yanamix.ui.strings.resolveAppString

@OptIn(ExperimentalTestApi::class)
class AccessibilityComponentsUiTest {

    private fun hasLiveRegion(mode: LiveRegionMode): SemanticsMatcher =
        SemanticsMatcher("liveRegion == $mode") { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) == mode
        }

    private fun countMatchingPixels(image: BufferedImage, expected: Color, tolerance: Int = 8): Int {
        val targetArgb = expected.toArgb()
        val tr = (targetArgb shr 16) and 0xFF
        val tg = (targetArgb shr 8) and 0xFF
        val tb = targetArgb and 0xFF
        var matches = 0
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val rgb = image.getRGB(x, y)
                val r = (rgb shr 16) and 0xFF
                val g = (rgb shr 8) and 0xFF
                val b = rgb and 0xFF
                if (abs(r - tr) <= tolerance && abs(g - tg) <= tolerance && abs(b - tb) <= tolerance) {
                    matches++
                }
            }
        }
        return matches
    }

    @Test
    fun toggleTagPreservesSwitchRoleAndTogglesCheckedAndUncheckedStates() = runComposeUiTest {
        var checked by mutableStateOf(false)
        var deleted by mutableStateOf(false)

        setContent {
            YanamixTheme(colorScheme = LightColorScheme) {
                YanamixToggleTag(
                    text = "spoiler",
                    badge = "TEXT",
                    checked = checked,
                    accented = false,
                    onCheckedChange = { checked = it },
                    onDelete = { deleted = true },
                    deleteContentDescription = "Delete spoiler",
                )
            }
        }

        val switchMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        onNode(switchMatcher).assertIsDisplayed().assertIsOff()
        onNodeWithText("spoiler").assertIsDisplayed()
        onNodeWithText("TEXT").assertIsDisplayed()

        onNode(switchMatcher).performClick()
        waitForIdle()
        assertEquals(true, checked)
        onNode(switchMatcher).assertIsOn()

        onNodeWithContentDescription("Delete spoiler").performClick()
        waitForIdle()
        assertEquals(true, deleted)
    }

    @Test
    fun severityBadgeRendersLabelWithoutDuplicatingSemantics() = runComposeUiTest {
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
                Column {
                    SeverityBadge(
                        label = "Warning",
                        icon = Icons.Filled.Warning,
                        color = MaterialTheme.colorScheme.semanticColors.warning,
                    )
                }
            }
        }

        onNodeWithText("Warning").assertIsDisplayed()
    }

    @Test
    fun appSnackbarHostDisplaysMessagesAcrossThemes() = runComposeUiTest {
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
                val manager = remember { AppSnackbarManager() }
                LaunchedEffect(manager) {
                    manager.show(
                        AppSnackbarMessage(
                            text = "Saved successfully",
                            severity = AppSnackbarSeverity.Success,
                        ),
                    )
                }
                AppSnackbarHost(manager = manager)
            }
        }

        waitForIdle()
        onNodeWithText("Saved successfully").assertIsDisplayed()
    }

    @Test
    fun appSnackbarHostRendersFocusRingsCloseControlAndDismissesOnEscape() = runComposeUiTest {
        val dismissLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.common_dismiss)
        val expectedRingColor = resolveSnackbarFocusRingColor(DarkColorScheme)

        setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                YanamixTheme(colorScheme = DarkColorScheme) {
                    val manager = remember { AppSnackbarManager() }
                    LaunchedEffect(manager) {
                        manager.show(
                            AppSnackbarMessage(
                                text = "Sync failed",
                                severity = AppSnackbarSeverity.Error,
                                actionLabel = "Retry",
                                duration = SnackbarDuration.Indefinite,
                            ),
                        )
                    }
                    AppSnackbarHost(manager = manager)
                }
            }
        }

        waitForIdle()
        onNodeWithText("Sync failed").assertIsDisplayed()

        val actionNode = onNodeWithText("Retry")
        val closeNode = onNodeWithContentDescription(dismissLabel)
        closeNode.assertIsDisplayed()
        val closeBounds = closeNode.getUnclippedBoundsInRoot()
        assertTrue(closeBounds.width >= 48.dp, "Close button width ${closeBounds.width} < 48.dp")
        assertTrue(closeBounds.height >= 48.dp, "Close button height ${closeBounds.height} < 48.dp")

        // Focus action button and verify yanamixFocusRing draws ring pixels.
        actionNode.requestFocus()
        waitForIdle()
        actionNode.assertIsFocused()
        val actionImage = actionNode.captureToImage().toAwtImage()
        assertTrue(
            countMatchingPixels(actionImage, expectedRingColor) > 0,
            "Focused snackbar action button should render yanamixFocusRing",
        )

        // Focus close button and verify yanamixFocusRing draws ring pixels.
        closeNode.requestFocus()
        waitForIdle()
        closeNode.assertIsFocused()
        val closeImage = closeNode.captureToImage().toAwtImage()
        assertTrue(
            countMatchingPixels(closeImage, expectedRingColor) > 0,
            "Focused snackbar close button should render yanamixFocusRing",
        )

        // Press Escape to dismiss active snackbar.
        closeNode.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithText("Sync failed").assertDoesNotExist()
    }

    @Test
    fun appSnackbarHostExposesAssertiveAndPoliteLiveRegionsWithoutStealingFocus() = runComposeUiTest {
        val pageButtonFocus = FocusRequester()
        val manager = AppSnackbarManager()

        setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                YanamixTheme(colorScheme = LightColorScheme) {
                    Column {
                        Button(
                            onClick = {},
                            modifier = Modifier
                                .focusRequester(pageButtonFocus)
                                .testTag("page-button"),
                        ) {
                            Text("Page Action")
                        }
                        AppSnackbarHost(manager = manager)
                    }
                }
            }
        }

        runOnIdle { pageButtonFocus.requestFocus() }
        waitForIdle()
        onNodeWithTag("page-button").assertIsFocused()

        // Polite live region for Info/Success/Warning without stealing focus.
        runOnIdle {
            kotlinx.coroutines.runBlocking {
                manager.show(
                    AppSnackbarMessage(
                        text = "Library refreshed",
                        severity = AppSnackbarSeverity.Info,
                        duration = SnackbarDuration.Indefinite,
                    ),
                )
            }
        }
        waitForIdle()
        onNodeWithText("Library refreshed")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
        onNodeWithTag("page-button").assertIsFocused()

        // Assertive live region for Error (preempts Info) without stealing focus.
        runOnIdle {
            kotlinx.coroutines.runBlocking {
                manager.show(
                    AppSnackbarMessage(
                        text = "Authentication expired",
                        severity = AppSnackbarSeverity.Error,
                        duration = SnackbarDuration.Indefinite,
                    ),
                )
            }
        }
        waitForIdle()
        onNodeWithText("Authentication expired")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
        onNodeWithTag("page-button").assertIsFocused()
    }

    @Test
    fun appSnackbarHostDoesNotStealEscapeWhenHigherPriorityModalOverlayIsActive() = runComposeUiTest {
        val dismissLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.common_dismiss)
        val registry = ModalOverlayRegistry()
        val modalToken = Any()
        registry.register(modalToken, SideSheetOverlayLayerPriority)

        setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                CompositionLocalProvider(LocalModalOverlayRegistry provides registry) {
                    YanamixTheme(colorScheme = DarkColorScheme) {
                        val manager = remember { AppSnackbarManager() }
                        LaunchedEffect(manager) {
                            manager.show(
                                AppSnackbarMessage(
                                    text = "Modal active notice",
                                    severity = AppSnackbarSeverity.Info,
                                    duration = SnackbarDuration.Indefinite,
                                ),
                            )
                        }
                        Box(Modifier.fillMaxSize()) {
                            AppSnackbarHost(manager = manager)
                        }
                    }
                }
            }
        }

        waitForIdle()
        val closeNode = onNodeWithContentDescription(dismissLabel)
        closeNode.requestFocus()
        waitForIdle()
        closeNode.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        // Snackbar must NOT consume Escape while a modal overlay owns Escape.
        onNodeWithText("Modal active notice").assertIsDisplayed()

        // Once the modal overlay closes, Escape dismisses the snackbar.
        runOnIdle { registry.unregister(modalToken) }
        waitForIdle()
        closeNode.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithText("Modal active notice").assertDoesNotExist()
    }
}

package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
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
import androidx.compose.ui.test.performSemanticsAction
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

    @Test
    fun appSnackbarHostPassesWithDismissActionTrueAndDelegatesTimeoutPolicyToMaterial3() = runComposeUiTest {
        data class TimeoutRequest(
            val originalTimeoutMillis: Long,
            val containsIcons: Boolean,
            val containsText: Boolean,
            val containsControls: Boolean,
        )

        val timeoutRequests = mutableListOf<TimeoutRequest>()
        val recordingAccessibilityManager = object : AccessibilityManager {
            override fun calculateRecommendedTimeoutMillis(
                originalTimeoutMillis: Long,
                containsIcons: Boolean,
                containsText: Boolean,
                containsControls: Boolean,
            ): Long {
                timeoutRequests += TimeoutRequest(
                    originalTimeoutMillis = originalTimeoutMillis,
                    containsIcons = containsIcons,
                    containsText = containsText,
                    containsControls = containsControls,
                )
                return originalTimeoutMillis
            }
        }
        val manager = AppSnackbarManager()
        val hostState = SnackbarHostState()
        mainClock.autoAdvance = false

        setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                CompositionLocalProvider(LocalAccessibilityManager provides recordingAccessibilityManager) {
                    YanamixTheme(colorScheme = DarkColorScheme) {
                        AppSnackbarHost(manager = manager, hostState = hostState)
                    }
                }
            }
        }

        // 1. Actionless Info snackbar: Short (4000ms) + withDismissAction == true.
        runOnIdle {
            kotlinx.coroutines.runBlocking {
                manager.show(
                    AppSnackbarMessage(
                        text = "Saved preferences",
                        severity = AppSnackbarSeverity.Info,
                    ),
                )
            }
        }
        mainClock.advanceTimeBy(200L)
        waitForIdle()
        val infoVisuals = hostState.currentSnackbarData?.visuals as? AppSnackbarVisuals
        assertTrue(infoVisuals != null, "Expected AppSnackbarVisuals in SnackbarData")
        assertEquals(true, infoVisuals.withDismissAction)
        assertEquals(SnackbarDuration.Short, infoVisuals.duration)
        assertEquals(AppSnackbarSeverity.Info, infoVisuals.severity)
        assertEquals(null, infoVisuals.actionLabel)
        assertTrue(timeoutRequests.isNotEmpty(), "Expected Material 3 SnackbarHost to query LocalAccessibilityManager")
        assertEquals(
            TimeoutRequest(
                originalTimeoutMillis = 4000L,
                containsIcons = true,
                containsText = true,
                containsControls = false,
            ),
            timeoutRequests.last(),
        )

        // 2. Actionable Warning snackbar: Long (10000ms) + withDismissAction == true + containsControls == true.
        runOnIdle { manager.tryDismissCurrent() }
        mainClock.advanceTimeBy(200L)
        waitForIdle()

        runOnIdle {
            kotlinx.coroutines.runBlocking {
                manager.show(
                    AppSnackbarMessage(
                        text = "Partial refresh failed",
                        severity = AppSnackbarSeverity.Warning,
                        actionLabel = "Retry",
                    ),
                )
            }
        }
        mainClock.advanceTimeBy(200L)
        waitForIdle()
        val warningVisuals = hostState.currentSnackbarData?.visuals as? AppSnackbarVisuals
        assertTrue(warningVisuals != null, "Expected AppSnackbarVisuals for actionable warning")
        assertEquals(true, warningVisuals.withDismissAction)
        assertEquals(SnackbarDuration.Long, warningVisuals.duration)
        assertEquals(AppSnackbarSeverity.Warning, warningVisuals.severity)
        assertEquals("Retry", warningVisuals.actionLabel)
        assertEquals(
            TimeoutRequest(
                originalTimeoutMillis = 10000L,
                containsIcons = true,
                containsText = true,
                containsControls = true,
            ),
            timeoutRequests.last(),
        )

        // 3. Actionless Error snackbar: Long (10000ms) + withDismissAction == true.
        runOnIdle { manager.tryDismissCurrent() }
        mainClock.advanceTimeBy(200L)
        waitForIdle()

        runOnIdle {
            kotlinx.coroutines.runBlocking {
                manager.show(
                    AppSnackbarMessage(
                        text = "Failed to save settings",
                        severity = AppSnackbarSeverity.Error,
                    ),
                )
            }
        }
        mainClock.advanceTimeBy(200L)
        waitForIdle()
        val errorVisuals = hostState.currentSnackbarData?.visuals as? AppSnackbarVisuals
        assertTrue(errorVisuals != null, "Expected AppSnackbarVisuals for actionless error")
        assertEquals(true, errorVisuals.withDismissAction)
        assertEquals(SnackbarDuration.Long, errorVisuals.duration)
        assertEquals(AppSnackbarSeverity.Error, errorVisuals.severity)
        assertEquals(null, errorVisuals.actionLabel)
        assertEquals(
            TimeoutRequest(
                originalTimeoutMillis = 10000L,
                containsIcons = true,
                containsText = true,
                containsControls = false,
            ),
            timeoutRequests.last(),
        )
    }

    @Test
    fun appSnackbarHostPreservesSeverityIconColorAndLiveRegionDuringExitFadeOut() = runComposeUiTest {
        val manager = AppSnackbarManager()
        mainClock.autoAdvance = false

        setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                YanamixTheme(colorScheme = DarkColorScheme) {
                    AppSnackbarHost(manager = manager)
                }
            }
        }

        val infoIconColor = resolveSnackbarIconColor(AppSnackbarSeverity.Info, DarkColorScheme)
        val nonInfoSeverities = listOf(
            AppSnackbarSeverity.Error,
            AppSnackbarSeverity.Warning,
            AppSnackbarSeverity.Success,
        )

        for (severity in nonInfoSeverities) {
            val text = "Exit fade check: ${severity.name}"
            val expectedIconColor = resolveSnackbarIconColor(severity, DarkColorScheme)
            val expectedLiveRegion = if (severity == AppSnackbarSeverity.Error) {
                LiveRegionMode.Assertive
            } else {
                LiveRegionMode.Polite
            }

            runOnIdle {
                kotlinx.coroutines.runBlocking {
                    manager.show(
                        AppSnackbarMessage(
                            text = text,
                            severity = severity,
                            duration = SnackbarDuration.Indefinite,
                        ),
                    )
                }
            }
            mainClock.advanceTimeBy(200L)
            waitForIdle()

            onNodeWithText(text)
                .assertIsDisplayed()
                .assert(hasLiveRegion(expectedLiveRegion))
            onNodeWithTag(appSnackbarSeverityIconTag(severity), useUnmergedTree = true).assertExists()

            // Trigger dismiss and stop partway through Material 3's 75ms exit fade-out animation.
            runOnIdle { manager.tryDismissCurrent() }
            mainClock.advanceTimeBy(25L)
            waitForIdle()

            onNodeWithText(text)
                .assertExists()
                .assert(hasLiveRegion(expectedLiveRegion))
            onNodeWithTag(appSnackbarSeverityIconTag(severity), useUnmergedTree = true).assertExists()
            onNodeWithTag(appSnackbarSeverityIconTag(AppSnackbarSeverity.Info), useUnmergedTree = true)
                .assertDoesNotExist()

            val fadingIconImage = onNodeWithTag(
                appSnackbarSeverityIconTag(severity),
                useUnmergedTree = true,
            ).captureToImage().toAwtImage()
            assertTrue(
                countMatchingPixels(fadingIconImage, expectedIconColor, tolerance = 24) > 0,
                "Exiting $severity snackbar icon should retain its severity color during fade-out",
            )
            assertEquals(
                0,
                countMatchingPixels(fadingIconImage, infoIconColor, tolerance = 16),
                "Exiting $severity snackbar icon must not flash to Info color during fade-out",
            )

            // Finish exit animation before next severity case.
            mainClock.advanceTimeBy(200L)
            waitForIdle()
            onNodeWithText(text).assertDoesNotExist()
        }
    }

    @Test
    fun appSnackbarHostPreservesExitingSeverityDuringPreemptionByError() = runComposeUiTest {
        val manager = AppSnackbarManager()
        mainClock.autoAdvance = false

        setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                YanamixTheme(colorScheme = DarkColorScheme) {
                    AppSnackbarHost(manager = manager)
                }
            }
        }

        val warningIconColor = resolveSnackbarIconColor(AppSnackbarSeverity.Warning, DarkColorScheme)
        val errorIconColor = resolveSnackbarIconColor(AppSnackbarSeverity.Error, DarkColorScheme)
        val infoIconColor = resolveSnackbarIconColor(AppSnackbarSeverity.Info, DarkColorScheme)

        runOnIdle {
            kotlinx.coroutines.runBlocking {
                manager.show(
                    AppSnackbarMessage(
                        text = "Partial refresh warning",
                        severity = AppSnackbarSeverity.Warning,
                        duration = SnackbarDuration.Indefinite,
                    ),
                )
            }
        }
        mainClock.advanceTimeBy(200L)
        waitForIdle()

        onNodeWithText("Partial refresh warning")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
        onNodeWithTag(appSnackbarSeverityIconTag(AppSnackbarSeverity.Warning), useUnmergedTree = true).assertExists()

        // Preempt active Warning snackbar with an Error snackbar and inspect mid-transition.
        runOnIdle {
            kotlinx.coroutines.runBlocking {
                manager.show(
                    AppSnackbarMessage(
                        text = "Critical sync error",
                        severity = AppSnackbarSeverity.Error,
                        duration = SnackbarDuration.Indefinite,
                    ),
                )
            }
        }
        mainClock.advanceTimeBy(25L)
        waitForIdle()

        onNodeWithText("Partial refresh warning")
            .assertExists()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
        onNodeWithText("Critical sync error")
            .assertExists()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
        onNodeWithTag(appSnackbarSeverityIconTag(AppSnackbarSeverity.Warning), useUnmergedTree = true).assertExists()
        onNodeWithTag(appSnackbarSeverityIconTag(AppSnackbarSeverity.Error), useUnmergedTree = true).assertExists()
        onNodeWithTag(appSnackbarSeverityIconTag(AppSnackbarSeverity.Info), useUnmergedTree = true).assertDoesNotExist()

        val exitingWarningIcon = onNodeWithTag(
            appSnackbarSeverityIconTag(AppSnackbarSeverity.Warning),
            useUnmergedTree = true,
        ).captureToImage().toAwtImage()
        assertTrue(
            countMatchingPixels(exitingWarningIcon, warningIconColor, tolerance = 24) > 0,
            "Exiting Warning snackbar should retain Warning icon color during preemption",
        )
        assertEquals(
            0,
            countMatchingPixels(exitingWarningIcon, infoIconColor, tolerance = 16),
            "Exiting Warning snackbar must not flash to Info icon color during preemption",
        )

        // Complete transition: Warning exits completely and Error remains displayed with Error icon color.
        mainClock.advanceTimeBy(300L)
        waitForIdle()
        onNodeWithText("Partial refresh warning").assertDoesNotExist()
        onNodeWithTag(appSnackbarSeverityIconTag(AppSnackbarSeverity.Warning), useUnmergedTree = true)
            .assertDoesNotExist()
        onNodeWithText("Critical sync error")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
        val settledErrorIcon = onNodeWithTag(
            appSnackbarSeverityIconTag(AppSnackbarSeverity.Error),
            useUnmergedTree = true,
        ).captureToImage().toAwtImage()
        assertTrue(
            countMatchingPixels(settledErrorIcon, errorIconColor, tolerance = 16) > 0,
            "Entering Error snackbar should render Error icon color",
        )
    }

    @Test
    fun appSnackbarHostIgnoresStaleSecondaryActionClickAfterSwitchingToNextMessage() = runComposeUiTest {
        val dismissLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.common_dismiss)
        val manager = AppSnackbarManager()
        val hostState = SnackbarHostState()
        val discarded = mutableListOf<String>()
        mainClock.autoAdvance = false

        setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                YanamixTheme(colorScheme = DarkColorScheme) {
                    AppSnackbarHost(manager = manager, hostState = hostState)
                }
            }
        }

        // Queue A (active) followed by B (next), both with secondary Discard actions.
        runOnIdle {
            kotlinx.coroutines.runBlocking {
                manager.show(
                    AppSnackbarMessage(
                        text = "Operation A failed",
                        severity = AppSnackbarSeverity.Error,
                        actionLabel = "Retry A",
                        secondaryActionLabel = "Discard A",
                        duration = SnackbarDuration.Indefinite,
                        onSecondaryAction = { discarded += "A" },
                    ),
                )
                manager.show(
                    AppSnackbarMessage(
                        text = "Operation B failed",
                        severity = AppSnackbarSeverity.Error,
                        actionLabel = "Retry B",
                        secondaryActionLabel = "Discard B",
                        duration = SnackbarDuration.Indefinite,
                        onSecondaryAction = { discarded += "B" },
                    ),
                )
            }
        }
        mainClock.advanceTimeBy(200L)
        waitForIdle()
        assertEquals("Operation A failed", hostState.currentSnackbarData?.visuals?.message)
        onNodeWithText("Discard A").assertIsDisplayed()

        // Dismiss A and advance partway through A's 75ms exit fade so A's button is still
        // mounted while B has already become the active SnackbarData.
        runOnIdle { manager.tryDismissCurrent() }
        mainClock.advanceTimeBy(25L)
        waitForIdle()
        assertEquals("Operation B failed", hostState.currentSnackbarData?.visuals?.message)
        onNodeWithText("Discard A").assertExists()
        onNodeWithText("Discard B").assertExists()

        // Invoke A's stale secondary action directly (bypassing B's overlapping pointer hit area);
        // it must be ignored and must not taint B.
        onNodeWithText("Discard A").performSemanticsAction(SemanticsActions.OnClick)
        mainClock.advanceTimeBy(200L)
        waitForIdle()
        assertEquals(emptyList(), discarded)
        onNodeWithText("Operation A failed").assertDoesNotExist()
        onNodeWithText("Operation B failed").assertIsDisplayed()

        // Closing B must NOT execute B's discard callback.
        onNodeWithContentDescription(dismissLabel).assertIsDisplayed().performClick()
        mainClock.advanceTimeBy(200L)
        waitForIdle()
        onNodeWithText("Operation B failed").assertDoesNotExist()
        assertEquals(emptyList(), discarded)

        // Verify a fresh message C still executes its own secondary action when clicked while current.
        runOnIdle {
            kotlinx.coroutines.runBlocking {
                manager.show(
                    AppSnackbarMessage(
                        text = "Operation C failed",
                        severity = AppSnackbarSeverity.Error,
                        actionLabel = "Retry C",
                        secondaryActionLabel = "Discard C",
                        duration = SnackbarDuration.Indefinite,
                        onSecondaryAction = { discarded += "C" },
                    ),
                )
            }
        }
        mainClock.advanceTimeBy(200L)
        waitForIdle()
        onNodeWithText("Discard C").assertIsDisplayed().performClick()
        mainClock.advanceTimeBy(200L)
        waitForIdle()
        onNodeWithText("Operation C failed").assertDoesNotExist()
        assertEquals(listOf("C"), discarded)
    }
}

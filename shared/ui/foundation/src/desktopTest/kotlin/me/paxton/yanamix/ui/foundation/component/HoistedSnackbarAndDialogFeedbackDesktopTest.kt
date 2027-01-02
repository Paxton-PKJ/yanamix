package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import me.paxton.yanamix.ui.strings.resolveAppString
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class HoistedSnackbarAndDialogFeedbackDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun hasLiveRegion(mode: LiveRegionMode): SemanticsMatcher =
        SemanticsMatcher("liveRegion == $mode") { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) == mode
        }

    @Test
    fun snackbarStaysVisibleAnnouncedClickableAndRespectsEscapePrecedenceAboveSideSheet() {
        val snackbarManager = AppSnackbarManager()
        var sideSheetOpen by mutableStateOf(true)
        var actionClicks = 0
        val dismissLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.common_dismiss)

        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                YanamixTheme(colorScheme = DarkColorScheme) {
                    CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                        Surface(
                            modifier = Modifier
                                .size(width = 800.dp, height = 600.dp)
                                .testTag(RootSurfaceTag),
                        ) {
                            YanamixNavigationScaffold(
                                layout = YanamixNavigationLayout.Side,
                                items = listOf(navItem("library", "Library", selected = true)),
                                compactItems = emptyList(),
                                onItemSelected = {},
                                snackbarHost = {
                                    AppSnackbarHost(
                                        manager = snackbarManager,
                                        modifier = Modifier.padding(16.dp),
                                    )
                                },
                                overlay = {
                                    YanamixSideSheet(
                                        open = sideSheetOpen,
                                        onDismissRequest = { sideSheetOpen = false },
                                        scrimContentDescription = SideSheetScrimLabel,
                                    ) {
                                        Column(Modifier.padding(16.dp)) {
                                            Text("Sync Queue", style = MaterialTheme.typography.titleMedium)
                                            Button(
                                                onClick = {},
                                                modifier = Modifier.testTag(SheetActionTag),
                                            ) {
                                                Text("Retry All")
                                            }
                                        }
                                    }
                                },
                            ) { padding ->
                                Box(Modifier.fillMaxSize().padding(padding)) {
                                    Button(
                                        onClick = {},
                                        modifier = Modifier.testTag(BackgroundButtonTag),
                                    ) {
                                        Text("Background Content")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        settle()

        // Background scaffold stays isolated from accessibility while side sheet is open.
        composeRule.onNodeWithTag(BackgroundButtonTag).assertDoesNotExist()

        runBlocking {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = "Server connection failed",
                    severity = AppSnackbarSeverity.Error,
                    actionLabel = "Retry",
                    duration = SnackbarDuration.Indefinite,
                    onAction = { actionClicks++ },
                ),
            )
        }
        settle()

        // Snackbar renders above the overlay and exposes assertive live-region semantics.
        composeRule.onNodeWithText("Server connection failed")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))

        System.getenv("YANAMIX_CAPTURE_SCREENSHOTS_DIR")?.takeIf { it.isNotBlank() }?.let { dir ->
            val screenshot = composeRule.onNodeWithTag(RootSurfaceTag).captureToImage().toAwtImage()
            ImageIO.write(screenshot, "png", File(dir, "snackbar-above-side-sheet.png"))
        }

        // Clicking snackbar action works without dismissing the side sheet.
        composeRule.onNodeWithText("Retry").performClick()
        settle()
        assertEquals(1, actionClicks)
        assertTrue(sideSheetOpen, "Clicking snackbar action must not close the active side sheet")

        // Emit another snackbar to verify Escape precedence when both overlay and snackbar are visible.
        runBlocking {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = "Sync warning",
                    severity = AppSnackbarSeverity.Warning,
                    duration = SnackbarDuration.Indefinite,
                ),
            )
        }
        settle()
        composeRule.onNodeWithText("Sync warning")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        // Even if focus moves to the hoisted snackbar close button, first Escape dismisses the side sheet.
        composeRule.onNodeWithContentDescription(dismissLabel).requestFocus()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(dismissLabel).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()

        assertFalse(sideSheetOpen, "First Escape must dismiss the active in-tree overlay")
        composeRule.onNodeWithText("Sync warning").assertIsDisplayed()

        // Second Escape dismisses the snackbar once no overlay is active.
        composeRule.onNodeWithContentDescription(dismissLabel).requestFocus()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(dismissLabel).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()
        composeRule.onNodeWithText("Sync warning").assertDoesNotExist()
        composeRule.onNodeWithTag(BackgroundButtonTag).assertExists()
    }

    @Test
    fun snackbarClearsBottomNavigationAndStaysVisibleAbovePortraitDrawer() {
        val snackbarManager = AppSnackbarManager()
        val openNavLabel = resolveAppString(AppDisplayLanguage.English, AppStrings.navigation_open)
        val drawerScrimLabel = "Close navigation drawer"

        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                YanamixTheme(colorScheme = DarkColorScheme) {
                    CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                        Surface(Modifier.size(width = 420.dp, height = 800.dp)) {
                            YanamixNavigationScaffold(
                                layout = YanamixNavigationLayout.Bottom,
                                items = listOf(
                                    navItem("library", "Library", selected = true),
                                    navItem("settings", "Settings", placement = YanamixNavigationPlacement.Bottom),
                                ),
                                compactItems = listOf(
                                    navItem("library", "Library", selected = true),
                                    navItem("settings", "Settings"),
                                ),
                                onItemSelected = {},
                                portraitNavigationScrimContentDescription = drawerScrimLabel,
                                snackbarHost = {
                                    AppSnackbarHost(
                                        manager = snackbarManager,
                                        modifier = Modifier.testTag(SnackbarHostTag),
                                    )
                                },
                            ) { padding ->
                                Box(Modifier.fillMaxSize().padding(padding)) {
                                    Text("Portrait Body", modifier = Modifier.testTag(BackgroundButtonTag))
                                }
                            }
                        }
                    }
                }
            }
        }
        settle()

        runBlocking {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = "Bottom bar notice",
                    severity = AppSnackbarSeverity.Info,
                    duration = SnackbarDuration.Indefinite,
                ),
            )
        }
        settle()

        // Snackbar must clear the bottom navigation bar.
        val snackbarBounds = composeRule.onNodeWithTag(SnackbarHostTag).getUnclippedBoundsInRoot()
        val bottomNavItemBounds = composeRule.onNodeWithText("Library").getUnclippedBoundsInRoot()
        assertTrue(
            snackbarBounds.bottom <= bottomNavItemBounds.top,
            "Hoisted snackbar bottom (${snackbarBounds.bottom}) must sit above bottom navigation (${bottomNavItemBounds.top})",
        )

        // Open portrait drawer -> background is isolated, snackbar stays visible and announced.
        composeRule.onNodeWithContentDescription(openNavLabel).performClick()
        settle()
        composeRule.onNodeWithContentDescription(drawerScrimLabel).assertExists()
        composeRule.onNodeWithTag(BackgroundButtonTag).assertDoesNotExist()
        composeRule.onNodeWithText("Bottom bar notice")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        // Escape dismisses the portrait drawer first and leaves the snackbar intact.
        composeRule.onNode(isFocused()).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()
        composeRule.onNodeWithContentDescription(drawerScrimLabel).assertDoesNotExist()
        composeRule.onNodeWithText("Bottom bar notice").assertIsDisplayed()
    }

    @Test
    fun yanamixDialogPausesRootSnackbarAndRendersScopedFeedbackInsideDialogWindow() {
        val rootManager = AppSnackbarManager()
        val dialogManager = AppSnackbarManager()
        var dialogOpen by mutableStateOf(true)

        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                YanamixTheme(colorScheme = DarkColorScheme) {
                    CompositionLocalProvider(LocalAppSnackbarManager provides rootManager) {
                        Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                            Box(Modifier.fillMaxSize()) {
                                AppSnackbarHost(manager = rootManager)
                                if (dialogOpen) {
                                    YanamixDialog(
                                        title = "Export Saved",
                                        onDismissRequest = { dialogOpen = false },
                                        snackbarManager = dialogManager,
                                        confirmButton = {
                                            TextButton(onClick = { dialogOpen = false }) {
                                                Text("Close")
                                            }
                                        },
                                    ) {
                                        Text("Saved at /downloads/diag.zip")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        settle()

        // Background message emitted on root manager pauses while dialog is open and does not time out.
        runBlocking {
            rootManager.show(
                AppSnackbarMessage(
                    text = "Background queued notice",
                    severity = AppSnackbarSeverity.Warning,
                    duration = SnackbarDuration.Short,
                ),
            )
        }
        composeRule.mainClock.advanceTimeBy(6_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Background queued notice").assertDoesNotExist()

        // Dialog-scoped message renders and announces inside the open dialog while keeping dialog content visible.
        runBlocking {
            dialogManager.show(
                AppSnackbarMessage(
                    text = "Summary copied",
                    severity = AppSnackbarSeverity.Success,
                    duration = SnackbarDuration.Indefinite,
                ),
            )
        }
        settle()
        composeRule.onNodeWithText("Saved at /downloads/diag.zip").assertIsDisplayed()
        composeRule.onNodeWithText("Summary copied")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        // Closing the dialog resumes the queued root snackbar.
        dialogOpen = false
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Background queued notice")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
    }

    @Test
    fun yanamixDialogWithoutExplicitManagerUsesOwnHostWhilePausingRootSnackbar() {
        val rootManager = AppSnackbarManager()
        var capturedDialogManager: AppSnackbarManager? = null
        var dialogOpen by mutableStateOf(true)

        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                YanamixTheme(colorScheme = DarkColorScheme) {
                    CompositionLocalProvider(LocalAppSnackbarManager provides rootManager) {
                        Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                            Box(Modifier.fillMaxSize()) {
                                AppSnackbarHost(manager = rootManager)
                                if (dialogOpen) {
                                    YanamixDialog(
                                        title = "Dialog Without Explicit Manager",
                                        onDismissRequest = { dialogOpen = false },
                                        confirmButton = {
                                            TextButton(onClick = { dialogOpen = false }) {
                                                Text("Close")
                                            }
                                        },
                                    ) {
                                        capturedDialogManager = LocalAppSnackbarManager.current
                                        Text("Dialog Body")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        settle()

        val dialogManager = requireNotNull(capturedDialogManager) {
            "YanamixDialog must provide a dialog-scoped AppSnackbarManager when snackbarManager is null"
        }
        assertTrue(dialogManager !== rootManager, "Dialog must not reuse the paused parent AppSnackbarManager")
        assertTrue(rootManager.isPausedForModalDialog)

        // Parent message pauses while dialog is open.
        runBlocking {
            rootManager.show(
                AppSnackbarMessage(
                    text = "Paused parent notice",
                    severity = AppSnackbarSeverity.Warning,
                    duration = SnackbarDuration.Short,
                ),
            )
        }
        composeRule.mainClock.advanceTimeBy(6_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Paused parent notice").assertDoesNotExist()

        // Error emitted via LocalAppSnackbarManager renders inside the dialog window instead of paused parent.
        runBlocking {
            dialogManager.show(
                AppSnackbarMessage(
                    text = "Dialog scoped failure",
                    severity = AppSnackbarSeverity.Error,
                    duration = SnackbarDuration.Indefinite,
                ),
            )
        }
        settle()
        composeRule.onNode(hasText("Dialog scoped failure") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))

        // Closing the dialog resumes the queued parent notice without leaking the dialog error.
        dialogOpen = false
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Dialog scoped failure").assertDoesNotExist()
        composeRule.onNodeWithText("Paused parent notice")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
    }

    private fun settle() {
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
    }

    private fun navItem(
        id: String,
        label: String,
        selected: Boolean = false,
        placement: YanamixNavigationPlacement = YanamixNavigationPlacement.Main,
    ) = YanamixNavigationItem(
        id = id,
        label = label,
        icon = if (placement == YanamixNavigationPlacement.Bottom) Icons.Filled.Settings else Icons.Filled.Home,
        selected = selected,
        placement = placement,
    )

    private companion object {
        const val RootSurfaceTag = "hoisted-snackbar-root-surface"
        const val BackgroundButtonTag = "hoisted-snackbar-bg-button"
        const val SheetActionTag = "hoisted-snackbar-sheet-action"
        const val SnackbarHostTag = "hoisted-snackbar-host"
        const val SideSheetScrimLabel = "Close sync side sheet"
    }
}

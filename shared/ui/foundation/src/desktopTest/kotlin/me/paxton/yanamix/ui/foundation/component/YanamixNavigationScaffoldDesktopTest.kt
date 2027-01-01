package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.adaptive.LocalIsTv
import org.junit.Rule
import org.junit.Test

class YanamixNavigationScaffoldDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hiddenSideNavigationGivesFullscreenContentTheWholeViewport() {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Side,
                        items = emptyList(),
                        compactItems = emptyList(),
                        onItemSelected = {},
                        showNavigation = false,
                        contentTopInset = 40.dp,
                    ) { padding ->
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(Color.Black)
                                .testTag(FullscreenContentTag),
                        ) {
                            // 若生产 scaffold 错误保留了 top/start padding，外层边界断言会直接失败。
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(Color(0xFF101820))
                                    .border(3.dp, Color(0xFF00BCD4))
                                    .testTag(FullscreenInnerTag),
                            )
                        }
                        assertEquals(0.dp, padding.calculateTopPadding())
                        assertEquals(0.dp, padding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr))
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val contentBounds = composeRule.onNodeWithTag(FullscreenContentTag).getUnclippedBoundsInRoot()
        assertEquals(0.dp, contentBounds.left)
        assertEquals(0.dp, contentBounds.top)
        assertEquals(800.dp, contentBounds.right)
        assertEquals(600.dp, contentBounds.bottom)

        val image = composeRule.onNodeWithTag(FullscreenInnerTag).captureToImage().toAwtImage()
        assertEquals(0xFF101820.toInt(), image.getRGB(image.width / 2, image.height / 2))
        assertEquals(0xFF00BCD4.toInt(), image.getRGB(1, 1))
        val output = File("build/reports/navigation-scaffold/fullscreen-content.png").absoluteFile
        output.parentFile.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }

    @Test
    fun contentKeepsItsOwnerAndPanelBoundsWhenSidebarCollapsesAndNavigationHides() {
        val showNavigation = mutableStateOf(true)
        var ownersCreated = 0
        var ownersDisposed = 0
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Side,
                        items = emptyList(),
                        compactItems = emptyList(),
                        onItemSelected = {},
                        showNavigation = showNavigation.value,
                        contentTopInset = 40.dp,
                    ) { padding ->
                        val owner = remember { ++ownersCreated }
                        DisposableEffect(owner) { onDispose { ownersDisposed++ } }
                        Box(Modifier.fillMaxSize().testTag(FullscreenContentTag))
                        assertEquals(if (showNavigation.value) 40.dp else 0.dp, padding.calculateTopPadding())
                        assertEquals(if (showNavigation.value) 24.dp else 0.dp, padding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr))
                    }
                }
            }
        }
        fun assertPanel(left: Int) {
            val bounds = composeRule.onNodeWithTag(FullscreenContentTag).getUnclippedBoundsInRoot()
            assertEquals(left.dp, bounds.left)
            assertEquals(800.dp, bounds.right)
            assertEquals(600.dp, bounds.bottom)
            composeRule.runOnIdle {
                assertEquals(1, ownersCreated)
                assertEquals(0, ownersDisposed)
            }
        }
        assertPanel(196)
        composeRule.onNodeWithContentDescription("收起侧边栏").performClick()
        composeRule.waitForIdle()
        assertPanel(56)
        composeRule.runOnIdle { showNavigation.value = false }
        assertPanel(0)
        composeRule.runOnIdle { showNavigation.value = true }
        assertPanel(56)
    }

    @Test
    fun tvSideNavigationAppliesOverscanInsetsAndFullscreenStaysEdgeToEdge() {
        val showNavigation = mutableStateOf(true)
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalIsTv provides true) {
                    Surface(Modifier.size(width = 960.dp, height = 540.dp)) {
                        YanamixNavigationScaffold(
                            layout = YanamixNavigationLayout.Side,
                            items = emptyList(),
                            compactItems = emptyList(),
                            onItemSelected = {},
                            showNavigation = showNavigation.value,
                            contentTopInset = 0.dp,
                        ) { _ ->
                            Box(Modifier.fillMaxSize().testTag(FullscreenContentTag))
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val browseBounds = composeRule.onNodeWithTag(FullscreenContentTag).getUnclippedBoundsInRoot()
        assertEquals(TvOverscanVerticalPadding, browseBounds.top)
        assertEquals(540.dp - TvOverscanVerticalPadding, browseBounds.bottom)
        assertEquals(960.dp - TvOverscanHorizontalPadding, browseBounds.right)

        composeRule.runOnIdle { showNavigation.value = false }
        composeRule.waitForIdle()

        val fullscreenBounds = composeRule.onNodeWithTag(FullscreenContentTag).getUnclippedBoundsInRoot()
        assertEquals(0.dp, fullscreenBounds.left)
        assertEquals(0.dp, fullscreenBounds.top)
        assertEquals(960.dp, fullscreenBounds.right)
        assertEquals(540.dp, fullscreenBounds.bottom)
    }

    @Test
    fun dpadTraversalBetweenSideNavigationAndContentRestoresPreviousFocus() {
        lateinit var focusManager: FocusManager
        val navItems = listOf(
            YanamixNavigationItem(
                id = "home",
                label = "Home",
                icon = Icons.Filled.Home,
                selected = true,
            ),
            YanamixNavigationItem(
                id = "settings",
                label = "Settings",
                icon = Icons.Filled.Settings,
                selected = false,
            ),
        )
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalIsTv provides true) {
                    focusManager = LocalFocusManager.current
                    Surface(Modifier.size(width = 960.dp, height = 540.dp)) {
                        YanamixNavigationScaffold(
                            layout = YanamixNavigationLayout.Side,
                            items = navItems,
                            compactItems = navItems,
                            onItemSelected = {},
                            showNavigation = true,
                        ) { _ ->
                            Column(Modifier.fillMaxSize()) {
                                Button(
                                    onClick = {},
                                    modifier = Modifier.testTag(ContentFirstItemTag),
                                ) {
                                    Text("Card 1")
                                }
                                Button(
                                    onClick = {},
                                    modifier = Modifier.testTag(ContentSecondItemTag),
                                ) {
                                    Text("Card 2")
                                }
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Focus second sidebar item ("Settings"), then move right into content pane.
        composeRule.onNodeWithContentDescription("Settings").requestFocus()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Settings").assertIsFocused()

        composeRule.runOnIdle { assertTrue(focusManager.moveFocus(FocusDirection.Right)) }
        composeRule.waitForIdle()

        // Move to second content item ("Card 2").
        composeRule.onNodeWithTag(ContentSecondItemTag).requestFocus()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ContentSecondItemTag).assertIsFocused()

        // Move left back to SideNavigation -> must restore focus to "Settings".
        composeRule.runOnIdle { assertTrue(focusManager.moveFocus(FocusDirection.Left)) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Settings").assertIsFocused()

        // Move right back to content pane -> must restore focus to "Card 2".
        composeRule.runOnIdle { assertTrue(focusManager.moveFocus(FocusDirection.Right)) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ContentSecondItemTag).assertIsFocused()
    }

    @Test
    fun tvSnackbarHostAppliesOverscanPaddingAcrossSideBottomAndFullscreenLayouts() {
        val layoutState = mutableStateOf(YanamixNavigationLayout.Side)
        val showNavigation = mutableStateOf(true)
        val isTv = mutableStateOf(true)

        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalIsTv provides isTv.value) {
                    Surface(Modifier.size(width = 960.dp, height = 540.dp)) {
                        YanamixNavigationScaffold(
                            layout = layoutState.value,
                            items = emptyList(),
                            compactItems = emptyList(),
                            onItemSelected = {},
                            showNavigation = showNavigation.value,
                            snackbarHost = {
                                Box(
                                    modifier = Modifier
                                        .size(width = 960.dp, height = 48.dp)
                                        .testTag(SnackbarProbeTag),
                                )
                            },
                        ) { _ ->
                            Box(Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Side layout on TV: snackbarHost must stay inside 48 dp horizontal and 27 dp vertical overscan.
        val tvSideBounds = composeRule.onNodeWithTag(SnackbarProbeTag).getUnclippedBoundsInRoot()
        assertTrue(tvSideBounds.left >= TvOverscanHorizontalPadding, "TV Side left ${tvSideBounds.left} < $TvOverscanHorizontalPadding")
        assertTrue(tvSideBounds.right <= 960.dp - TvOverscanHorizontalPadding, "TV Side right ${tvSideBounds.right} > ${960.dp - TvOverscanHorizontalPadding}")
        assertTrue(tvSideBounds.bottom <= 540.dp - TvOverscanVerticalPadding, "TV Side bottom ${tvSideBounds.bottom} > ${540.dp - TvOverscanVerticalPadding}")

        // Fullscreen (showNavigation = false) on TV still protects snackbarHost with overscan padding.
        composeRule.runOnIdle { showNavigation.value = false }
        composeRule.waitForIdle()
        val tvFullscreenBounds = composeRule.onNodeWithTag(SnackbarProbeTag).getUnclippedBoundsInRoot()
        assertTrue(tvFullscreenBounds.left >= TvOverscanHorizontalPadding, "TV Fullscreen left ${tvFullscreenBounds.left}")
        assertTrue(tvFullscreenBounds.right <= 960.dp - TvOverscanHorizontalPadding, "TV Fullscreen right ${tvFullscreenBounds.right}")
        assertTrue(tvFullscreenBounds.bottom <= 540.dp - TvOverscanVerticalPadding, "TV Fullscreen bottom ${tvFullscreenBounds.bottom}")

        // Bottom layout on TV also protects snackbarHost with overscan padding.
        composeRule.runOnIdle {
            layoutState.value = YanamixNavigationLayout.Bottom
            showNavigation.value = true
        }
        composeRule.waitForIdle()
        val tvBottomBounds = composeRule.onNodeWithTag(SnackbarProbeTag).getUnclippedBoundsInRoot()
        assertTrue(tvBottomBounds.left >= TvOverscanHorizontalPadding, "TV Bottom left ${tvBottomBounds.left}")
        assertTrue(tvBottomBounds.right <= 960.dp - TvOverscanHorizontalPadding, "TV Bottom right ${tvBottomBounds.right}")
        assertTrue(tvBottomBounds.bottom <= 540.dp - TvOverscanVerticalPadding, "TV Bottom bottom ${tvBottomBounds.bottom}")

        // Non-TV does not apply TV overscan padding to snackbarHost.
        composeRule.runOnIdle {
            isTv.value = false
            layoutState.value = YanamixNavigationLayout.Side
        }
        composeRule.waitForIdle()
        val desktopBounds = composeRule.onNodeWithTag(SnackbarProbeTag).getUnclippedBoundsInRoot()
        assertEquals(0.dp, desktopBounds.left)
        assertEquals(960.dp, desktopBounds.right)
        assertEquals(540.dp, desktopBounds.bottom)
    }

    private companion object {
        const val FullscreenContentTag = "navigation-scaffold-fullscreen-content"
        const val FullscreenInnerTag = "navigation-scaffold-fullscreen-inner"
        const val ContentFirstItemTag = "navigation-scaffold-content-first"
        const val ContentSecondItemTag = "navigation-scaffold-content-second"
        const val SnackbarProbeTag = "navigation-scaffold-snackbar-probe"
    }
}

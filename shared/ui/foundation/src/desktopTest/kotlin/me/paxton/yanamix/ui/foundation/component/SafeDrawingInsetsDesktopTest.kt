package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import org.junit.Rule
import org.junit.Test

class SafeDrawingInsetsDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun defaultDesktopInsetsCollapseToZeroOnSideSheetAndFloatingControls() {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                    Box(Modifier.fillMaxSize()) {
                        YanamixSideSheet(
                            open = true,
                            onDismissRequest = {},
                            scrimContentDescription = "close-sheet",
                        ) {
                            Box(Modifier.fillMaxSize().testTag("sheet-inner"))
                        }
                        PageBackButton(
                            backLabel = "返回",
                            onBack = {},
                            layout = YanamixNavigationLayout.Bottom,
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.align(Alignment.TopStart).testTag("back-button"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val innerBounds = composeRule.onNodeWithTag("sheet-inner").getUnclippedBoundsInRoot()
        assertEquals(0.dp, innerBounds.left)
        assertEquals(0.dp, innerBounds.top)
        assertEquals(360.dp, innerBounds.right)
        assertEquals(600.dp, innerBounds.bottom)

        val backBounds = composeRule.onNodeWithTag("back-button").getUnclippedBoundsInRoot()
        // Material3 IconButton renders a 40.dp visual box centered in a 48.dp touch target (+4.dp per edge).
        assertEquals(spacingS + IconButtonVisualInset, backBounds.left)
        assertEquals(spacingS + IconButtonVisualInset, backBounds.top)
    }

    @Test
    fun sideSheetReservesSafeDrawingInsetsWhileSurfaceRemainsFullHeight() {
        val simulatedInsets = WindowInsets(left = 24.dp, top = 32.dp, right = 16.dp, bottom = 48.dp)
        composeRule.setContent {
            CompositionLocalProvider(LocalSafeDrawingInsetsOverride provides simulatedInsets) {
                MaterialTheme {
                    Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                        YanamixSideSheet(
                            open = true,
                            onDismissRequest = {},
                            scrimContentDescription = "close-sheet",
                        ) {
                            Box(Modifier.fillMaxSize().testTag("sheet-inner"))
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Outer panel surface stays full height and fixed width so frosted glass / elevation covers edge-to-edge.
        composeRule.onNodeWithTag(SideSheetPanelTestTag)
            .assertWidthIsEqualTo(360.dp)
            .assertHeightIsEqualTo(600.dp)

        // Inner content column is inset by status bar (top), navigation bar (bottom), and cutout (left/right).
        val innerBounds = composeRule.onNodeWithTag("sheet-inner").getUnclippedBoundsInRoot()
        assertEquals(24.dp, innerBounds.left)
        assertEquals(32.dp, innerBounds.top)
        assertEquals(360.dp - 16.dp, innerBounds.right)
        assertEquals(600.dp - 48.dp, innerBounds.bottom)
    }

    @Test
    fun portraitDrawerReservesStatusBarNavigationBarAndCutoutInsets() {
        val simulatedInsets = WindowInsets(left = 20.dp, top = 32.dp, right = 0.dp, bottom = 48.dp)
        val items = listOf(
            YanamixNavigationItem(
                id = "library",
                label = "媒体库",
                icon = Icons.Filled.Home,
                selected = true,
                placement = YanamixNavigationPlacement.Main,
            ),
            YanamixNavigationItem(
                id = "settings",
                label = "设置",
                icon = Icons.Filled.Settings,
                selected = false,
                placement = YanamixNavigationPlacement.Bottom,
            ),
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalSafeDrawingInsetsOverride provides simulatedInsets) {
                MaterialTheme {
                    Surface(Modifier.size(width = 400.dp, height = 800.dp)) {
                        YanamixNavigationScaffold(
                            layout = YanamixNavigationLayout.Bottom,
                            items = items,
                            compactItems = listOf(items.first()),
                            onItemSelected = {},
                        ) { padding ->
                            Box(Modifier.fillMaxSize().padding(padding))
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val openDescription = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.navigation_open)
        val hamburgerBounds = composeRule.onNodeWithContentDescription(openDescription).getUnclippedBoundsInRoot()
        assertEquals(20.dp + spacingS + IconButtonVisualInset, hamburgerBounds.left, "竖屏汉堡按钮应避让左侧刘海挖孔")
        assertEquals(32.dp + spacingS + IconButtonVisualInset, hamburgerBounds.top, "竖屏汉堡按钮应避让状态栏与顶部刘海")

        composeRule.onNodeWithContentDescription(openDescription).performClick()
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()

        val collapseDescription =
            resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.app_shell_sidebar_collapse)
        val topToggleBounds = composeRule.onNodeWithContentDescription(collapseDescription).getUnclippedBoundsInRoot()
        assertTrue(
            topToggleBounds.top >= 32.dp,
            "抽屉顶部项应落在状态栏与顶部刘海之下（实测 top=${topToggleBounds.top}）",
        )
        assertTrue(
            topToggleBounds.left >= 20.dp,
            "抽屉项应避让左侧刘海挖孔（实测 left=${topToggleBounds.left}）",
        )

        val bottomItemBounds = composeRule.onNodeWithContentDescription("设置").getUnclippedBoundsInRoot()
        assertTrue(
            bottomItemBounds.bottom <= 800.dp - 48.dp,
            "抽屉底部项应落在导航栏之上（实测 bottom=${bottomItemBounds.bottom}, limit=${800.dp - 48.dp}）",
        )
    }

    @Test
    fun landscapeFloatingBackControlsRespectDisplayCutoutWithoutDoublePaddingConsumedSystemBars() {
        val simulatedSafeInsets = WindowInsets(left = 44.dp, top = 24.dp, right = 18.dp, bottom = 0.dp)
        val consumedSystemBars = PaddingValues(top = 24.dp)
        composeRule.setContent {
            CompositionLocalProvider(LocalSafeDrawingInsetsOverride provides simulatedSafeInsets) {
                MaterialTheme {
                    Surface(Modifier.size(width = 800.dp, height = 400.dp)) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .padding(consumedSystemBars)
                                .consumeWindowInsets(consumedSystemBars),
                        ) {
                            PageBackAction(
                                backLabel = "返回",
                                onBack = {},
                                layout = YanamixNavigationLayout.Side,
                                contentPadding = PaddingValues(0.dp),
                                trailingAction = {
                                    Box(Modifier.size(24.dp).testTag("trailing-action"))
                                },
                            ) {
                                Box(Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val backBounds = composeRule.onNodeWithContentDescription("返回").getUnclippedBoundsInRoot()
        // Left cutout (44dp) is respected; top system bar (24dp) was already consumed by parent Box so it is not double-padded.
        assertEquals(44.dp + spacingS + IconButtonVisualInset, backBounds.left, "横屏返回按钮应避让左侧刘海挖孔")
        assertEquals(24.dp + spacingS + IconButtonVisualInset, backBounds.top, "横屏返回按钮不应重复叠加已消费的状态栏高度")

        val trailingBounds = composeRule.onNodeWithTag("trailing-action").getUnclippedBoundsInRoot()
        assertEquals(
            800.dp - 18.dp - spacingS,
            trailingBounds.right,
            "横屏顶栏尾部动作应避让右侧刘海挖孔",
        )
    }

    private companion object {
        val IconButtonVisualInset = 4.dp
    }
}

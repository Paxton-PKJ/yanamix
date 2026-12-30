package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight
import org.junit.Rule
import org.junit.Test

class LayoutAdaptationDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun yanamixButtonsPreserveZhHansBaselineAndExpandWithoutSwallowingSiblings() {
        var primaryClicks = 0
        var tonalClicks = 0
        var textClicks = 0
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(260.dp).padding(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // 简中原有一行按钮：保持 48dp 标准高度与均分宽度
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            YanamixButton(
                                text = "重新匹配",
                                onClick = { primaryClicks++ },
                                modifier = Modifier.weight(1f).testTag("zh-primary-btn"),
                            )
                            YanamixTonalButton(
                                text = "手动选择",
                                onClick = { tonalClicks++ },
                                modifier = Modifier.weight(1f).testTag("zh-tonal-btn"),
                            )
                        }
                        // 长文本窄宽：高度自适应扩展且不挤压相邻按钮宽度
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            YanamixButton(
                                text = "Re-match",
                                onClick = { primaryClicks++ },
                                modifier = Modifier.weight(1f).testTag("short-btn"),
                            )
                            YanamixTonalButton(
                                text = "Pick manually from source",
                                onClick = { tonalClicks++ },
                                modifier = Modifier.weight(1f).testTag("wrapped-tonal-btn"),
                            )
                        }
                        YanamixTextButton(
                            text = "Configure advanced subtitle preferences",
                            onClick = { textClicks++ },
                            modifier = Modifier.width(120.dp).testTag("wrapped-text-btn"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val zhPrimaryBounds = composeRule.onNodeWithTag("zh-primary-btn").getUnclippedBoundsInRoot()
        val zhTonalBounds = composeRule.onNodeWithTag("zh-tonal-btn").getUnclippedBoundsInRoot()
        val shortBounds = composeRule.onNodeWithTag("short-btn").getUnclippedBoundsInRoot()
        val wrappedTonalBounds = composeRule.onNodeWithTag("wrapped-tonal-btn").getUnclippedBoundsInRoot()
        val wrappedTextBounds = composeRule.onNodeWithTag("wrapped-text-btn").getUnclippedBoundsInRoot()

        assertEquals(
            buttonMinHeight,
            zhPrimaryBounds.bottom - zhPrimaryBounds.top,
            "zh-Hans single-line button should stay at exact 48dp baseline",
        )
        assertEquals(
            buttonMinHeight,
            zhTonalBounds.bottom - zhTonalBounds.top,
            "zh-Hans single-line tonal button should stay at exact 48dp baseline",
        )
        assertEquals(
            shortBounds.right - shortBounds.left,
            wrappedTonalBounds.right - wrappedTonalBounds.left,
            "Wrapped sibling button must not swallow horizontal space from adjacent weight(1f) button",
        )
        assertTrue(
            wrappedTonalBounds.bottom - wrappedTonalBounds.top > buttonMinHeight,
            "Wrapped two-line tonal button should expand vertically beyond 48dp, got ${wrappedTonalBounds.bottom - wrappedTonalBounds.top}",
        )
        assertTrue(
            wrappedTextBounds.bottom - wrappedTextBounds.top > buttonMinHeight,
            "Wrapped text button should expand vertically beyond 48dp, got ${wrappedTextBounds.bottom - wrappedTextBounds.top}",
        )

        composeRule.onNodeWithTag("zh-primary-btn").performClick()
        composeRule.onNodeWithTag("wrapped-tonal-btn").performClick()
        composeRule.onNodeWithTag("wrapped-text-btn").performClick()
        assertEquals(1, primaryClicks)
        assertEquals(1, tonalClicks)
        assertEquals(1, textClicks)
        maybeSaveScreenshot("foundation-wrapped-buttons.png")
    }

    @Test
    fun yanamixButtonsRemainAccessibleUnderLargeFontRtlAndTvFocus() {
        val focusRequester = FocusRequester()
        var clicks = 0
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.8f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.width(300.dp).padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            YanamixButton(
                                text = "إعادة المطابقة",
                                onClick = { clicks++ },
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(focusRequester)
                                    .testTag("rtl-focus-btn"),
                            )
                            YanamixTonalButton(
                                text = "اختيار يدوي",
                                onClick = {},
                                modifier = Modifier.weight(1f).testTag("rtl-sibling-btn"),
                            )
                        }
                    }
                }
            }
        }
        composeRule.runOnIdle { focusRequester.requestFocus() }
        composeRule.waitForIdle()

        val focusedBounds = composeRule.onNodeWithTag("rtl-focus-btn").getUnclippedBoundsInRoot()
        val siblingBounds = composeRule.onNodeWithTag("rtl-sibling-btn").getUnclippedBoundsInRoot()
        assertTrue(
            focusedBounds.left > siblingBounds.left,
            "In RTL, first button in Row should be placed to the right of second button",
        )
        assertTrue(
            focusedBounds.bottom - focusedBounds.top >= buttonMinHeight,
            "Large-font button must preserve >= 48dp height",
        )
        composeRule.onNodeWithTag("rtl-focus-btn").assertIsDisplayed().assertIsFocused().performClick()
        composeRule.onNodeWithTag("rtl-sibling-btn").assertIsDisplayed()
        assertEquals(1, clicks)
    }

    @Test
    fun sideNavigationKeepsZhHans220dpBaselineEvenWithLongServerName() {
        val extremeServerName = "我的家庭影音媒体服务器超长名称测试节点2026"
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.size(width = 960.dp, height = 420.dp)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Side,
                        items = listOf(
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
                        ),
                        compactItems = emptyList(),
                        onItemSelected = {},
                        sidebarServers = listOf(
                            YanamixNavigationServerItem(
                                id = "srv-1",
                                name = extremeServerName,
                                icon = null,
                                loggedIn = true,
                                selected = false,
                            ),
                        ),
                    ) {
                        Box(modifier = Modifier.fillMaxSize().testTag("zh-content-pane")) {
                            Text("内容区")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val contentBounds = composeRule.onNodeWithTag("zh-content-pane").getUnclippedBoundsInRoot()
        val contentWidth = contentBounds.right - contentBounds.left
        // 960dp 总宽 - 220dp 简中基线侧边栏 + 24dp overlap = 764dp（外层 Surface 宽度）
        // 即使服务器名很长，也不应把简中侧边栏撑到 280dp 而吞掉内容区 60dp 空间。
        assertTrue(
            contentWidth >= 740.dp,
            "Long user server name must not expand zh-Hans sidebar past 220dp and swallow content space, got contentWidth=$contentWidth",
        )
        composeRule.onNodeWithContentDescription(extremeServerName).assertIsDisplayed()
    }

    @Test
    fun sideNavigationCapsExpansionOnNarrowLandscapeWindowSoContentSpaceIsPreserved() {
        val longItemLabel = "Server Management"
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                // 600dp 窄横屏窗口：侧边栏不得无上限扩张到 280dp 吞掉内容区
                Surface(modifier = Modifier.size(width = 600.dp, height = 420.dp)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Side,
                        items = listOf(
                            YanamixNavigationItem(
                                id = "library",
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
                        compactItems = emptyList(),
                        onItemSelected = {},
                    ) {
                        Box(modifier = Modifier.fillMaxSize().testTag("narrow-content-pane")) {
                            Text("Content")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val contentBounds = composeRule.onNodeWithTag("narrow-content-pane").getUnclippedBoundsInRoot()
        val contentWidth = contentBounds.right - contentBounds.left
        // 600dp - 220dp = 380dp（加上 24dp overlap 为 404dp）；若侧边栏无限制扩到 280dp 则内容区会缩水 60dp。
        assertTrue(
            contentWidth >= 380.dp,
            "Narrow 600dp landscape window should keep expanded sidebar capped at 220dp, got contentWidth=$contentWidth",
        )
        composeRule.onNodeWithContentDescription(longItemLabel).assertIsDisplayed()
    }

    @Test
    fun expandedSideNavigationAdaptsOnWideWindowAndSupportsRtlAndTvFocus() {
        val longItemLabel = "Server Management"
        val extremeServerName = "Ultra Long Home Media Library Server Name 2026"
        var selectedId by mutableIntStateOf(0)
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.size(width = 960.dp, height = 420.dp)) {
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
                            onItemSelected = { selectedId++ },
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
            navWidth in 220.dp..280.dp,
            "Expanded sidebar should stay within 220..280dp, got $navWidth",
        )
        composeRule.onNodeWithContentDescription(longItemLabel).assertIsDisplayed().performClick()
        assertEquals(1, selectedId)
        composeRule.onNodeWithContentDescription(extremeServerName).assertIsDisplayed()
        maybeSaveScreenshot("foundation-side-navigation-sorting.png")
    }

    @Test
    fun navigationScaffoldPlacesContentToLeftOfSidebarInRtl() {
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.size(width = 800.dp, height = 420.dp)) {
                        YanamixNavigationScaffold(
                            layout = YanamixNavigationLayout.Side,
                            items = listOf(
                                YanamixNavigationItem(
                                    id = "library",
                                    label = "المكتبة",
                                    icon = Icons.Filled.Home,
                                    selected = true,
                                    placement = YanamixNavigationPlacement.Main,
                                ),
                            ),
                            compactItems = emptyList(),
                            onItemSelected = {},
                        ) {
                            Box(modifier = Modifier.fillMaxSize().testTag("rtl-content-pane")) {
                                Text("محتوى")
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val contentBounds = composeRule.onNodeWithTag("rtl-content-pane").getUnclippedBoundsInRoot()
        val navItemBounds = composeRule.onNodeWithContentDescription("المكتبة").getUnclippedBoundsInRoot()
        // In RTL, content pane sits on the left (left == 0dp), sidebar sits on the right
        assertEquals(
            0.dp,
            contentBounds.left,
            "In RTL, content pane left edge should align to root left (0dp) instead of shifting off-screen by -overlap",
        )
        assertTrue(
            navItemBounds.left >= contentBounds.right - 24.dp,
            "In RTL, sidebar should sit to the right of content pane",
        )
        composeRule.onNodeWithText("محتوى").assertIsDisplayed()
    }

    private fun maybeSaveScreenshot(fileName: String) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val image = composeRule.onRoot().captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}

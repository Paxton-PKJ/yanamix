package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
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

    private companion object {
        const val FullscreenContentTag = "navigation-scaffold-fullscreen-content"
        const val FullscreenInnerTag = "navigation-scaffold-fullscreen-inner"
    }
}

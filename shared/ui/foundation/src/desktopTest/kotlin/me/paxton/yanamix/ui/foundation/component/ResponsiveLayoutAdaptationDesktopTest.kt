package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSpec
import me.paxton.yanamix.ui.adaptive.AdaptiveScaffold
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalAdaptiveLayoutSpec
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.adaptive.WindowSizeClass
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import org.junit.Rule
import org.junit.Test

class ResponsiveLayoutAdaptationDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun liveWindowResizeUpdatesLayoutSpecNavigationAndPosterDimensions() {
        var hostWidth by mutableStateOf(360.dp)
        var hostHeight by mutableStateOf(640.dp)
        var formFactor by mutableStateOf(UiFormFactor.Handheld)
        var inputMode by mutableStateOf(InputMode.Pointer)
        var observedSpec: AdaptiveLayoutSpec? = null

        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(
                    modifier = Modifier
                        .size(width = hostWidth, height = hostHeight)
                        .testTag(PreviewRootTag),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    AdaptiveScaffold(
                        modifier = Modifier.fillMaxSize(),
                        inputMode = inputMode,
                        uiFormFactor = formFactor,
                    ) {
                        val spec = LocalAdaptiveLayoutSpec.current
                        observedSpec = spec
                        ResponsivePreviewShell(spec = spec)
                    }
                }
            }
        }

        // 1. Compact (360 x 640) -> Bottom navigation, 116dp poster width
        composeRule.waitForIdle()
        assertEquals(WindowSizeClass.Compact, observedSpec?.windowSizeClass)
        assertEquals(116.dp, observedSpec?.posterCardWidth)
        composeRule.onNodeWithTag(FirstPosterTag).assertWidthIsEqualTo(116.dp)
        val compactBounds0 = composeRule.onNodeWithTag("grid-card-0").getUnclippedBoundsInRoot()
        val compactBounds1 = composeRule.onNodeWithTag("grid-card-1").getUnclippedBoundsInRoot()
        assertTrue(compactBounds1.left > compactBounds0.left, "Compact 360dp should fit at least 2 poster columns")
        maybeSaveScreenshot("compact-360.png")

        // 2. Medium (720 x 640) -> Rail navigation, 140dp poster width
        hostWidth = 720.dp
        hostHeight = 640.dp
        composeRule.waitForIdle()
        assertEquals(WindowSizeClass.Medium, observedSpec?.windowSizeClass)
        assertEquals(140.dp, observedSpec?.posterCardWidth)
        composeRule.onNodeWithTag(FirstPosterTag).assertWidthIsEqualTo(140.dp)
        maybeSaveScreenshot("medium-720.png")

        // 3. Expanded (1200 x 720) -> Side navigation, 152dp poster width, two-column details header
        hostWidth = 1200.dp
        hostHeight = 720.dp
        composeRule.waitForIdle()
        assertEquals(WindowSizeClass.Expanded, observedSpec?.windowSizeClass)
        assertEquals(152.dp, observedSpec?.posterCardWidth)
        assertTrue(observedSpec?.useTwoColumnDetailsHeader == true)
        composeRule.onNodeWithTag(FirstPosterTag).assertWidthIsEqualTo(152.dp)
        maybeSaveScreenshot("expanded-1200.png")

        // 4. TV 10-foot (1280 x 720, UiFormFactor.Tv) -> Side navigation, 168dp poster width
        hostWidth = 1280.dp
        hostHeight = 720.dp
        formFactor = UiFormFactor.Tv
        inputMode = InputMode.Remote
        composeRule.waitForIdle()
        assertEquals(true, observedSpec.isTv)
        assertEquals(168.dp, observedSpec.posterCardWidth)
        composeRule.onNodeWithTag(FirstPosterTag).assertWidthIsEqualTo(168.dp)
        maybeSaveScreenshot("tv-1280.png")
    }

    @Test
    fun sideSheetClampsOnCompactViewportAndKeeps360dpOnWideViewport() {
        var hostWidth by mutableStateOf(360.dp)
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.size(width = hostWidth, height = 640.dp)) {
                    YanamixSideSheet(
                        open = true,
                        onDismissRequest = {},
                        scrimContentDescription = "Close sheet",
                    ) {
                        Box(modifier = Modifier.fillMaxSize().testTag(SideSheetInnerTag))
                    }
                }
            }
        }

        composeRule.waitForIdle()
        // 360dp - 48dp min scrim = 312dp
        composeRule.onNodeWithTag(SideSheetInnerTag).assertWidthIsEqualTo(312.dp)

        hostWidth = 800.dp
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SideSheetInnerTag).assertWidthIsEqualTo(360.dp)
    }

    private fun maybeSaveScreenshot(fileName: String) {
        if (System.getenv("YANAMIX_CAPTURE_RESPONSIVE_SCREENSHOTS") != "true") return
        val dir = File("/tmp/responsive-screenshots")
        dir.mkdirs()
        val image = composeRule.onNodeWithTag(PreviewRootTag).captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(dir, fileName))
    }

    companion object {
        private const val PreviewRootTag = "responsive-preview-root"
        private const val FirstPosterTag = "first-adaptive-poster"
        private const val SideSheetInnerTag = "side-sheet-inner"
    }
}

@Composable
private fun ResponsivePreviewShell(spec: AdaptiveLayoutSpec) {
    val navLayout = when {
        spec.isCompact -> YanamixNavigationLayout.Bottom
        spec.isTv || spec.isExpanded -> YanamixNavigationLayout.Side
        else -> YanamixNavigationLayout.Rail
    }
    val navItems = listOf(
        YanamixNavigationItem(
            id = "search",
            label = "Search",
            icon = Icons.Filled.Search,
            selected = false,
            placement = YanamixNavigationPlacement.Top,
        ),
        YanamixNavigationItem(
            id = "servers",
            label = "Servers",
            icon = Icons.Filled.Dns,
            selected = false,
        ),
        YanamixNavigationItem(
            id = "library",
            label = "Library",
            icon = Icons.Filled.VideoLibrary,
            selected = true,
        ),
        YanamixNavigationItem(
            id = "favorites",
            label = "Favorites",
            icon = Icons.Filled.Favorite,
            selected = false,
        ),
        YanamixNavigationItem(
            id = "settings",
            label = "Settings",
            icon = Icons.Filled.Settings,
            selected = false,
            placement = YanamixNavigationPlacement.Bottom,
        ),
    )

    YanamixNavigationScaffold(
        layout = navLayout,
        items = navItems,
        compactItems = navItems.filter { it.id == "servers" || it.id == "library" },
        onItemSelected = {},
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(spec.sectionSpacing),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = spec.pageHorizontalPadding, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (spec.isTv) "TV 10-foot (${spec.windowWidth.value.toInt()}dp)"
                    else "${spec.windowSizeClass.name} (${spec.windowWidth.value.toInt()}dp)",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "Nav: ${navLayout.name} · Poster: ${spec.posterCardWidth.value.toInt()}dp",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            // Sample adaptive poster strip to verify exact MediaPoster width scaling
            Row(
                modifier = Modifier.padding(horizontal = spec.pageHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(spec.itemSpacing),
            ) {
                MediaPoster(
                    images = emptyList(),
                    title = "Featured Item",
                    subtitle = "2026",
                    modifier = Modifier.testTag("first-adaptive-poster"),
                )
            }

            // Adaptive grid using default LocalAdaptiveLayoutSpec padding & spacing
            YanamixMediaGrid(
                minCellWidth = spec.posterCardWidth,
                modifier = Modifier.weight(1f),
            ) {
                items(12) { index ->
                    Box(
                        modifier = Modifier
                            .testTag("grid-card-$index")
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(12.dp),
                        contentAlignment = Alignment.BottomStart,
                    ) {
                        Text(
                            text = "Media #${index + 1}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

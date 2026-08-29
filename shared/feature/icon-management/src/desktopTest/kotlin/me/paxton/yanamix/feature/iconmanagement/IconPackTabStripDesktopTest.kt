package me.paxton.yanamix.feature.iconmanagement

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackId
import org.junit.Rule
import org.junit.Test

class IconPackTabStripDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun unselectedTabShowsPageBackgroundInsteadOfItsOwnColorLayer() {
        setContent()

        val unselected = composeRule.onNodeWithTag(iconPackTabTestTag(UnselectedPackId))
            .captureToImage()
            .toAwtImage()

        // 取标签左缘一列像素（远离选中标签的抬升阴影）：未选中标签不铺任何底色，应当逐点等于页面背景色。
        listOf(2, unselected.height / 2, unselected.height - 3).forEach { y ->
            assertEquals(
                PageBackground.toArgb(),
                unselected.getRGB(2, y),
                "未选中标签 (2, $y) 应透出页面背景色，不应自造一层底色",
            )
        }
    }

    @Test
    fun selectedTabKeepsItsOwnSurfaceColor() {
        setContent()

        val selected = composeRule.onNodeWithTag(iconPackTabTestTag(SelectedPackId))
            .captureToImage()
            .toAwtImage()

        // 选中标签底部两侧圆角为直角，取其底部左右角确认它确实铺了自己的底色（与上一条构成两面断言）。
        assertEquals(
            TabSurface.toArgb(),
            selected.getRGB(2, selected.height - 2),
            "选中标签应铺 surfaceContainerHigh 底色",
        )
    }

    @Test
    fun selectedPackIndicatorSitsInsideTabWithGapsToBottomAndSides() {
        setContent()

        val selected = composeRule.onNodeWithTag(iconPackTabTestTag(SelectedPackId))
            .captureToImage()
            .toAwtImage()
        val centerX = selected.width / 2
        val indicatorY = selected.height - with(composeRule.density) { 7.dp.roundToPx() }

        assertEquals(
            Indicator.toArgb(),
            selected.getRGB(centerX, indicatorY),
            "指示条应画在标签内部底部（距底边 6dp 处）",
        )
        assertEquals(
            TabSurface.toArgb(),
            selected.getRGB(centerX, selected.height - 2),
            "指示条与标签底边之间必须留空隙，底边处应仍是标签底色",
        )
        assertEquals(
            TabSurface.toArgb(),
            selected.getRGB(2, indicatorY),
            "指示条左侧必须留空隙，标签左缘处应仍是标签底色",
        )
        assertEquals(
            TabSurface.toArgb(),
            selected.getRGB(selected.width - 3, indicatorY),
            "指示条右侧必须留空隙，标签右缘处应仍是标签底色",
        )
    }

    @Test
    fun edgeTabKeepsRoomInsideTheStripForItsElevationShadow() {
        setContent()

        val strip = composeRule.onNodeWithTag(IconPackTabStripTestTag).getUnclippedBoundsInRoot()
        val firstTab = composeRule.onNodeWithTag(iconPackTabTestTag(UnselectedPackId))
            .getUnclippedBoundsInRoot()

        // LazyRow 裁掉越界绘制，所以首个标签必须与标签条左边界、上边界留出阴影余量，
        // 否则边缘标签的抬升阴影会被裁成单边。末尾余量由同一处 contentPadding 的 end 提供。
        assertTrue(
            firstTab.left - strip.left >= 4.dp,
            "首个标签需与标签条左边界留出阴影余量：strip=$strip tab=$firstTab",
        )
        assertTrue(
            firstTab.top - strip.top >= 4.dp,
            "标签上方需留出阴影余量：strip=$strip tab=$firstTab",
        )
    }

    @Test
    fun pageOptionsButtonLivesInTopBarActionsNotInPageContent() {
        setContent()

        composeRule.onNodeWithContentDescription(PageOptions).assertDoesNotExist()
    }

    @Test
    fun topBarActionsExposeAddAndUpdateAllEntries() {
        composeRule.setContent {
            MaterialTheme(colorScheme = TestColorScheme) {
                IconManagementTopBarActions(
                    state = contentState(),
                    onImportPack = {},
                    onUpdateAll = {},
                    tint = Color.Black,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(PageOptions).performClick()
        composeRule.onNodeWithText(AddPack).assertExists()
        composeRule.onNodeWithText(UpdateAllPacks).assertExists()
    }

    private fun setContent() {
        composeRule.setContent {
            MaterialTheme(colorScheme = TestColorScheme) {
                Box(
                    modifier = Modifier
                        .width(640.dp)
                        .height(480.dp)
                        .background(PageBackground),
                ) {
                    IconManagementScreen(
                        mode = IconManagementMode.ManageOnly,
                        state = contentState(),
                        onRetry = {},
                        onBack = {},
                        onUpdatePack = {},
                        onDeleteSelectedPack = {},
                        onSelectPack = {},
                        onReorderPacks = {},
                        onQueryChange = {},
                        onPickIcon = {},
                        onVisibleIconsChanged = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun contentState(): IconManagementUiState.Content = IconManagementUiState.Content(
        packs = listOf(
            iconPack(UnselectedPackId, "包甲"),
            iconPack(SelectedPackId, "包乙"),
        ),
        selectedPackId = SelectedPackId,
    )

    // 图标留空：本测试只看标签条的底色与指示条，不引入任何图片加载。
    private fun iconPack(id: String, name: String): IconPack = IconPack(
        id = IconPackId(id),
        sourceUrl = "https://example.test/$id.json",
        name = name,
        description = null,
        icons = emptyList(),
    )

    private companion object {
        const val UnselectedPackId = "pack-a"
        const val SelectedPackId = "pack-b"
        const val PageOptions = "图标管理选项"
        const val AddPack = "添加图标包"
        const val UpdateAllPacks = "更新所有图标包"

        val PageBackground = Color(0xFFFF00FF)
        val TabSurface = Color(0xFF0000FF)
        val Indicator = Color(0xFFFF0000)
        val TestColorScheme = lightColorScheme(
            primary = Indicator,
            surfaceContainerHigh = TabSurface,
        )
    }
}

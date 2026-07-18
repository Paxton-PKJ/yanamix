package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import org.junit.Rule
import org.junit.Test

class ServerManagementDialogLayoutDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aggregationRowsUseMinimumTouchHeightWithoutExtraListGap() {
        val servers = testServers(6)
        setContent {
            AggregationServerManagerSheet(
                servers = servers,
                onParticipatesChange = { _, _ -> },
                onDismiss = {},
            )
        }

        val first = composeRule.onNodeWithContentDescription(servers[0].name)
            .getUnclippedBoundsInRoot()
        val second = composeRule.onNodeWithContentDescription(servers[1].name)
            .getUnclippedBoundsInRoot()

        assertEquals(48.dp, first.bottom - first.top, "聚合服务器行只保留 Material 最小触控高度")
        assertEquals(0.dp, second.top - first.bottom, "聚合服务器列表不应叠加额外行距")
        saveDialogScreenshot("aggregation-compact-rows.png", dialogTitle = "聚合服务器管理")
    }

    @Test
    fun tagEditorCloseActionStaysAtBottomRightWhenContentScrolls() {
        val server = testServers(1).single()
        val tags = List(36) { index -> "标签 $index" }
        setContent {
            ServerTagEditorPanel(
                editor = ServerTagEditorUiState(
                    serverId = server.id,
                    serverName = server.name,
                    tags = tags,
                    lastPersistedTags = tags,
                ),
                systemTags = emptyList(),
                onTagsChanged = {},
                onDismiss = {},
            )
        }

        val close = composeRule.onNodeWithText("关闭")
        val before = close.getUnclippedBoundsInRoot()
        val scroller = composeRule.onNode(hasScrollAction())
        val contentBefore = scroller.getUnclippedBoundsInRoot()

        scroller.performTouchInput { swipeUp() }
        composeRule.waitForIdle()

        val after = close.getUnclippedBoundsInRoot()
        assertEquals(before, after, "内容滚动不得带动底部关闭操作")
        assertTrue(before.left >= 320.dp, "关闭操作应位于 640dp 测试视口右半侧：$before")
        assertTrue(before.top >= contentBefore.bottom, "关闭操作应位于可滚动内容下方：close=$before content=$contentBefore")
        saveDialogScreenshot("tag-editor-fixed-close.png", dialogTitle = "编辑标签 · ${server.name}")
    }

    @Test
    fun tagEditorSingleLineContentKeepsCloseActionAtDialogBottomRight() {
        val server = testServers(1).single()
        setContent {
            ServerTagEditorPanel(
                editor = ServerTagEditorUiState(
                    serverId = server.id,
                    serverName = server.name,
                    tags = emptyList(),
                    lastPersistedTags = emptyList(),
                ),
                systemTags = listOf("聚合", "钉住"),
                onTagsChanged = {},
                onDismiss = {},
            )
        }

        val dialog = composeRule.onNodeWithTag(ServerTagEditorDialogTestTag)
            .getUnclippedBoundsInRoot()
        val close = composeRule.onNodeWithText("关闭")
            .getUnclippedBoundsInRoot()
        val trailingInset = dialog.right - close.right
        val bottomInset = dialog.bottom - close.bottom

        saveDialogScreenshot("tag-editor-single-line-close.png", dialogTitle = "编辑标签 · ${server.name}")
        assertEquals(
            trailingInset,
            bottomInset,
            "单行内容时关闭操作应使用相同的右侧与底部标准边距：dialog=$dialog close=$close",
        )
    }

    @Test
    fun longTagKeepsRemoveActionVisible() {
        val server = testServers(1).single()
        val longTag = "超长服务器标签".repeat(40)
        setContent {
            ServerTagEditorPanel(
                editor = ServerTagEditorUiState(
                    serverId = server.id,
                    serverName = server.name,
                    tags = listOf(longTag),
                    lastPersistedTags = listOf(longTag),
                ),
                systemTags = emptyList(),
                onTagsChanged = {},
                onDismiss = {},
            )
        }

        composeRule.onNodeWithContentDescription("删除标签 $longTag")
            .assertIsDisplayed()
        saveDialogScreenshot("tag-editor-long-tag.png", dialogTitle = "编辑标签 · ${server.name}")
    }

    private fun setContent(content: @androidx.compose.runtime.Composable () -> Unit) {
        composeRule.setContent {
            MaterialTheme {
                androidx.compose.material3.Surface(
                    modifier = Modifier.size(width = 640.dp, height = 480.dp),
                ) {
                    content()
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun saveDialogScreenshot(fileName: String, dialogTitle: String) {
        val image = composeRule.onNode(
            isRoot() and hasAnyDescendant(hasText(dialogTitle)),
        ).captureToImage().toAwtImage()
        val colors = buildSet {
            for (y in 0 until image.height) {
                for (x in 0 until image.width) {
                    add(image.getRGB(x, y))
                }
            }
        }
        assertTrue(colors.size > 1, "dialog screenshot is monochrome")

        val output = File("build/reports/server-management-dialog-layout/$fileName").absoluteFile
        output.parentFile.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }

    private fun testServers(count: Int): List<ServerProfile> = List(count) { index ->
        ServerProfile(
            id = ServerId("dialog-server-$index"),
            name = "服务器 $index",
            baseUrl = "https://server-$index.example.test",
            type = ServerType.Emby,
            loggedIn = true,
            participatesInAggregation = index % 2 == 0,
        )
    }
}

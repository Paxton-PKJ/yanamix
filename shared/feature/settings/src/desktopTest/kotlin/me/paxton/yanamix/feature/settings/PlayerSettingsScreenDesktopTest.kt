package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import kotlin.test.assertTrue
import me.paxton.yanamix.data.player.PlayerCacheOptions
import org.junit.Rule
import org.junit.Test

/**
 * 「播放器」子页缓存分组的说明文案落点。
 *
 * 三项**各自控制什么**拆在各行 summary（读者不必把一整段小字对应回哪一行）；而**生效时机**是
 * 三项共有的语义，放在分组级 SectionHint 说一次（每行重复三遍属噪音）。本测试守住：
 *
 * 1. 三行各自都有自己的专属说明，不是被删掉或又被并回一整段。
 * 2. 生效时机在页面上**至少出现一次**——这是 ADR-0048 的明确要求（"页面文案明示该语义"）：
 *    这些值在播放器实例创建时写入 mpv，改完当前播放不会变化，不说明用户会以为设置没生效。
 *    不断言具体出现次数，那是文案编排的自由。
 *
 * 用 backend = null 渲染（移动端形态）：该形态下后端分组整组不渲染，页面只剩缓存三行，
 * 断言不会被后端分组自己的说明文案干扰。
 */
class PlayerSettingsScreenDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun cacheGroupStatesWhenChangesTakeEffect() {
        setContent()

        listOf("内存前向缓冲", "内存后向缓冲", "磁盘缓存上限").forEach { title ->
            composeRule.onNodeWithText(title).assertIsDisplayed()
        }

        // 至少一处告知生效时机（分组级或行级均可）；0 处即该语义从页面上丢失。
        assertTrue(
            composeRule.onAllNodesWithText("生效", substring = true).fetchSemanticsNodes().isNotEmpty(),
            "the cache group must tell the user when a change takes effect (ADR-0048)",
        )
    }

    @Test
    fun eachCacheRowExplainsWhatItControls() {
        setContent()

        // 各行的专属说明：前向讲预读量、后向讲内存保留量、磁盘讲写入临时文件。用关键短语而非
        // 整句断言，允许后续润色措辞，但不允许某一行退化成"没说自己控制什么"。
        listOf("预读", "内存保留", "临时文件").forEach { phrase ->
            composeRule.onNodeWithText(phrase, substring = true).assertIsDisplayed()
        }
    }

    private fun setContent() {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 900.dp)) {
                    PlayerSettingsScreen(
                        // 移动端形态：后端分组不渲染，页面只剩缓存三行。
                        backend = null,
                        onBackendSelected = {},
                        cacheConfig = PlayerCacheOptions.Mobile.defaults,
                        cacheOptions = PlayerCacheOptions.Mobile,
                        onForwardSelected = {},
                        onBackwardSelected = {},
                        onDiskLimitSelected = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}

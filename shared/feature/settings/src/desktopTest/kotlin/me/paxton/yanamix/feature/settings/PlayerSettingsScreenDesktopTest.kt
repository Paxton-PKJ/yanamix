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
import kotlin.test.assertEquals
import me.paxton.yanamix.data.player.PlayerCacheOptions
import org.junit.Rule
import org.junit.Test

/**
 * 「播放器」子页缓存分组的说明文案落点。
 *
 * 此前三项的说明是分组上方一整段小字，读者需自己把「前向 / 后向 / 磁盘」对应到下面哪一行；
 * 现改为拆进各行 summary。本测试守住两件事：
 *
 * 1. **文案确实落到了行上**，不是被删掉了——三行各自要有自己的说明。
 * 2. **生效时机三行都写**。这是 ADR-0048 的明确要求（"页面文案明示该语义"）：这些值在播放器
 *    实例创建时写入 mpv，改完当前播放不会变化；只写一行等于让另两行的用户去猜。
 *
 * 用 backend = null 渲染（移动端形态）：该形态下后端分组整组不渲染，页面只剩缓存三行，
 * 计数断言不会被后端分组自己的说明文案干扰。
 */
class PlayerSettingsScreenDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun everyCacheRowCarriesItsOwnSummaryIncludingWhenItTakesEffect() {
        setContent()

        listOf("内存前向缓冲", "内存后向缓冲", "磁盘缓存上限").forEach { title ->
            composeRule.onNodeWithText(title).assertIsDisplayed()
        }

        // 三行各带一次生效时机；出现 1 次说明又被集中到了分组级说明里，0 次说明被整段删掉了。
        assertEquals(
            3,
            composeRule.onAllNodesWithText("下次进入播放页生效", substring = true)
                .fetchSemanticsNodes().size,
            "each of the three cache rows must state when the change takes effect (ADR-0048)",
        )
    }

    @Test
    fun eachCacheRowExplainsWhatItControls() {
        setContent()

        // 各行的专属说明：前向讲预读量、后向讲内存保留量、磁盘讲写入临时文件。用关键短语而非
        // 整句断言，允许后续润色措辞，但不允许某一行退化成"只有生效时机、没说自己控制什么"。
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

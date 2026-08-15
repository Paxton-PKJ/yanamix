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
 * 「播放器」子页缓存分组的呈现与文案落点。
 *
 * 缓存四项对应 mpv 原生 demuxer cache 的四个参数，文案必须与该模型一致——写成"三个独立缓存池"
 * 或承诺 mpv 保证不了的行为（如"保证缓存满指定时长"、"固定容量的磁盘缓存"）会让用户按错误的
 * 心智模型调参。本测试守住：
 *
 * 1. 四行都在，各自有专属说明。
 * 2. 前向容量行说明"取先触达者"——这是 mpv 的实际行为，缺了它用户会以为时长档位是硬保证。
 * 3. 磁盘缓存行**不出现任何容量档位文案**：mpv 无限制该文件大小的选项（ADR-0048 v2.0）。
 * 4. 生效时机在页面上至少出现一次（ADR-0048 要求"页面文案明示"）。
 * 5. 缓存分组在 cacheConfig 为 null 时整组不渲染——后端不消费该设置时不给假开关。
 */
class PlayerSettingsScreenDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun cacheGroupShowsFourRowsAndStatesWhenChangesTakeEffect() {
        setContent()

        listOf("前向预读时长", "前向缓存容量上限", "回退缓存容量", "磁盘缓存").forEach { title ->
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

        // 各行的专属说明。断言用**各行独有**的短语，不能用"预读"这类跨行共有的词——前向两行
        // 本就都在讲同一段预读（时长与容量是它的两个并列约束），共有词会匹配到多个节点。
        // 用关键短语而非整句断言，允许润色措辞，但不允许某行退化成"没说自己控制什么"。
        listOf("最多预读多久", "占用内存的上限", "已播放", "临时文件").forEach { phrase ->
            composeRule.onNodeWithText(phrase, substring = true).assertIsDisplayed()
        }
    }

    @Test
    fun cacheCopyDoesNotPromiseGuaranteesMpvCannotMake() {
        setContent()

        // 前向时长与容量是并列约束、取先触达者（mpv: "stop reading additional packets as soon as
        // one of the limits is reached"）。页面必须说明这一点，否则用户会把时长档位当硬保证。
        assertTrue(
            composeRule.onAllNodesWithText("先触达", substring = true).fetchSemanticsNodes().isNotEmpty(),
            "forward capacity must be described as a co-equal limit, not a derived value",
        )

        // 磁盘缓存只是换存储介质，mpv 无任何限制该文件大小的选项，故页面上不得出现容量档位。
        listOf("256 MB", "512 MB", "1 GB", "2 GB", "4 GB").forEach { size ->
            assertTrue(
                composeRule.onAllNodesWithText("磁盘缓存 $size", substring = true).fetchSemanticsNodes().isEmpty(),
                "disk cache must be a plain toggle with no capacity semantics (ADR-0048 v2.0); found $size",
            )
        }
    }

    @Test
    fun cacheGroupIsAbsentWhenNoBackendConsumesIt() {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 900.dp)) {
                    PlayerSettingsScreen(
                        backend = null,
                        onBackendSelected = {},
                        // 自构建 mpv 后端沿用其内置缓存行为，不消费该设置（ADR-0048 v2.0）。
                        cacheConfig = null,
                        cacheOptions = PlayerCacheOptions.Mobile,
                        onForwardDurationSelected = {},
                        onForwardCapacitySelected = {},
                        onBackwardCapacitySelected = {},
                        onDiskCacheEnabledChange = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        listOf("播放缓存", "前向预读时长", "磁盘缓存").forEach { title ->
            assertTrue(
                composeRule.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty(),
                "the cache group must not render when no backend consumes it; found \"$title\"",
            )
        }
    }

    private fun setContent() {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 900.dp)) {
                    PlayerSettingsScreen(
                        // 后端分组不渲染，页面只剩缓存四行，断言不被后端分组的文案干扰。
                        backend = null,
                        onBackendSelected = {},
                        cacheConfig = PlayerCacheOptions.Desktop.defaults,
                        cacheOptions = PlayerCacheOptions.Desktop,
                        onForwardDurationSelected = {},
                        onForwardCapacitySelected = {},
                        onBackwardCapacitySelected = {},
                        onDiskCacheEnabledChange = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}

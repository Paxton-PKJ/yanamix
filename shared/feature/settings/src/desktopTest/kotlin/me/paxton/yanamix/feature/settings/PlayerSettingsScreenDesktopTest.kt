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
import me.paxton.yanamix.data.player.PlayerCacheStorageChoice
import org.junit.Rule
import org.junit.Test

/**
 * 「播放器」子页缓存分组的呈现与文案落点。
 *
 * 缓存项对应 mpv 原生 demuxer cache 参数，文案与**可见性**都必须与该模型一致。核心是
 * ADR-0048 v2.1 要消除的语义偏差：`demuxer-max-bytes` / `demuxer-max-back-bytes` 只在内存模式下
 * 等价于"媒体数据最多占多少"，开启 `cache-on-disk` 后它们转而约束 packet metadata——同一个
 * 「128 MB」会悄然变成另一种含义。本测试守住：
 *
 * 1. 内存模式：时长 + 存储 + 两个容量四行都在，各自有专属说明。
 * 2. **磁盘模式：两个容量行整体消失**，改为显示「临时文件缓存上限」（v2.2）。
 * 3. 前向容量行说明"取先触达者"——这是 mpv 的实际行为，缺了它用户会以为时长档位是硬保证。
 * 4. 临时文件上限文案必须写明「本次播放」——它不是可循环复用的磁盘缓存池。
 * 5. 生效时机在页面上至少出现一次（ADR-0048 要求"页面文案明示"）。
 * 6. 缓存分组在 cacheConfig 为 null 时整组不渲染——后端不消费该设置时不给假开关。
 */
class PlayerSettingsScreenDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun memoryStorageShowsDurationAndBothCapacitiesAndStatesWhenChangesTakeEffect() {
        setContent(PlayerCacheStorageChoice.Memory)

        listOf("前向预读时长", "缓存存储", "前向缓存容量上限", "回退缓存容量").forEach { title ->
            composeRule.onNodeWithText(title).assertIsDisplayed()
        }

        // 至少一处告知生效时机（分组级或行级均可）；0 处即该语义从页面上丢失。
        assertTrue(
            composeRule.onAllNodesWithText("生效", substring = true).fetchSemanticsNodes().isNotEmpty(),
            "the cache group must tell the user when a change takes effect (ADR-0048)",
        )
    }

    @Test
    fun eachMemoryModeRowExplainsWhatItControls() {
        setContent(PlayerCacheStorageChoice.Memory)

        // 各行的专属说明。断言用**各行独有**的短语，不能用"预读"这类跨行共有的词——前向两行
        // 本就都在讲同一段预读（时长与容量是它的两个并列约束），共有词会匹配到多个节点。
        listOf("最多预读多久", "占用内存的上限", "已播放内容的内存保留量").forEach { phrase ->
            composeRule.onNodeWithText(phrase, substring = true).assertIsDisplayed()
        }
    }

    @Test
    fun tempFileStorageHidesTheMemoryCapacityRowsAndShowsTheFileLimit() {
        setContent(PlayerCacheStorageChoice.TempFile)

        // 磁盘模式下这两个 mpv 参数约束的是 packet metadata，不再是"媒体数据最多占多少"。
        // 继续展示用户设的 128 MB / 64 MB 即误导，故整行不渲染（ADR-0048 v2.1）。
        listOf("前向缓存容量上限", "回退缓存容量").forEach { title ->
            assertTrue(
                composeRule.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty(),
                "\"$title\" must not render in temp-file mode: it no longer means media data size",
            )
        }

        // 前向预读时长在两种模式下含义一致（cache-secs），必须保留。
        composeRule.onNodeWithText("前向预读时长").assertIsDisplayed()
        // 临时文件上限只在本模式出现（ADR-0048 v2.2）。
        composeRule.onNodeWithText("临时文件缓存上限").assertIsDisplayed()
    }

    @Test
    fun tempFileLimitIsScopedToASinglePlaybackNotAReusablePool() {
        setContent(PlayerCacheStorageChoice.TempFile)

        // 文案必须写明「本次播放」：mpv 的缓存文件只增不减、媒体关闭即删除，不跨集也不跨启动。
        // 少了这个限定，用户会以为那是一块可循环复用的磁盘缓存池。
        composeRule.onNodeWithText("本次播放", substring = true).assertIsDisplayed()
        // 存储行与上限行都必须说明达到上限 / 空间不足后会停止写入，否则用户不知道缓存为何
        // 不再增长。两行都出现是合理的（各自从自己的角度讲同一件事），故断言"至少一处"。
        assertTrue(
            composeRule.onAllNodesWithText("停止继续写入", substring = true).fetchSemanticsNodes().isNotEmpty(),
            "temp-file mode must state that writing stops at the limit / when space runs low",
        )
    }

    @Test
    fun cacheCopyDoesNotPromiseGuaranteesMpvCannotMake() {
        setContent(PlayerCacheStorageChoice.Memory)

        // 前向时长与容量是并列约束、取先触达者（mpv: "stop reading additional packets as soon as
        // one of the limits is reached"）。页面必须说明这一点，否则用户会把时长档位当硬保证。
        assertTrue(
            composeRule.onAllNodesWithText("先触达", substring = true).fetchSemanticsNodes().isNotEmpty(),
            "forward capacity must be described as a co-equal limit, not a derived value",
        )
    }

    @Test
    fun memoryStorageNeverMentionsTheTempFileLimit() {
        setContent(PlayerCacheStorageChoice.Memory)

        // 临时文件上限只约束磁盘模式；内存模式下展示它属于无意义的旋钮。
        assertTrue(
            composeRule.onAllNodesWithText("临时文件缓存上限").fetchSemanticsNodes().isEmpty(),
            "the temp-file limit must not render in memory mode",
        )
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
                        onStorageSelected = {},
                        onTempFileLimitSelected = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        listOf("播放缓存", "前向预读时长", "缓存存储").forEach { title ->
            assertTrue(
                composeRule.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty(),
                "the cache group must not render when no backend consumes it; found \"$title\"",
            )
        }
    }

    private fun setContent(storage: PlayerCacheStorageChoice) {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 900.dp)) {
                    PlayerSettingsScreen(
                        // 后端分组不渲染，页面只剩缓存行，断言不被后端分组的文案干扰。
                        backend = null,
                        onBackendSelected = {},
                        cacheConfig = PlayerCacheOptions.Desktop.defaults.copy(storage = storage),
                        cacheOptions = PlayerCacheOptions.Desktop,
                        onForwardDurationSelected = {},
                        onForwardCapacitySelected = {},
                        onBackwardCapacitySelected = {},
                        onStorageSelected = {},
                        onTempFileLimitSelected = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}

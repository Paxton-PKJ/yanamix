package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import kotlin.test.assertTrue
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheStorageChoice
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import org.junit.Rule
import org.junit.Test

/**
 * 「播放器」子页「播放缓冲」分组的呈现与文案落点。
 *
 * 缓冲项对应 mpv 原生 demuxer cache 参数（UI 统一称"缓冲"），文案与**可见性**都必须与该模型
 * 一致。核心是
 * ADR-0048 v2.1 要消除的语义偏差：`demuxer-max-bytes` / `demuxer-max-back-bytes` 只在内存模式下
 * 等价于"媒体数据最多占多少"，开启 `cache-on-disk` 后它们转而约束 packet metadata——同一个
 * 「128 MB」会悄然变成另一种含义。本测试守住：
 *
 * 1. 内存模式：存储 + 时长 + 两个容量四行都在（存储在最前），各自有专属说明。
 * 2. **本地存储模式：两个容量行整体消失**，改为显示「本地存储缓冲上限」（v2.2）。
 * 3. 前向容量行说明"取先触达者"——这是 mpv 的实际行为，缺了它用户会以为时长档位是硬保证。
 * 4. 本地存储上限文案必须写明「本次播放」——它不是可循环复用的本地缓存池。
 * 5. 生效时机在页面上至少出现一次（ADR-0048 要求"页面文案明示"）。
 * 6. 该分组在 cacheConfig 为 null 时整组不渲染——后端不消费该设置时不给假开关。
 */
class PlayerSettingsScreenDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun memoryStorageShowsDurationAndBothCapacitiesAndStatesWhenChangesTakeEffect() {
        setContent(PlayerCacheStorageChoice.Memory)

        listOf("缓冲存储", "前向缓冲时长", "前向缓冲容量上限", "回退缓冲容量").forEach { title ->
            composeRule.onNodeWithText(title).assertIsDisplayed()
        }

        // 至少一处告知生效时机（分组级或行级均可）；0 处即该语义从页面上丢失。
        assertTrue(
            composeRule.onAllNodesWithText("生效", substring = true).fetchSemanticsNodes().isNotEmpty(),
            "the buffer group must tell the user when a change takes effect (ADR-0048)",
        )
    }

    @Test
    fun storageRowComesBeforeTheDurationRow() {
        setContent(PlayerCacheStorageChoice.Memory)

        // 「缓冲存储」必须在最前：它决定后面哪些行出现（内存→两个容量上限；本地存储→文件上限）。
        // 断言纵向落位而非源码顺序——用 top 坐标比较，重排后本用例即失败。
        val storageTop = composeRule.onNodeWithText("缓冲存储")
            .getUnclippedBoundsInRoot().top
        val durationTop = composeRule.onNodeWithText("前向缓冲时长")
            .getUnclippedBoundsInRoot().top
        assertTrue(
            storageTop < durationTop,
            "\"缓冲存储\" must render above \"前向缓冲时长\" (got $storageTop vs $durationTop)",
        )
    }

    @Test
    fun eachMemoryModeRowExplainsWhatItControls() {
        setContent(PlayerCacheStorageChoice.Memory)

        // 各行的专属说明。断言用**各行独有**的短语，不能用"缓冲"这类跨行共有的词——前向两行
        // 本就都在讲同一段缓冲（时长与容量是它的两个并列约束），共有词会匹配到多个节点。
        // 前向时长行的文案已随 ADR-0048 v2.3 措辞统一为「当前播放位置之后的缓冲时长」
        //（33324064），不再使用旧词「最多预读多久」。
        listOf("当前播放位置之后的缓冲时长", "占用内存的上限", "已播放内容的内存保留量").forEach { phrase ->
            composeRule.onNodeWithText(phrase, substring = true).assertIsDisplayed()
        }
    }

    @Test
    fun tempFileStorageHidesTheMemoryCapacityRowsAndShowsTheFileLimit() {
        setContent(PlayerCacheStorageChoice.TempFile)

        // 本地存储模式下这两个 mpv 参数约束的是 packet metadata，不再是"媒体数据最多占多少"。
        // 继续展示用户设的 128 MB / 64 MB 即误导，故整行不渲染（ADR-0048 v2.1）。
        listOf("前向缓冲容量上限", "回退缓冲容量").forEach { title ->
            assertTrue(
                composeRule.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty(),
                "\"$title\" must not render in temp-file mode: it no longer means media data size",
            )
        }

        // 前向缓冲时长在两种模式下含义一致（cache-secs），必须保留。
        composeRule.onNodeWithText("前向缓冲时长").assertIsDisplayed()
        // 本地存储上限只在本模式出现（ADR-0048 v2.2）。
        composeRule.onNodeWithText("本地存储缓冲上限").assertIsDisplayed()
    }

    @Test
    fun tempFileLimitIsScopedToASinglePlaybackNotAReusablePool() {
        setContent(PlayerCacheStorageChoice.TempFile)

        // 文案必须写明「本次播放」：mpv 的缓冲文件只增不减、媒体关闭即删除，不跨集也不跨启动。
        // 少了这个限定，用户会以为那是一块可循环复用的本地缓存池。
        composeRule.onNodeWithText("本次播放", substring = true).assertIsDisplayed()
        // 上限行必须整句说明上限语义：达到上限后停止写入、已缓冲内容仍可用（33324064 之后的现行文案，
        // 旧的「停止继续写入」片段断言已随之陈旧）。整句断言而非片段，避免只命中半句话就算通过。
        composeRule.onNodeWithText(
            "本次播放缓冲文件的最大体量；达到上限后停止写入，已缓冲内容仍可用。",
            substring = true,
        ).assertIsDisplayed()
        // 存储行从自己的角度说明同一件事：达上限 / 磁盘不足时改用内存、退出播放即删除。
        composeRule.onNodeWithText(
            "达到上限或磁盘不足时改用内存，退出播放即删除",
            substring = true,
        ).assertIsDisplayed()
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

        // 本地存储上限只约束该模式；内存模式下展示它属于无意义的旋钮。
        assertTrue(
            composeRule.onAllNodesWithText("本地存储缓冲上限").fetchSemanticsNodes().isEmpty(),
            "the temp-file limit must not render in memory mode",
        )
    }

    @Test
    fun cacheGroupIsAbsentWhenNoBackendConsumesIt() {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 900.dp)) {
                    PlayerSettingsScreen(
                        // Android/TV 的 MediaMP ExoPlayer 不消费桌面 mpv 配置。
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

        listOf("播放缓冲", "缓冲存储", "前向缓冲时长", "Anime4K画质增强", "自定义 mpv 参数").forEach { title ->
            assertTrue(
                composeRule.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty(),
                "the buffer group must not render when no backend consumes it; found \"$title\"",
            )
        }
    }

    @Test
    fun desktopSettingsHaveNoBackendSelector() {
        setContent(PlayerCacheStorageChoice.Memory)

        listOf("播放后端", "mpv（经典）", "MediaMP（推荐）").forEach { title ->
            assertTrue(composeRule.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun desktopEngineSettingsKeepEnhancementAndCustomMpvOptions() {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 900.dp)) {
                    PlayerSettingsScreen(
                        cacheConfig = null,
                        cacheOptions = PlayerCacheOptions.Desktop,
                        onForwardDurationSelected = {},
                        onForwardCapacitySelected = {},
                        onBackwardCapacitySelected = {},
                        onStorageSelected = {},
                        onTempFileLimitSelected = {},
                        engineSettings = PlayerEngineSettings(),
                    )
                }
            }
        }

        composeRule.onNodeWithText("Anime4K画质增强").assertIsDisplayed()
        composeRule.onNodeWithText("自定义 mpv 参数").assertIsDisplayed()
    }

    private fun setContent(storage: PlayerCacheStorageChoice) {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 900.dp)) {
                    PlayerSettingsScreen(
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

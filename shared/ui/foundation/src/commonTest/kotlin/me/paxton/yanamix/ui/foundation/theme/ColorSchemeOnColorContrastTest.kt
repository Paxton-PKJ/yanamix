package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 调色板 `on*` 配对色的可读性不变量。
 *
 * 起因：详情页播放按钮把进度段画成 `primaryContainer`、未播放段画成 `primary`，但文案两段
 * 都取 `onPrimary`，进度扫过文字时对比度只有约 1.5:1（暗色）/ 1.2:1（亮色），文字近乎不可读。
 * 修法是各段取所压底色的配对 `on` 色，而这条修法成立的前提就是本测试锁定的东西：
 * **每个容器色与它的配对 on 色都达 [MinReadableContrastRatio]**。
 *
 * 因此本测试不是「顺手加的对比度体检」，而是那处修复的前置条件：一旦后续调色板改动让某个
 * 配对跌破阈值，按钮会再次出现同类问题，此处先失败。
 *
 * 阈值取 [MinReadableContrastRatio]（WCAG 2.1 AA 正文 4.5:1），与页面前景自适应同口径，
 * 不另立标准（见 ADR-0050）。
 */
class ColorSchemeOnColorContrastTest {

    /** 手工基础方案之外再覆盖几个种子色，确认动态取色路径同样满足配对可读性。 */
    private val seeds = listOf(
        Color(0xFFEF4444), // 红
        Color(0xFF22C55E), // 绿
        Color(0xFFEAB308), // 黄（亮度高，最易压垮浅色 on 色）
        Color(0xFF6366F1), // 蓝紫
    )

    @Test
    fun baseSchemesPairEveryContainerWithReadableOnColor() {
        assertPairsReadable(DarkColorScheme, "DarkColorScheme")
        assertPairsReadable(LightColorScheme, "LightColorScheme")
    }

    @Test
    fun seededSchemesPairEveryContainerWithReadableOnColor() {
        for (seed in seeds) {
            for (mode in listOf(ThemeMode.Dark, ThemeMode.Light)) {
                val scheme = resolveColorScheme(mode, systemInDark = false, seed = seed, amoled = false)
                assertPairsReadable(scheme, "seed=${seed.value.toString(16)} mode=$mode")
            }
        }
    }

    @Test
    fun playButtonSegmentsAreBothReadableWithPairedOnColors() {
        // 播放按钮的两段底色（primary = 未播放段，primaryContainer = 进度段）各自配 on 色后都达标；
        // 同时确认「单色无解」这一判断仍然成立：primary 的配对色压到 primaryContainer 上是不可读的，
        // 故不能把分段双色简化回单色。
        for (scheme in listOf(DarkColorScheme, LightColorScheme)) {
            assertReadable(scheme.onPrimary, scheme.primary, "onPrimary/primary")
            assertReadable(scheme.onPrimaryContainer, scheme.primaryContainer, "onPrimaryContainer/primaryContainer")
            assertTrue(
                contrastRatio(scheme.onPrimary, scheme.primaryContainer) < MinReadableContrastRatio,
                "onPrimary 压在 primaryContainer 上本应不可读（这正是分段双色存在的理由）；" +
                    "若此断言失败，说明调色板已变，请重新评估播放按钮是否还需要分段",
            )
        }
    }

    private fun assertPairsReadable(scheme: ColorScheme, label: String) {
        assertReadable(scheme.onPrimary, scheme.primary, "$label onPrimary/primary")
        assertReadable(scheme.onPrimaryContainer, scheme.primaryContainer, "$label onPrimaryContainer/primaryContainer")
        assertReadable(scheme.onSecondary, scheme.secondary, "$label onSecondary/secondary")
        assertReadable(
            scheme.onSecondaryContainer,
            scheme.secondaryContainer,
            "$label onSecondaryContainer/secondaryContainer",
        )
        assertReadable(scheme.onTertiary, scheme.tertiary, "$label onTertiary/tertiary")
        assertReadable(
            scheme.onTertiaryContainer,
            scheme.tertiaryContainer,
            "$label onTertiaryContainer/tertiaryContainer",
        )
        assertReadable(scheme.onError, scheme.error, "$label onError/error")
        assertReadable(scheme.onErrorContainer, scheme.errorContainer, "$label onErrorContainer/errorContainer")
    }

    private fun assertReadable(foreground: Color, background: Color, label: String) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            ratio >= MinReadableContrastRatio,
            "$label 对比度 $ratio 低于 $MinReadableContrastRatio",
        )
    }
}

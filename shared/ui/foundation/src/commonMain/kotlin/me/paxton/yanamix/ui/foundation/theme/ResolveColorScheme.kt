package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.materialkolor.dynamicColorScheme

/**
 * 主题解析纯函数。把 (mode, systemInDark, seed, amoled) 解析为最终 [ColorScheme]。
 *
 * 职责链：
 * 1. `mode + systemInDark` 选 Light/Dark 基础方案。
 * 2. `seed != null` 时经 MaterialKolor（material-color-utilities 的 KMP 封装）从种子色生成完整
 *    tonal 色板，覆盖基础方案；`seed == null` 时用手工调校的品牌基础 Light/Dark 方案。
 * 3. `amoled && 最终为 Dark` 时把 `background`/`surface` 派生为 [Color.Black]，
 *    种子色只影响 `primary`/`secondary`/`tertiary` 等着色层（AMOLED 优先于场景动态主题，见 ADR-0031 §5）。
 *
 * 无副作用、可单测。调用方（app-shell 全局解析、场景覆盖）负责收集输入流并调用此函数。
 * 见 ADR-0031 v1.1 §3.3。
 */
fun resolveColorScheme(
    mode: ThemeMode,
    systemInDark: Boolean,
    seed: Color?,
    amoled: Boolean,
): ColorScheme {
    val isDark = when (mode) {
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
        ThemeMode.Auto -> systemInDark
    }

    // 种子色存在 → 经 material-color-utilities 生成 tonal 色板覆盖基础方案；
    // 种子色为 null → 回退手工调校的品牌基础方案（seed == null 的语义即「不使用种子色」）。
    // isAmoled = false：AMOLED 由下方最后一步统一派生（保持 ADR-0031 §5「仅 background/surface 置黑」语义），
    // 不委托 MaterialKolor 的 isAmoled（其可能额外置黑 surface 变体，且不含「仅 Dark 生效」门槛）。
    val seeded = if (seed != null) {
        dynamicColorScheme(seedColor = seed, isDark = isDark, isAmoled = false)
    } else if (isDark) {
        DarkColorScheme
    } else {
        LightColorScheme
    }

    // AMOLED 优先于场景动态主题：仅在最终为 Dark 时生效，把 background/surface 强制为纯黑；
    // primary/secondary/tertiary 等着色层保持种子色派生（种子色语义不被 AMOLED 破坏）。
    // 统一在此最后一步派生，seed 有无一致处理；不委托 MaterialKolor 的 isAmoled 参数，
    // 以精确保持 ADR-0031 §5「仅 background/surface 置黑」的语义。
    return if (amoled && isDark) {
        seeded.copy(
            background = Color.Black,
            surface = Color.Black,
        )
    } else {
        seeded
    }
}

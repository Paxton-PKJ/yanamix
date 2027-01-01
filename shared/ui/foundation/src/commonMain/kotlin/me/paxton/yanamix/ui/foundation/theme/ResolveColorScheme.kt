package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.materialkolor.dynamicColorScheme
import kotlin.math.pow

/**
 * 主题解析纯函数。把 (mode, systemInDark, seed, amoled) 解析为最终 [ColorScheme]。
 *
 * 职责链：
 * 1. `mode + systemInDark` 选 Light/Dark 基础方案。
 * 2. `seed != null` 时经 MaterialKolor（material-color-utilities 的 KMP 封装）从种子色生成完整
 *    tonal 色板，覆盖基础方案；`seed == null` 时用手工调校的品牌基础 Light/Dark 方案。
 * 3. 浅色模式下二次调整：背景调暗至 L*≈91 并染色相，容器保持 L*≈98-99 的极淡染色，
 *    形成"染色白容器浮在染色深背景"的清晰层次（适用所有调色板）。
 * 4. `amoled && 最终为 Dark` 时把 `background`/`surface` 派生为 [Color.Black]，
 *    种子色只影响 `primary`/`secondary`/`tertiary` 等着色层（AMOLED 优先于场景动态主题，见 ADR-0031 §5）。
 *
 * 无副作用、可单测。调用方（app-shell 全局解析、场景覆盖）负责收集输入流并调用此函数。
 * 见 ADR-0031 v1.1 §3.3。
 */
/**
 * 解析当前生效的深浅主题极性：Light/Dark 显式覆盖，Auto 跟随系统。
 */
fun resolveIsDarkTheme(
    mode: ThemeMode,
    systemInDark: Boolean,
): Boolean = when (mode) {
    ThemeMode.Light -> false
    ThemeMode.Dark -> true
    ThemeMode.Auto -> systemInDark
}

fun resolveColorScheme(
    mode: ThemeMode,
    systemInDark: Boolean,
    seed: Color?,
    amoled: Boolean,
): ColorScheme {
    val isDark = resolveIsDarkTheme(mode = mode, systemInDark = systemInDark)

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

    // 浅色模式二次调整：建立三层明度阶梯（侧边栏 L*≈95 → 页面背景 L*≈97 → 容器卡片 L*≈99），
    // 形成"最亮白容器浮在中亮背景、背景高于侧边栏"的清晰视觉层次。
    // 侧边栏染色强度降至 3%，保证动态取色时侧边栏保持相对中性，与内容区形成区分。
    // 深色模式不调整（已有足够对比度）。
    val adjusted = if (!isDark) {
        seeded.copy(
            // 侧边栏层（L*≈95）：surfaceContainerLowest / surfaceContainerLow / surface，染色 3%
            surfaceContainerLowest = adjustLightSidebar(seeded.surfaceContainerLowest, seeded.primary),
            surfaceContainerLow = adjustLightSidebar(seeded.surfaceContainerLow, seeded.primary),
            surface = adjustLightSidebar(seeded.surface, seeded.primary),
            surfaceDim = adjustLightSidebar(seeded.surfaceDim, seeded.primary),
            // 页面背景（中间 L*≈97）
            background = adjustLightBackground(seeded.background, seeded.primary),
            // 容器卡片层（最亮 L*≈99）：surfaceContainer / surfaceContainerHigh / surfaceContainerHighest
            surfaceContainer = adjustLightContainer(seeded.surfaceContainer, seeded.primary),
            surfaceContainerHigh = adjustLightContainer(seeded.surfaceContainerHigh, seeded.primary),
            surfaceContainerHighest = adjustLightContainer(seeded.surfaceContainerHighest, seeded.primary),
            surfaceBright = adjustLightContainer(seeded.surfaceBright, seeded.primary),
        )
    } else {
        seeded
    }

    // AMOLED 优先于场景动态主题：仅在最终为 Dark 时生效，把 background/surface 强制为纯黑；
    // primary/secondary/tertiary 等着色层保持种子色派生（种子色语义不被 AMOLED 破坏）。
    // 统一在此最后一步派生，seed 有无一致处理；不委托 MaterialKolor 的 isAmoled 参数，
    // 以精确保持 ADR-0031 §5「仅 background/surface 置黑」的语义。
    return if (amoled && isDark) {
        adjusted.copy(
            background = Color.Black,
            surface = Color.Black,
        )
    } else {
        adjusted
    }
}

/**
 * Resolves [SemanticStatusColors] directly from theme parameters via [resolveColorScheme].
 */
fun resolveSemanticStatusColors(
    mode: ThemeMode,
    systemInDark: Boolean,
    seed: Color?,
    amoled: Boolean,
): SemanticStatusColors = resolveColorScheme(
    mode = mode,
    systemInDark = systemInDark,
    seed = seed,
    amoled = amoled,
).semanticColors

/**
 * 浅色模式侧边栏调整：降至 L*≈95 的极浅灰并染色相（三层明度阶梯中最暗层）。
 * 策略：用 primary 色相的极低饱和度版本（alpha≈0.03）叠加在目标灰度上。
 * 染色强度降低以保证动态取色时侧边栏保持相对中性，与内容区形成区分。
 */
private fun adjustLightSidebar(current: Color, primary: Color): Color {
    // 目标明度 L*≈95 对应 sRGB luminance ≈ 0.86（反推 gamma 2.2）
    val targetLuminance = 0.86f
    val baseGray = Color(
        red = targetLuminance.toSrgb(),
        green = targetLuminance.toSrgb(),
        blue = targetLuminance.toSrgb(),
    )
    // 用 primary 极淡叠加染色（降低至 3% 保证动态取色时侧边栏相对中性）
    return primary.copy(alpha = 0.03f).compositeOver(baseGray)
}

/**
 * 浅色模式背景调整：降至 L*≈97 的极浅灰并染色相（三层明度阶梯中间层）。
 * 策略：用 primary 色相的极低饱和度版本（alpha≈0.03）叠加在目标灰度上。
 */
private fun adjustLightBackground(current: Color, primary: Color): Color {
    // 目标明度 L*≈97 对应 sRGB luminance ≈ 0.92（反推 gamma 2.2）
    val targetLuminance = 0.92f
    val baseGray = Color(
        red = targetLuminance.toSrgb(),
        green = targetLuminance.toSrgb(),
        blue = targetLuminance.toSrgb(),
    )
    // 用 primary 极淡叠加染色（进一步降低 alpha 保持高明度）
    return primary.copy(alpha = 0.03f).compositeOver(baseGray)
}

/**
 * 浅色模式容器调整：保持 L*≈99 的极淡染色白（三层明度阶梯最亮层）。
 * 策略：用 primary 色相的极低饱和度版本（alpha≈0.015）叠加在接近纯白的基础上。
 */
private fun adjustLightContainer(current: Color, primary: Color): Color {
    // 目标明度 L*≈99 对应 sRGB luminance ≈ 0.97
    val targetLuminance = 0.97f
    val baseWhite = Color(
        red = targetLuminance.toSrgb(),
        green = targetLuminance.toSrgb(),
        blue = targetLuminance.toSrgb(),
    )
    // 用 primary 极极淡叠加染微色（最低 alpha 保持接近纯白）
    return primary.copy(alpha = 0.015f).compositeOver(baseWhite)
}

/**
 * 线性 luminance → sRGB 单通道（gamma 2.2 近似）
 */
private fun Float.toSrgb(): Float = this.pow(1f / 2.2f)

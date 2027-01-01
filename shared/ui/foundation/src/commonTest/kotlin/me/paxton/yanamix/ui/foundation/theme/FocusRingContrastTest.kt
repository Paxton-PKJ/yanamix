package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 焦点环语义色（[ColorScheme.focusRingColor] / [ColorScheme.focusRingHaloColor]）的非文本对比度契约。
 *
 * 依据 WCAG 2.2 SC 1.4.11（Non-text Contrast，>= 3:1）与双色焦点轮廓技术（C40 / G195 / G209），
 * 复用 [FrostedPageBackground.kt] 的 [contrastRatio] 与 [frostedContentBackground] 锁定：
 * 1. 基础深色（#0D0F13）、基础浅色（#F8F8FA）与动态取色 / AMOLED 方案中，主描边对页面背景 >= 3:1。
 * 2. 主描边与外层 halo 之间相互对比度 >= 3:1（确保双色轮廓边界在任意背景上清晰可辨）。
 * 3. 毛玻璃合成背景（含与主题相反极性的背景图）上，双色描边中至少一层与实际合成背景对比度 >= 3:1。
 */
class FocusRingContrastTest {

    private val minNonTextContrastRatio = 3.0f

    private val seeds = listOf(
        Color(0xFFEF4444), // 红
        Color(0xFF22C55E), // 绿
        Color(0xFFEAB308), // 黄
        Color(0xFF6366F1), // 蓝紫
    )

    @Test
    fun baseSchemesMeetNonTextContrastOnPageBackgrounds() {
        assertFocusRingContrast(DarkColorScheme, "DarkColorScheme")
        assertFocusRingContrast(LightColorScheme, "LightColorScheme")

        // 显式核对任务基线页面背景色（#0D0F13 / #F8F8FA）
        assertTrue(
            contrastRatio(DarkColorScheme.focusRingColor, ColorBackground) >= minNonTextContrastRatio,
            "Dark focusRingColor 对 #0D0F13 对比度不足 3:1",
        )
        assertTrue(
            contrastRatio(LightColorScheme.focusRingColor, ColorBackgroundLight) >= minNonTextContrastRatio,
            "Light focusRingColor 对 #F8F8FA 对比度不足 3:1",
        )

        // 确认 cardHighlightShadow 保持悬停底板低对比语义未被误改
        val darkPlate = DarkColorScheme.cardHighlightShadow.compositeOver(ColorBackground)
        val lightPlate = LightColorScheme.cardHighlightShadow.compositeOver(ColorBackgroundLight)
        assertTrue(contrastRatio(darkPlate, ColorBackground) < minNonTextContrastRatio)
        assertTrue(contrastRatio(lightPlate, ColorBackgroundLight) < minNonTextContrastRatio)
    }

    @Test
    fun dynamicAndAmoledSchemesMeetNonTextContrast() {
        for (seed in seeds) {
            for (mode in listOf(ThemeMode.Dark, ThemeMode.Light)) {
                for (amoled in listOf(false, true)) {
                    val scheme = resolveColorScheme(
                        mode = mode,
                        systemInDark = false,
                        seed = seed,
                        amoled = amoled,
                    )
                    assertFocusRingContrast(
                        scheme = scheme,
                        label = "seed=${seed.value.toString(16)} mode=$mode amoled=$amoled",
                    )
                }
            }
        }
    }

    @Test
    fun frostedPageBackgroundsMeetNonTextContrastWithTwoColorRing() {
        val backdrops = listOf(
            Color.Black,
            Color.White,
            Color(0xFF1A2238),
            Color(0xFFF5F5F7),
            Color(0xFFD97706),
            Color(0xFF0EA5E9),
        )
        val schemes = listOf(
            "Dark" to DarkColorScheme,
            "Light" to LightColorScheme,
            "DarkSeeded" to resolveColorScheme(ThemeMode.Dark, systemInDark = true, seed = Color(0xFF6366F1), amoled = false),
            "LightSeeded" to resolveColorScheme(ThemeMode.Light, systemInDark = false, seed = Color(0xFF6366F1), amoled = false),
        )

        for ((schemeName, scheme) in schemes) {
            for (backdrop in backdrops) {
                for (scrim in listOf(0.25f, 0.52f, 0.8f)) {
                    val effectiveBg = frostedContentBackground(
                        backdropColor = backdrop,
                        themeBackground = scheme.background,
                        frostedAlpha = 1f,
                        contentScrimAlpha = scrim,
                    )
                    val ringRatio = contrastRatio(scheme.focusRingColor, effectiveBg)
                    val haloRatio = contrastRatio(scheme.focusRingHaloColor, effectiveBg)
                    val bestRatio = maxOf(ringRatio, haloRatio)
                    assertTrue(
                        bestRatio >= minNonTextContrastRatio,
                        "$schemeName 在毛玻璃背景 backdrop=${backdrop.value.toString(16)} scrim=$scrim 下" +
                            "双色焦点环最大对比度 $bestRatio 低于 $minNonTextContrastRatio " +
                            "(ring=$ringRatio, halo=$haloRatio)",
                    )
                }
            }
        }
    }

    private fun assertFocusRingContrast(scheme: ColorScheme, label: String) {
        val ringVsBackground = contrastRatio(scheme.focusRingColor, scheme.background)
        val ringVsSurface = contrastRatio(scheme.focusRingColor, scheme.surface)
        val ringVsHalo = contrastRatio(scheme.focusRingColor, scheme.focusRingHaloColor)

        assertTrue(
            ringVsBackground >= minNonTextContrastRatio,
            "$label focusRingColor vs background 对比度 $ringVsBackground 低于 $minNonTextContrastRatio",
        )
        assertTrue(
            ringVsSurface >= minNonTextContrastRatio,
            "$label focusRingColor vs surface 对比度 $ringVsSurface 低于 $minNonTextContrastRatio",
        )
        assertTrue(
            ringVsHalo >= minNonTextContrastRatio,
            "$label focusRingColor vs focusRingHaloColor 对比度 $ringVsHalo 低于 $minNonTextContrastRatio",
        )
    }
}

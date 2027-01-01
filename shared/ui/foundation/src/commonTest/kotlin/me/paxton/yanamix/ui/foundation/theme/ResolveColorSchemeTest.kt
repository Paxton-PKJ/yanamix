package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ResolveColorSchemeTest {
    @Test
    fun resolveIsDarkThemeCoversAllModesAndSystemStates() {
        assertEquals(false, resolveIsDarkTheme(ThemeMode.Light, systemInDark = false))
        assertEquals(false, resolveIsDarkTheme(ThemeMode.Light, systemInDark = true))
        assertEquals(true, resolveIsDarkTheme(ThemeMode.Dark, systemInDark = false))
        assertEquals(true, resolveIsDarkTheme(ThemeMode.Dark, systemInDark = true))
        assertEquals(false, resolveIsDarkTheme(ThemeMode.Auto, systemInDark = false))
        assertEquals(true, resolveIsDarkTheme(ThemeMode.Auto, systemInDark = true))
    }

    @Test
    fun lightModeUsesAdjustedLightSchemeRegardlessOfSystem() {
        // 显式 Light 只看 mode：systemInDark 取值不影响结果（逐角色比较，不比对象相等）。
        val systemDark = resolveColorScheme(ThemeMode.Light, systemInDark = true, seed = null, amoled = false)
        val systemLight = resolveColorScheme(ThemeMode.Light, systemInDark = false, seed = null, amoled = false)
        assertSameThemeRoles(systemLight, systemDark)
        assertAdjustedLight(systemDark)
        assertAdjustedLight(systemLight)
    }

    @Test
    fun darkModeUsesDarkBaseRegardlessOfSystem() {
        val scheme = resolveColorScheme(ThemeMode.Dark, systemInDark = false, seed = null, amoled = false)
        assertEquals(DarkColorScheme.background, scheme.background)
    }

    @Test
    fun autoModeFollowsSystemDark() {
        val dark = resolveColorScheme(ThemeMode.Auto, systemInDark = true, seed = null, amoled = false)
        val light = resolveColorScheme(ThemeMode.Auto, systemInDark = false, seed = null, amoled = false)
        // Auto 只负责挑基础方案：系统深色 == 显式 Dark，系统浅色 == 显式 Light（逐角色相同）。
        assertSameThemeRoles(
            resolveColorScheme(ThemeMode.Dark, systemInDark = false, seed = null, amoled = false),
            dark,
        )
        assertSameThemeRoles(
            resolveColorScheme(ThemeMode.Light, systemInDark = false, seed = null, amoled = false),
            light,
        )
        // 浅色侧同样落在调整后的浅色方案上；两侧 background 必然不同（深浅有别）。
        assertAdjustedLight(light)
        assertNotEquals(dark.background, light.background)
    }

    @Test
    fun amoledForcesBlackBackgroundAndSurfaceInDark() {
        val scheme = resolveColorScheme(ThemeMode.Dark, systemInDark = false, seed = null, amoled = true)
        assertEquals(Color.Black, scheme.background)
        assertEquals(Color.Black, scheme.surface)
    }

    @Test
    fun amoledIsIgnoredInLightMode() {
        // AMOLED 只在最终为 Dark 时生效：显式 Light 下开与不开逐角色完全相同。
        val amoled = resolveColorScheme(ThemeMode.Light, systemInDark = false, seed = null, amoled = true)
        val plain = resolveColorScheme(ThemeMode.Light, systemInDark = false, seed = null, amoled = false)
        assertSameThemeRoles(plain, amoled)
        assertAdjustedLight(amoled)
        assertAdjustedLight(plain)
    }

    @Test
    fun amoledIgnoredWhenAutoResolvesToLight() {
        // Auto 落在浅色时同样不触发 AMOLED：结果与显式 Light 逐角色一致，且仍是调整后的浅色方案。
        val amoled = resolveColorScheme(ThemeMode.Auto, systemInDark = false, seed = null, amoled = true)
        val plain = resolveColorScheme(ThemeMode.Auto, systemInDark = false, seed = null, amoled = false)
        assertSameThemeRoles(plain, amoled)
        assertSameThemeRoles(
            resolveColorScheme(ThemeMode.Light, systemInDark = false, seed = null, amoled = false),
            amoled,
        )
        assertAdjustedLight(amoled)
    }

    @Test
    fun seedGeneratesSchemeOverridingHandTunedBase() {
        // 种子色（红）应经 material-color-utilities 生成 tonal 色板，primary 不同于蓝色系手工基础方案。
        val seeded = resolveColorScheme(ThemeMode.Dark, systemInDark = false, seed = Color(0xFFEF4444), amoled = false)
        assertNotEquals(DarkColorScheme.primary, seeded.primary)
    }

    @Test
    fun amoledForcesBlackWhileKeepingSeedTint() {
        val seeded = resolveColorScheme(ThemeMode.Dark, systemInDark = false, seed = Color(0xFF22C55E), amoled = true)
        // AMOLED 仅把 background/surface 置黑……
        assertEquals(Color.Black, seeded.background)
        assertEquals(Color.Black, seeded.surface)
        // ……种子着色层保留（primary 不被置黑）。
        assertNotEquals(Color.Black, seeded.primary)
    }

    /**
     * 浅色方案（seed = null）的现行契约（21fe3336）：浅色不是手工基础方案原样，而是二次调整后的
     * 三层明度阶梯——侧边栏 `surface` 最暗 < 页面 `background` < 容器卡片 `surfaceContainer` 最亮；
     * `primary` 等着色层不受调整影响，保持基础方案取值。
     */
    private fun assertAdjustedLight(scheme: ColorScheme) {
        assertNotEquals(LightColorScheme.background, scheme.background)
        assertEquals(LightColorScheme.primary, scheme.primary)
        assertTrue(
            scheme.surface.luminance() < scheme.background.luminance(),
            "surface (sidebar layer) must be darker than background",
        )
        assertTrue(
            scheme.background.luminance() < scheme.surfaceContainer.luminance(),
            "background must be darker than surfaceContainer (card layer)",
        )
    }

    /**
     * 逐角色比较两个方案。不依赖 `ColorScheme` 对象相等——`copy()` 产生的调整方案与独立构造的方案
     * 语义相同但对象不同，逐项比较 surface 层级与着色层才能表达"同一主题"。
     */
    private fun assertSameThemeRoles(expected: ColorScheme, actual: ColorScheme) {
        assertEquals(expected.background, actual.background, "background")
        assertEquals(expected.surface, actual.surface, "surface")
        assertEquals(expected.surfaceDim, actual.surfaceDim, "surfaceDim")
        assertEquals(expected.surfaceBright, actual.surfaceBright, "surfaceBright")
        assertEquals(expected.surfaceContainerLowest, actual.surfaceContainerLowest, "surfaceContainerLowest")
        assertEquals(expected.surfaceContainerLow, actual.surfaceContainerLow, "surfaceContainerLow")
        assertEquals(expected.surfaceContainer, actual.surfaceContainer, "surfaceContainer")
        assertEquals(expected.surfaceContainerHigh, actual.surfaceContainerHigh, "surfaceContainerHigh")
        assertEquals(expected.surfaceContainerHighest, actual.surfaceContainerHighest, "surfaceContainerHighest")
        assertEquals(expected.primary, actual.primary, "primary")
        assertEquals(expected.secondary, actual.secondary, "secondary")
        assertEquals(expected.tertiary, actual.tertiary, "tertiary")
    }
}

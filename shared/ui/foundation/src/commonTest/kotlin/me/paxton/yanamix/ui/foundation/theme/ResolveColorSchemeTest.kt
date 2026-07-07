package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ResolveColorSchemeTest {
    @Test
    fun lightModeUsesLightBaseRegardlessOfSystem() {
        val scheme = resolveColorScheme(ThemeMode.Light, systemInDark = true, seed = null, amoled = false)
        assertEquals(LightColorScheme.background, scheme.background)
        assertEquals(LightColorScheme.surface, scheme.surface)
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
        assertEquals(DarkColorScheme.background, dark.background)
        assertEquals(LightColorScheme.background, light.background)
    }

    @Test
    fun amoledForcesBlackBackgroundAndSurfaceInDark() {
        val scheme = resolveColorScheme(ThemeMode.Dark, systemInDark = false, seed = null, amoled = true)
        assertEquals(Color.Black, scheme.background)
        assertEquals(Color.Black, scheme.surface)
    }

    @Test
    fun amoledIsIgnoredInLightMode() {
        val scheme = resolveColorScheme(ThemeMode.Light, systemInDark = false, seed = null, amoled = true)
        assertEquals(LightColorScheme.background, scheme.background)
        assertEquals(LightColorScheme.surface, scheme.surface)
    }

    @Test
    fun amoledIgnoredWhenAutoResolvesToLight() {
        val scheme = resolveColorScheme(ThemeMode.Auto, systemInDark = false, seed = null, amoled = true)
        assertEquals(LightColorScheme.background, scheme.background)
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
}

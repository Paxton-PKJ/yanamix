package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 毛玻璃页面文本对比度自适应的纯函数覆盖（ADR-0050）。
 *
 * 用例围绕 ADR-0050 背景一节给出的量化表：亮色主题 `background` 取 [LightColorScheme]、暗色取
 * [DarkColorScheme]，背景图取纯黑 / 纯白极端值，遮罩取默认 0.52 与用户可调下限 0.1 附近。
 */
class FrostedPageBackgroundTest {

    private val lightBackground = LightColorScheme.background
    private val darkBackground = DarkColorScheme.background

    private fun assertColorEquals(expected: Color, actual: Color, message: String = "") {
        assertEquals(expected.red, actual.red, 0.002f, "$message red")
        assertEquals(expected.green, actual.green, 0.002f, "$message green")
        assertEquals(expected.blue, actual.blue, 0.002f, "$message blue")
        assertEquals(expected.alpha, actual.alpha, 0.002f, "$message alpha")
    }

    // ---- contrastRatio ----

    @Test
    fun contrastRatioIsSymmetricAndMatchesWcagExtremes() {
        assertEquals(21f, contrastRatio(Color.White, Color.Black), 0.01f)
        assertEquals(21f, contrastRatio(Color.Black, Color.White), 0.01f)
        assertEquals(1f, contrastRatio(Color.White, Color.White), 0.001f)
    }

    // ---- 分层合成 ----

    @Test
    fun contentBackgroundIsThemeBackgroundWhenFrostedFullyFadedOut() {
        val composed = frostedContentBackground(
            backdropColor = Color.Black,
            themeBackground = lightBackground,
            frostedAlpha = 0f,
            contentScrimAlpha = 0.52f,
        )
        assertColorEquals(lightBackground, composed, "毛玻璃淡出完成后应恒等于主题背景：")
    }

    @Test
    fun contentBackgroundIsScrimOverBackdropWhenFullyFrosted() {
        val composed = frostedContentBackground(
            backdropColor = Color.Black,
            themeBackground = lightBackground,
            frostedAlpha = 1f,
            contentScrimAlpha = 0.52f,
        )
        // frostedAlpha=1 时应等价于「themeBackground @ contentScrimAlpha 叠在背景图平均色之上」。
        assertColorEquals(
            lightBackground.copy(alpha = 0.52f).compositeOver(Color.Black),
            composed,
            "全毛玻璃态应等于遮罩叠背景图：",
        )
        // 纯黑图 + 0.52 亮色遮罩 → 相对亮度约 0.22（ADR-0050 量化表）。
        assertEquals(0.22f, composed.luminance(), 0.02f)
    }

    @Test
    fun lowerScrimLetsDarkBackdropDominateLightTheme() {
        val defaultScrim = frostedContentBackground(Color.Black, lightBackground, 1f, 0.52f)
        val lowScrim = frostedContentBackground(Color.Black, lightBackground, 1f, 0.1f)
        assertTrue(
            lowScrim.luminance() < defaultScrim.luminance(),
            "遮罩越低背景图越主导，合成背景应更暗：low=${lowScrim.luminance()} default=${defaultScrim.luminance()}",
        )
        assertTrue(lowScrim.luminance() < 0.1f, "低遮罩 + 纯黑图应得到明显深色背景，实测 ${lowScrim.luminance()}")
    }

    @Test
    fun overlayBackgroundAddsSidebarScrimOnTopOfContentBackground() {
        val content = frostedContentBackground(Color.Black, lightBackground, 1f, 0.52f)
        val overlay = frostedOverlayBackground(
            contentBackground = content,
            baseColor = LightColorScheme.surfaceContainerHigh,
            themeBackground = lightBackground,
            frostedAlpha = 1f,
            sidebarScrimAlpha = 0.55f,
        )
        // 浮层在内容区之上再叠一层亮色遮罩，故必然比内容区背景更亮。
        assertTrue(
            overlay.luminance() > content.luminance(),
            "浮层遮罩应抬亮背景：overlay=${overlay.luminance()} content=${content.luminance()}",
        )
    }

    @Test
    fun overlayBackgroundIsOpaqueBaseColorWhenNotFrosted() {
        val overlay = frostedOverlayBackground(
            contentBackground = lightBackground,
            baseColor = LightColorScheme.surfaceContainerHigh,
            themeBackground = lightBackground,
            frostedAlpha = 0f,
            sidebarScrimAlpha = 0.55f,
        )
        assertColorEquals(LightColorScheme.surfaceContainerHigh, overlay, "非毛玻璃浮层应为不透明底色：")
    }

    // ---- 变色决策 ----

    @Test
    fun keepsPreferredColorWhenContrastIsSufficient() {
        val preferred = LightColorScheme.onSurface
        assertEquals(preferred, readableColorOnBackground(preferred, lightBackground))
    }

    @Test
    fun flipsDarkTextToWhiteOnDarkBackdropInLightTheme() {
        // 用户故障场景：亮色模式 + 低遮罩 + 暗背景图 → 近黑字压在近黑背景上。
        val background = frostedContentBackground(Color.Black, lightBackground, 1f, 0.2f)
        val preferred = LightColorScheme.onSurface
        val readable = readableColorOnBackground(preferred, background)
        assertColorEquals(Color.White, readable, "亮色模式暗背景应反为白字：")
        assertTrue(
            contrastRatio(readable, background) > contrastRatio(preferred, background),
            "变色后对比度必须更高",
        )
    }

    @Test
    fun flipsLightTextToBlackOnBrightBackdropInDarkTheme() {
        // 对称故障场景：暗色模式 + 低遮罩 + 亮背景图 → 近白字压在近白背景上。
        val background = frostedContentBackground(Color.White, darkBackground, 1f, 0.2f)
        val preferred = DarkColorScheme.onSurface
        val readable = readableColorOnBackground(preferred, background)
        assertColorEquals(Color.Black, readable, "暗色模式亮背景应反为黑字：")
    }

    @Test
    fun flipsEvenWhenNeitherPolarityReachesAaBecauseBlackAndWhiteBracketAnyPreferredColor() {
        // 默认 0.52 遮罩 + 纯黑图落在中间调：主题近黑字 ≈4.41、白字 ≈3.90，两者都未达 AA。
        // 但纯黑（L=0）是亮度端点，对比度必然 ≥ 近黑的主题色，故仍应换到纯黑而非保持原色——
        // 「黑白必不劣于任何 preferred」是 readableColorOnBackground 的不变式（见其文档）。
        val background = frostedContentBackground(Color.Black, lightBackground, 1f, 0.52f)
        val preferred = LightColorScheme.onSurface
        val preferredRatio = contrastRatio(preferred, background)
        assertTrue(preferredRatio < MinReadableContrastRatio, "前提：主题色未达 AA，实测 $preferredRatio")
        assertTrue(
            contrastRatio(Color.White, background) < preferredRatio,
            "前提：中间调背景下白字并不优于近黑主题色",
        )

        val readable = readableColorOnBackground(preferred, background)
        assertColorEquals(Color.Black, readable, "中间调背景应换到亮度端点：")
        assertTrue(
            contrastRatio(readable, background) >= preferredRatio,
            "端点色对比度不得低于主题色：${contrastRatio(readable, background)} vs $preferredRatio",
        )
    }

    @Test
    fun preservesAlphaWhenFlipping() {
        val background = frostedContentBackground(Color.Black, lightBackground, 1f, 0.2f)
        val readable = readableColorOnBackground(Color.Black.copy(alpha = 0.85f), background)
        assertColorEquals(Color.White.copy(alpha = 0.85f), readable, "反色应保留原 alpha：")
    }

    @Test
    fun evaluatesTranslucentPreferredAgainstItsCompositedAppearance() {
        // 半透明字先合成到背景再算对比度：8% alpha 的黑字在深背景上几乎不可见，必须被判定为需要变色。
        val background = frostedContentBackground(Color.Black, lightBackground, 1f, 0.2f)
        val readable = readableColorOnBackground(Color.Black.copy(alpha = 0.08f), background)
        assertColorEquals(Color.White.copy(alpha = 0.08f), readable, "半透明字也应按合成观感判定：")
    }

    @Test
    fun neutralForegroundIsLightAgreesWithReadableColor() {
        // 不变式：二值版 neutralForegroundIsLight 必须与颜色版 readableColorOnBackground 在纯黑白上恒等。
        // 这是「按钮/logo/圆点/halo 与页面文本同色」的底层保证——两者一旦各自演化就会重现同背景异色。
        val scrims = listOf(0.1f, 0.15f, 0.2f, 0.3f, 0.4f, 0.52f, 0.6f, 0.7f, 0.85f, 0.95f)
        val backdrops = listOf(
            Color.Black, Color.White, Color(0xFF808080), Color(0xFF303030), Color(0xFFD0D0D0),
            Color(0xFF1E3A5F), Color(0xFFE8C170),
        )
        for ((themeBackground, themePrefersLight) in listOf(lightBackground to false, darkBackground to true)) {
            for (scrim in scrims) {
                for (backdrop in backdrops) {
                    val background = frostedContentBackground(backdrop, themeBackground, 1f, scrim)
                    val preferred = if (themePrefersLight) Color.White else Color.Black
                    val colorVersion = readableColorOnBackground(preferred, background)
                    val boolVersion = neutralForegroundIsLight(themePrefersLight, background)
                    assertEquals(
                        colorVersion.red > 0.5f,
                        boolVersion,
                        "二值版与颜色版分歧：scrim=$scrim backdrop=$backdrop themePrefersLight=$themePrefersLight " +
                            "color=$colorVersion bool=$boolVersion",
                    )
                }
            }
        }
    }

    @Test
    fun neutralForegroundKeepsThemePolarityWhenAlreadyReadable() {
        // 中间调（默认 0.52 遮罩 + 纯黑图，亮度 ≈0.22）：亮色主题的黑字对比度 5.4 已达 AA，应保持黑，
        // 而旧的 luminance < 0.5f 阈值会判「暗背景 → 用白」（白字仅 3.9）。这正是两套阈值的分歧点。
        val background = frostedContentBackground(Color.Black, lightBackground, 1f, 0.52f)
        assertTrue(background.luminance() < 0.5f, "前提：该背景在旧亮度阈值下被判为深色")
        assertTrue(
            contrastRatio(Color.Black, background) >= MinReadableContrastRatio,
            "前提：黑字已达 AA，实测 ${contrastRatio(Color.Black, background)}",
        )
        assertEquals(false, neutralForegroundIsLight(themePrefersLight = false, background = background))
    }

    @Test
    fun neverReturnsAColorWithWorseContrastThanPreferred() {
        // 遍历遮罩全区间与三种背景图，保证决策单调不劣化（不引入「反色反而更糟」的回归）。
        val scrims = listOf(0.1f, 0.2f, 0.3f, 0.4f, 0.52f, 0.7f, 0.85f, 0.95f)
        val backdrops = listOf(Color.Black, Color.White, Color(0xFF808080))
        val cases = listOf(
            lightBackground to LightColorScheme.onSurface,
            lightBackground to LightColorScheme.onSurfaceVariant,
            darkBackground to DarkColorScheme.onSurface,
            darkBackground to DarkColorScheme.onSurfaceVariant,
        )
        for ((themeBackground, preferred) in cases) {
            for (scrim in scrims) {
                for (backdrop in backdrops) {
                    val background = frostedContentBackground(backdrop, themeBackground, 1f, scrim)
                    val readable = readableColorOnBackground(preferred, background)
                    val before = contrastRatio(preferred.compositeOver(background), background)
                    val after = contrastRatio(readable.compositeOver(background), background)
                    assertTrue(
                        after >= before,
                        "scrim=$scrim backdrop=$backdrop 变色后对比度下降：$before -> $after",
                    )
                }
            }
        }
    }
}

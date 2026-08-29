package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 详情页顶部悬浮按钮（返回 / 刷新 / 标题）明暗判定的纯函数覆盖（ADR-0050 §5 顶部按钮小节）。
 *
 * 按钮位于页面顶端，压在 hero 原图的**顶部区域**上（该区域既没有内容区遮罩也没有模糊），
 * 故 `heroImageLuminance`（顶部 25% 采样）优先于整页模糊平均色；只有在「原图判不出来」时
 * （图未就绪 / 按钮已滚出 hero 区）才回退到真实页面背景，且毛玻璃未生效时保留主题默认语义（null）。
 *
 * `pageForegroundLight` 由 `isNeutralPageForegroundLight()` 提供，与同背景上的页面文本同一结论——
 * 「按钮与页面文本同处一个背景时必须同色」由此保证，见 `pageForegroundBranchMirrorsPageTextExactly`。
 */
class DetailsTopButtonThemeTest {

    private val heroPx = 1000f
    private val buttonAreaPx = 112f

    // ---- 按钮仍在 hero 图上：优先用图片局部亮度 ----

    @Test
    fun usesImageLuminanceWhileOverHero() {
        // 图顶部亮 → 暗色按钮；图顶部暗 → 亮色按钮；均不理会页面背景。
        assertEquals(
            false,
            detailsTopButtonUseLightButtons(10f, heroPx, buttonAreaPx, heroImageLuminance = 0.8f, pageForegroundLight = false, frostedPageBackgroundActive = true),
        )
        assertEquals(
            true,
            detailsTopButtonUseLightButtons(10f, heroPx, buttonAreaPx, heroImageLuminance = 0.2f, pageForegroundLight = false, frostedPageBackgroundActive = true),
        )
        // 图与页面背景极性相反时仍以图为准：暗色模式 + 顶部亮的图 → 暗色按钮。
        assertEquals(
            false,
            detailsTopButtonUseLightButtons(10f, heroPx, buttonAreaPx, heroImageLuminance = 0.9f, pageForegroundLight = true, frostedPageBackgroundActive = true),
        )
    }

    @Test
    fun fallsBackToFrostedBackgroundWhenImageNotReady() {
        // 图未就绪：hero 区透出毛玻璃合成背景，用页面背景判定；毛玻璃生效时返回真实明暗而非主题默认。
        assertEquals(
            true,
            detailsTopButtonUseLightButtons(10f, heroPx, buttonAreaPx, heroImageLuminance = null, pageForegroundLight = true, frostedPageBackgroundActive = true),
        )
        assertEquals(
            false,
            detailsTopButtonUseLightButtons(10f, heroPx, buttonAreaPx, heroImageLuminance = null, pageForegroundLight = false, frostedPageBackgroundActive = true),
        )
    }

    @Test
    fun keepsNullDefaultWhenImageNotReadyAndNotFrosted() {
        // 图未就绪但毛玻璃未生效：保留主题默认（null），不改非毛玻璃页的按钮为纯黑白。
        assertNull(
            detailsTopButtonUseLightButtons(10f, heroPx, buttonAreaPx, heroImageLuminance = null, pageForegroundLight = true, frostedPageBackgroundActive = false),
        )
    }

    // ---- 按钮已滚出 hero 区：此后一直压在页面背景上 ----

    @Test
    fun usesPageBackgroundAfterScrollingPastHero() {
        assertEquals(
            true,
            detailsTopButtonUseLightButtons(heroPx + 100f, heroPx, buttonAreaPx, heroImageLuminance = 0.2f, pageForegroundLight = true, frostedPageBackgroundActive = true),
        )
        assertEquals(
            false,
            detailsTopButtonUseLightButtons(heroPx + 100f, heroPx, buttonAreaPx, heroImageLuminance = 0.8f, pageForegroundLight = false, frostedPageBackgroundActive = true),
        )
        // 滚出 hero 区后页面背景与图无关：即使图片很暗，只要页面背景亮就返回暗色按钮。
        assertEquals(
            false,
            detailsTopButtonUseLightButtons(heroPx + 100f, heroPx, buttonAreaPx, heroImageLuminance = 0.1f, pageForegroundLight = false, frostedPageBackgroundActive = true),
        )
    }

    @Test
    fun usesPageBackgroundAfterScrollingPastHeroEvenWhenNotFrosted() {
        // 滚出 hero 区后按钮坐在页面纯色背景上，毛玻璃是否生效都用页面明暗（既有的滚出语义不变）。
        assertEquals(
            true,
            detailsTopButtonUseLightButtons(heroPx + 100f, heroPx, buttonAreaPx, heroImageLuminance = null, pageForegroundLight = true, frostedPageBackgroundActive = false),
        )
        assertEquals(
            false,
            detailsTopButtonUseLightButtons(heroPx + 100f, heroPx, buttonAreaPx, heroImageLuminance = null, pageForegroundLight = false, frostedPageBackgroundActive = false),
        )
    }

    @Test
    fun pageForegroundBranchMirrorsPageTextExactly() {
        // 回归：曾因本判据另用 background.luminance() < 0.5f，而页面文本用 WCAG 对比度门控，
        // 在中间调出现「按钮白、分区标题黑」。现在两处共用同一入参，故按钮结论必然等于页面文本结论。
        val scrolledPast = heroPx + 100f
        for (pageTextIsLight in listOf(true, false)) {
            for (frosted in listOf(true, false)) {
                assertEquals(
                    pageTextIsLight,
                    detailsTopButtonUseLightButtons(
                        scrolledPast, heroPx, buttonAreaPx,
                        heroImageLuminance = 0.5f,
                        pageForegroundLight = pageTextIsLight,
                        frostedPageBackgroundActive = frosted,
                    ),
                    "滚出 hero 后按钮必须与页面文本同色（pageTextIsLight=$pageTextIsLight frosted=$frosted）",
                )
            }
        }
        // 图未就绪且毛玻璃生效时，hero 区透出的也是页面背景，同样必须与页面文本同色。
        for (pageTextIsLight in listOf(true, false)) {
            assertEquals(
                pageTextIsLight,
                detailsTopButtonUseLightButtons(
                    10f, heroPx, buttonAreaPx,
                    heroImageLuminance = null,
                    pageForegroundLight = pageTextIsLight,
                    frostedPageBackgroundActive = true,
                ),
            )
        }
    }

    // ---- 边界 ----

    @Test
    fun boundaryIsExclusiveOnTheImageSide() {
        // 判据是 scrollPx < heroHeight - buttonArea（既有语义）：
        // 恰好等于该边界即算「已滚出」，走页面背景；再少 1px 才算「仍在 hero 上」，走图片亮度。
        val edge = heroPx - buttonAreaPx
        assertEquals(
            false,
            detailsTopButtonUseLightButtons(edge, heroPx, buttonAreaPx, heroImageLuminance = 0.1f, pageForegroundLight = false, frostedPageBackgroundActive = true),
        )
        assertEquals(
            true,
            detailsTopButtonUseLightButtons(edge - 1f, heroPx, buttonAreaPx, heroImageLuminance = 0.1f, pageForegroundLight = false, frostedPageBackgroundActive = true),
        )
    }
}

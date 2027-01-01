package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TypographyTvScaleTest {
    @Test
    fun defaultTypographyPreservesHandheldAndDesktopScale() {
        val typography = buildYanamixTypography(FontFamily.SansSerif, isTv = false)

        assertEquals(36.sp, typography.displayLarge.fontSize)
        assertEquals(28.sp, typography.displayMedium.fontSize)
        assertEquals(24.sp, typography.headlineLarge.fontSize)
        assertEquals(20.sp, typography.headlineMedium.fontSize)
        assertEquals(18.sp, typography.titleLarge.fontSize)
        assertEquals(16.sp, typography.titleMedium.fontSize)
        assertEquals(14.sp, typography.titleSmall.fontSize)
        assertEquals(16.sp, typography.bodyLarge.fontSize)
        assertEquals(14.sp, typography.bodyMedium.fontSize)
        assertEquals(12.sp, typography.bodySmall.fontSize)
        assertEquals(14.sp, typography.labelLarge.fontSize)
        assertEquals(12.sp, typography.labelMedium.fontSize)
        assertEquals(10.sp, typography.labelSmall.fontSize)
    }

    @Test
    fun tvTypographyEnforcesTenFootMinimumsWithoutClippingSidebarRows() {
        val tv = buildYanamixTypography(FontFamily.SansSerif, isTv = true)
        val allStyles = listOf(
            tv.displayLarge,
            tv.displayMedium,
            tv.headlineLarge,
            tv.headlineMedium,
            tv.titleLarge,
            tv.titleMedium,
            tv.titleSmall,
            tv.bodyLarge,
            tv.bodyMedium,
            tv.bodySmall,
            tv.labelLarge,
            tv.labelMedium,
            tv.labelSmall,
        )

        assertTrue(
            allStyles.all { it.fontSize.value >= 14f },
            "All TV typography styles must be at least 14sp, got: ${allStyles.map { it.fontSize }}",
        )
        assertTrue(tv.bodyMedium.fontSize.value in 16f..18f)
        assertTrue(tv.bodyLarge.fontSize.value in 16f..18f)
        assertTrue(tv.titleSmall.fontSize.value >= 16f)
        assertTrue(tv.labelSmall.fontSize.value >= 14f)
        assertTrue(tv.bodySmall.fontSize.value >= 14f)
        assertTrue(tv.labelMedium.fontSize.value >= 14f)

        // Two-line sidebar item (primary label + secondary labelSmall) must fit inside 56dp height.
        val twoLineHeightSp = tv.bodyLarge.lineHeight.value + tv.labelSmall.lineHeight.value
        assertTrue(
            twoLineHeightSp <= 56f,
            "Two-line sidebar item height ($twoLineHeightSp sp) must fit inside 56dp",
        )
    }
}

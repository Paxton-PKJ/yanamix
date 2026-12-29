package me.paxton.yanamix.ui.adaptive

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/** [WindowSizeClass.next] 的阈值表：进入 600 / 840dp，退出各低 [WindowSizeClass.HysteresisWidth]。 */
class WindowSizeClassHysteresisTest {
    @Test
    fun hysteresisBandIsTheDocumentedValue() {
        // 与 docs/architecture/adaptive-ui.md §3 记录的取值一致，防止静默改数。
        assertEquals(48.dp, WindowSizeClass.HysteresisWidth)
    }

    @Test
    fun withoutHistoryUsesTheEnterThresholds() {
        assertEquals(WindowSizeClass.Compact, WindowSizeClass.next(599.dp, previous = null))
        assertEquals(WindowSizeClass.Medium, WindowSizeClass.next(600.dp, previous = null))
        assertEquals(WindowSizeClass.Expanded, WindowSizeClass.next(840.dp, previous = null))
    }

    @Test
    fun narrowingLeavesOnlyBelowTheLoweredThreshold() {
        assertEquals(WindowSizeClass.Medium, WindowSizeClass.next(552.dp, WindowSizeClass.Medium))
        assertEquals(WindowSizeClass.Compact, WindowSizeClass.next(551.dp, WindowSizeClass.Medium))
        assertEquals(WindowSizeClass.Expanded, WindowSizeClass.next(792.dp, WindowSizeClass.Expanded))
        assertEquals(WindowSizeClass.Medium, WindowSizeClass.next(791.dp, WindowSizeClass.Expanded))
        // 一次跨过两档时直接落到最终档位。
        assertEquals(WindowSizeClass.Compact, WindowSizeClass.next(500.dp, WindowSizeClass.Expanded))
    }

    @Test
    fun wideningEntersAtTheUnchangedThreshold() {
        assertEquals(WindowSizeClass.Compact, WindowSizeClass.next(599.dp, WindowSizeClass.Compact))
        assertEquals(WindowSizeClass.Medium, WindowSizeClass.next(600.dp, WindowSizeClass.Compact))
        assertEquals(WindowSizeClass.Medium, WindowSizeClass.next(839.dp, WindowSizeClass.Medium))
        assertEquals(WindowSizeClass.Expanded, WindowSizeClass.next(840.dp, WindowSizeClass.Compact))
    }

    @Test
    fun narrowingFromExpandedUsesTheLoweredThresholdOfEachBoundary() {
        assertEquals(WindowSizeClass.Expanded, WindowSizeClass.next(815.dp, WindowSizeClass.Expanded))
        assertEquals(WindowSizeClass.Medium, WindowSizeClass.next(700.dp, WindowSizeClass.Expanded))
        // 560dp 仍高于 Medium 的退出阈值 552dp：从 Expanded 直接变窄到这里落在 Medium。
        assertEquals(WindowSizeClass.Medium, WindowSizeClass.next(560.dp, WindowSizeClass.Expanded))
    }
}

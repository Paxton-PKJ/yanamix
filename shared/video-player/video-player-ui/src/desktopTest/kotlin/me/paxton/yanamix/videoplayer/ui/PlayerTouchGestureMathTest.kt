package me.paxton.yanamix.videoplayer.ui

import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 移动端触摸手势的纯映射函数单测（ADR-0037 决策 3）。三者与 overlay 几何纯函数同款——无 Compose / 平台依赖，
 * 在 desktopTest 直接调用 commonMain 的 internal 函数。
 */
class PlayerTouchGestureMathTest {

    // —— seekTargetMillis：满屏宽 = 整片时长的比例映射，向右为正，结果夹到 [0, duration] ——

    @Test
    fun seekHalfWidthFromStartMapsToHalfDuration() {
        // 从 0 起，右移半屏 → 目标 = 半片时长。
        assertEquals(50_000L, seekTargetMillis(startMillis = 0L, dxPx = 500f, widthPx = 1000, durationMillis = 100_000L))
    }

    @Test
    fun seekRightwardAddsProportionalDelta() {
        // 起点 10s，右移屏宽 10% → +10% 片长（10s）→ 20s。
        assertEquals(20_000L, seekTargetMillis(startMillis = 10_000L, dxPx = 100f, widthPx = 1000, durationMillis = 100_000L))
    }

    @Test
    fun seekLeftwardSubtractsProportionalDelta() {
        // 起点 50s，左移屏宽 10% → -10% 片长 → 40s。
        assertEquals(40_000L, seekTargetMillis(startMillis = 50_000L, dxPx = -100f, widthPx = 1000, durationMillis = 100_000L))
    }

    @Test
    fun seekClampsToDurationUpperBound() {
        assertEquals(100_000L, seekTargetMillis(startMillis = 95_000L, dxPx = 1000f, widthPx = 1000, durationMillis = 100_000L))
    }

    @Test
    fun seekClampsToZeroLowerBound() {
        assertEquals(0L, seekTargetMillis(startMillis = 5_000L, dxPx = -1000f, widthPx = 1000, durationMillis = 100_000L))
    }

    @Test
    fun seekReturnsStartWhenWidthNonPositive() {
        // 宽度非法（避免除零）→ 回退到起点（夹到 [0, duration]）。
        assertEquals(30_000L, seekTargetMillis(startMillis = 30_000L, dxPx = 500f, widthPx = 0, durationMillis = 100_000L))
    }

    @Test
    fun seekReturnsZeroWhenDurationNonPositive() {
        // 总时长未知（≤0，手势本会置惰不提交）→ 回退夹到 [0, 0] = 0。
        assertEquals(0L, seekTargetMillis(startMillis = 30_000L, dxPx = 500f, widthPx = 1000, durationMillis = 0L))
    }

    // —— verticalAdjustFraction：满屏高 = 整段量程的相对增量，向上滑(dy<0)增大，结果夹到 [0,1] ——
    // 用 ×1000 取整比较规避浮点容差。

    private fun milli(fraction: Float): Int = (fraction * 1000).roundToInt()

    @Test
    fun verticalDragUpIncreasesFraction() {
        // 起点 0.5，上滑 10% 屏高 → 0.6。
        assertEquals(600, milli(verticalAdjustFraction(startFraction = 0.5f, dyPx = -100f, heightPx = 1000)))
    }

    @Test
    fun verticalDragDownDecreasesFraction() {
        // 起点 0.5，下滑 10% 屏高 → 0.4。
        assertEquals(400, milli(verticalAdjustFraction(startFraction = 0.5f, dyPx = 100f, heightPx = 1000)))
    }

    @Test
    fun verticalAdjustClampsToUpperBound() {
        assertEquals(1000, milli(verticalAdjustFraction(startFraction = 0.9f, dyPx = -1000f, heightPx = 1000)))
    }

    @Test
    fun verticalAdjustClampsToLowerBound() {
        assertEquals(0, milli(verticalAdjustFraction(startFraction = 0.1f, dyPx = 1000f, heightPx = 1000)))
    }

    @Test
    fun verticalAdjustReturnsStartWhenHeightNonPositive() {
        // 高度非法（避免除零）→ 回退到起点（夹到 [0,1]）。
        assertEquals(500, milli(verticalAdjustFraction(startFraction = 0.5f, dyPx = 100f, heightPx = 0)))
    }

    // —— formatSignedClock：带符号 mm:ss / h:mm:ss ——

    @Test
    fun signedClockZeroHasNoSign() {
        assertEquals("00:00", formatSignedClock(0L))
    }

    @Test
    fun signedClockPositiveHasPlus() {
        assertEquals("+00:30", formatSignedClock(30_000L))
    }

    @Test
    fun signedClockNegativeHasMinus() {
        assertEquals("-01:05", formatSignedClock(-65_000L))
    }

    @Test
    fun signedClockRoundsDownSubSecond() {
        // 1500ms → 秒截断为 1s（非四舍五入到 2s）。
        assertEquals("+00:01", formatSignedClock(1_500L))
    }

    @Test
    fun signedClockShowsHoursWhenOverAnHour() {
        // 1h 1m 1s。
        assertEquals("+1:01:01", formatSignedClock(3_661_000L))
    }

    @Test
    fun signedClockNegativeHours() {
        assertEquals("-2:00:00", formatSignedClock(-7_200_000L))
    }
}

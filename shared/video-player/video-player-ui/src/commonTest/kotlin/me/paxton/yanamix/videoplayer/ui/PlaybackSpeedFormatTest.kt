package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 常驻倍速控件的纯函数覆盖（grilling Q2/Q3/Q4/Q8/Q9）：
 * - formatPlaybackSpeedPercent：统一补足两位小数（如 100→"1.00×"、150→"1.50×"）。
 * - playbackSpeedToNearestTickPercent：任意实数吸附到最近 0.25 档并夹到 [25,400]。
 * - longPressBoostedSpeed：相对加速 = 基准 × 配置倍率，夹到播放器上限 4.0×。
 */
class PlaybackSpeedFormatTest {

    @Test
    fun formatPadsWholeAndTenthToTwoDecimals() {
        assertEquals("1.00×", formatPlaybackSpeedPercent(100))
        assertEquals("4.00×", formatPlaybackSpeedPercent(400))
        assertEquals("1.50×", formatPlaybackSpeedPercent(150))
        assertEquals("0.50×", formatPlaybackSpeedPercent(50))
    }

    @Test
    fun formatKeepsTwoDecimalsForQuarterTicks() {
        assertEquals("1.25×", formatPlaybackSpeedPercent(125))
        assertEquals("0.25×", formatPlaybackSpeedPercent(25))
        assertEquals("3.75×", formatPlaybackSpeedPercent(375))
    }

    @Test
    fun nearestTickSnapsToQuarterStep() {
        // 恰在档上原样返回。
        assertEquals(100, playbackSpeedToNearestTickPercent(1.0f))
        assertEquals(125, playbackSpeedToNearestTickPercent(1.25f))
        // 0.1 步进的中间档吸附到最近 0.25 档。
        assertEquals(125, playbackSpeedToNearestTickPercent(1.2f)) // 120 → 125
        assertEquals(100, playbackSpeedToNearestTickPercent(1.1f)) // 110 → 100
        assertEquals(150, playbackSpeedToNearestTickPercent(1.4f)) // 140 → 150
    }

    @Test
    fun nearestTickClampsToRange() {
        assertEquals(25, playbackSpeedToNearestTickPercent(0.1f))
        assertEquals(400, playbackSpeedToNearestTickPercent(6.0f))
    }

    @Test
    fun boostedSpeedIsRelativeToBase() {
        // 基准 1.0× 时行为与旧绝对逻辑一致（零回归）。
        assertEquals(2.0f, longPressBoostedSpeed(baseRate = 1.0f, multiplier = 2.0f))
        // 基准 1.5× 时 2× 长按得到 3.0×。
        assertEquals(3.0f, longPressBoostedSpeed(baseRate = 1.5f, multiplier = 2.0f))
    }

    @Test
    fun boostedSpeedClampsToPlayerMax() {
        // 基准 2.5× × 2 = 5.0×，夹到播放器上限 4.0×。
        assertEquals(4.0f, longPressBoostedSpeed(baseRate = 2.5f, multiplier = 2.0f))
    }
}

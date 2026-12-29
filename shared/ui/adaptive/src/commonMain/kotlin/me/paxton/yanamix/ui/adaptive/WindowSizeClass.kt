package me.paxton.yanamix.ui.adaptive

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class WindowSizeClass {

    Compact,

    Medium,

    Expanded;

    companion object {
        /** 无历史时的判定：进入阈值 600 / 840dp。 */
        fun fromWidth(width: Dp): WindowSizeClass = when {
            width < MediumEnterWidth -> Compact
            width < ExpandedEnterWidth -> Medium
            else -> Expanded
        }

        /**
         * 带迟滞的判定（docs/architecture/adaptive-ui.md §3「迟滞」）：变宽按进入阈值，变窄要再低
         * [HysteresisWidth] 才退出，故在阈值附近来回拖动窗口不会让形态 / 导航位置高频切换。
         *
         * 只降低退出阈值、不抬高进入阈值：进入阈值 600dp 是既有契约，桌面「竖屏进播放器先把窗口放宽到
         * 600dp」依赖它恰好进入横屏形态。变窄时结果不超过 [previous]，变宽时不低于 [previous]。
         */
        fun next(width: Dp, previous: WindowSizeClass?): WindowSizeClass {
            val widening = fromWidth(width)
            if (previous == null || widening >= previous) return widening
            val narrowing = when {
                width < MediumEnterWidth - HysteresisWidth -> Compact
                width < ExpandedEnterWidth - HysteresisWidth -> Medium
                else -> Expanded
            }
            return maxOf(narrowing, widening).coerceAtMost(previous)
        }

        private val MediumEnterWidth = 600.dp
        private val ExpandedEnterWidth = 840.dp

        /**
         * 迟滞区间宽度。取 Material 最小可交互尺寸 48dp：反向回退整整一个控件宽度才视为有意变窄，
         * 远大于拖动窗口边缘时的抖动与 dp 换算的小数误差，又远小于两个断点之间的 240dp，使 Medium
         * 两个方向都可达。这是产品取舍而非测量结论，调整时同步专题与 WindowSizeClassHysteresisTest。
         */
        val HysteresisWidth = 48.dp
    }
}

package me.paxton.yanamix.danmaku.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 桌面平台**运行期**读取诊断属性的回归（desktopTest，仅 JVM）：[experimentDanmakuModeProperty] 读
 * `System.getProperty("yanamix.experiment.danmakuMode")`，经 [resolveDanmakuMotionMode] / 无参构造解析。
 *
 * 边界：本测试只证明桌面 JVM 属性读入 → 模式解析的**接线**（与 commonMain 纯函数解析分开）；不证明
 * Android（其 actual 恒 null）、也不证明真实应用启动参数透传（那需实际 `-P...run`，见 work evidence）。
 * 该属性为全局态，测试保存并恢复原值，避免污染同 JVM 其他用例。
 */
class DanmakuMotionModePropertyTest {

    private val key = "yanamix.experiment.danmakuMode"

    private inline fun withProperty(value: String?, block: () -> Unit) {
        val previous = System.getProperty(key)
        try {
            if (value == null) System.clearProperty(key) else System.setProperty(key, value)
            block()
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
        }
    }

    @Test
    fun absence_returnsNull_andResolvesToDefaultBoth() {
        withProperty(null) {
            assertEquals(null, experimentDanmakuModeProperty())
            assertEquals(DanmakuMotionMode.BOTH, resolveDanmakuMotionMode())
            assertEquals(DanmakuMotionMode.BOTH, DanmakuHostState().motionMode)
        }
    }

    @Test
    fun explicitValue_flowsThroughPropertyRead_andConstructor() {
        withProperty("baseline") {
            assertEquals("baseline", experimentDanmakuModeProperty())
            assertEquals(DanmakuMotionMode.BASELINE, resolveDanmakuMotionMode())
            assertEquals(DanmakuMotionMode.BASELINE, DanmakuHostState().motionMode)
        }
        withProperty("preflight") {
            assertEquals(DanmakuMotionMode.PREFLIGHT, DanmakuHostState().motionMode)
        }
    }

    @Test
    fun invalidValue_failsExplicitly_noSilentFallback() {
        withProperty("nonsense") {
            assertFailsWith<IllegalArgumentException> { resolveDanmakuMotionMode() }
            assertFailsWith<IllegalArgumentException> { DanmakuHostState() }
        }
    }
}

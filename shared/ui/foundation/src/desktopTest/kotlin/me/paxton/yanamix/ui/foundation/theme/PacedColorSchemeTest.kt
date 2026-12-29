package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [animateColorSchemeAsPacedState] 的节拍与颜色等价性。
 *
 * 用不带 UI 节点的 Compose Runtime 直接发帧，帧时间精确到纳秒，可以模拟 165Hz 与带抖动的 60Hz。
 * 同一次组合里并排运行原实现 [animateColorSchemeAsState] 作参照：两者同帧启动、同一目标，
 * 每次发布的色板必须与参照在同一帧的值逐字段相同。下游用真实 `MaterialTheme` 读色板并计执行次数。
 */
class PacedColorSchemeTest {
    private val start = lightColorScheme()
    private val end = darkColorScheme()

    @Test
    fun publishesAtSixtyHertzOn165HzFramesWithOriginalColors() = pacedRun(start) { run ->
        val period = 1_000_000_000L / 165
        run.retarget(end)
        run.stepUntilSettled { k -> k * period }

        // 480ms 在 165Hz 下约 79 帧；Color 每通道 8 位，缓动尾段相邻帧可能取到同一颜色，所以原实现换色帧略少于此。
        println("165Hz: reference changed on ${run.referenceChanges} frames, published ${run.publishes.size} times")
        assertTrue(run.publishes.size <= 30, "published ${run.publishes.size} times")
        assertTrue(run.referenceChanges >= 2 * run.publishes.size, "reference changed on ${run.referenceChanges} frames")
        run.assertPublishedColorsMatchReference()
        run.assertPacing(period)
        assertEquals(end.colorRoles(), run.publishes.last().colors)
        assertEquals(run.publishes.size, run.downstreamRuns, "downstream must rerun only on publish")
    }

    @Test
    fun publishesEveryChangedFrameOnJittered60HzFrames() = pacedRun(start) { run ->
        val period = 1_000_000_000L / 60
        val jitter = longArrayOf(2_000_000, -2_000_000, 1_000_000, -1_500_000, 0, 1_800_000, -1_800_000)
        run.retarget(end)
        run.stepUntilSettled { k -> k * period + jitter[(k % jitter.size).toInt()] }

        // 60Hz 屏上与逐帧发布相同：帧间隔抖动不能让某一帧被扣下。
        println("60Hz jitter: reference changed on ${run.referenceChanges} frames, published ${run.publishes.size} times")
        assertEquals(run.referenceChanges, run.publishes.size)
        run.assertPublishedColorsMatchReference()
        assertEquals(end.colorRoles(), run.publishes.last().colors)
        assertEquals(run.publishes.size, run.downstreamRuns)
    }

    @Test
    fun retargetMidTransitionContinuesFromTheOriginalCurve() = pacedRun(start) { run ->
        val period = 1_000_000_000L / 165
        val other = lightColorScheme(primary = Color(0xFFCC3300), background = Color(0xFF223344))
        run.retarget(end)
        repeat(40) { run.frame(run.nextFrame++ * period) }
        val retargetFrame = run.nextFrame
        run.retarget(other)
        run.stepUntilSettled { k -> k * period }

        // 与原实现逐帧相同即保证不跳变：原实现中途换目标时从当前值与速度继续。
        println("165Hz retarget: reference changed on ${run.referenceChanges} frames, published ${run.publishes.size} times")
        run.assertPublishedColorsMatchReference()
        run.assertPacing(period)
        assertTrue(run.publishes.any { it.frame > retargetFrame * period })
        assertEquals(other.colorRoles(), run.publishes.last().colors)
    }

    @Test
    fun settledThemeRequestsNoFramesAndKeepsItsInstance() = pacedRun(start) { run ->
        run.retarget(end)
        run.stepUntilSettled { k -> k * (1_000_000_000L / 165) }
        val runs = run.downstreamRuns
        assertFalse(run.clock.hasAwaiters, "a settled transition must stop requesting frames")

        // 与色板无关的重组不得生成新实例，否则 static local 仍会让下游重组。
        run.unrelated++
        run.settle()
        run.frame(run.nextFrame++ * 1_000_000L)
        assertEquals(runs, run.downstreamRuns)
    }
}

private fun pacedRun(initial: ColorScheme, body: (PacedRun) -> Unit) = runTest {
    val run = PacedRun(this, initial)
    try {
        body(run)
    } finally {
        run.dispose()
    }
}

private class Publish(val frame: Long, val colors: List<Color>)

private class PacedRun(private val scope: TestScope, initial: ColorScheme) {
    val clock = BroadcastFrameClock()
    private val recomposer = Recomposer(scope.coroutineContext)
    private val composition = Composition(UnitApplier(), recomposer)
    private var target by mutableStateOf(initial)
    var unrelated by mutableStateOf(0)

    var nextFrame = 1L
    private var currentFrame = 0L
    val publishes = mutableListOf<Publish>()
    private val referenceByFrame = mutableMapOf<Long, List<Color>>()
    var referenceChanges = 0
    var downstreamRuns = 0
    private var lastReference: List<Color>? = null
    private var lastDelivered: ColorScheme? = null

    init {
        scope.launch(clock) { recomposer.runRecomposeAndApplyChanges() }
        composition.setContent { Content() }
        scope.runCurrent()
        frame(0)
        publishes.clear()
        downstreamRuns = 0
    }

    @Composable
    private fun Content() {
        unrelated
        val reference = animateColorSchemeAsState(target)
        val paced = animateColorSchemeAsPacedState(target)
        SideEffect {
            val colors = reference.colorRoles()
            referenceByFrame[currentFrame] = colors
            if (lastReference != null && lastReference != colors) referenceChanges++
            lastReference = colors
        }
        MaterialTheme(colorScheme = paced) { Downstream(this) }
    }

    fun onDownstream(scheme: ColorScheme) {
        downstreamRuns++
        if (scheme !== lastDelivered) {
            lastDelivered = scheme
            publishes += Publish(currentFrame, scheme.colorRoles())
        }
    }

    /** 换目标后由下一次 [frame] 重组；这一帧颜色仍在起点，不算发布。 */
    fun retarget(scheme: ColorScheme) {
        target = scheme
        settle()
    }

    fun settle() {
        Snapshot.sendApplyNotifications()
        scope.runCurrent()
    }

    fun frame(nanos: Long) {
        currentFrame = nanos
        clock.sendFrame(nanos)
        scope.runCurrent()
        Snapshot.sendApplyNotifications()
        scope.runCurrent()
    }

    fun stepUntilSettled(frameTime: (Long) -> Long) {
        // 测试自身的防挂死上限：480ms 在 60Hz 下约 29 帧，远小于此。
        repeat(1_000) {
            if (!clock.hasAwaiters) return
            frame(frameTime(nextFrame++))
        }
        error("transition did not settle")
    }

    fun assertPublishedColorsMatchReference() {
        publishes.forEach { publish ->
            assertEquals(referenceByFrame[publish.frame], publish.colors, "publish at ${publish.frame}")
        }
    }

    /**
     * 每个 1/60 秒节拍最多发布一次（不含到达目标时的最后一次）。中途换目标时原实现会停一两帧，
     * 被推迟的那次发布可能紧挨着下一拍的发布，所以检查「任意三次相邻发布跨度不小于一个节拍」，
     * 而不是相邻两次的间隔。另外，原实现换了色、本实现没发布的帧，距上次发布不足一个节拍。
     */
    fun assertPacing(period: Long) {
        val interval = SceneThemePublishIntervalNanos
        publishes.dropLast(1).windowed(3).forEach { (a, _, c) ->
            assertTrue(c.frame - a.frame >= interval, "three publishes within ${c.frame - a.frame}ns at ${a.frame / period}")
        }
        referenceByFrame.keys.sorted().forEach { frame ->
            val last = publishes.lastOrNull { it.frame <= frame } ?: return@forEach
            if (last.frame != frame && referenceByFrame[frame] != last.colors) {
                assertTrue(frame - last.frame < interval, "frame $frame withheld ${frame - last.frame}ns")
            }
        }
    }

    fun dispose() {
        composition.dispose()
        recomposer.cancel()
    }
}

@Composable
private fun Downstream(run: PacedRun) {
    val scheme = MaterialTheme.colorScheme
    SideEffect { run.onDownstream(scheme) }
}

private class UnitApplier : AbstractApplier<Unit>(Unit) {
    override fun insertTopDown(index: Int, instance: Unit) = Unit
    override fun insertBottomUp(index: Int, instance: Unit) = Unit
    override fun remove(index: Int, count: Int) = Unit
    override fun move(from: Int, to: Int, count: Int) = Unit
    override fun onClear() = Unit
}

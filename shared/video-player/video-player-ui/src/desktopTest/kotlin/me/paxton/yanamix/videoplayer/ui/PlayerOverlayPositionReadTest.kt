package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

/**
 * 位置读取在**真实 [PlayerOverlayContent]** 内的作用域归属。
 *
 * 位置事件随后端时间推进持续到达；若 overlay 函数体在组合期读位置，控件自动隐藏后每个事件仍会重跑整个
 * overlay 顶层。这里用 [Composer.setTracer] 计数编译器只在函数体真正执行时发出的 traceEventStart：
 * - 控件隐藏时位置变化：overlay 与控件条函数体都不得执行；
 * - 控件可见时位置变化：时间轴更新并显示新时间，overlay 顶层与控件条函数体都不重跑。
 *
 * 只验证组合作用域与显示值，不测帧率、绘制成本或顿挫观感。
 */
@OptIn(ExperimentalTestApi::class, InternalComposeTracingApi::class)
class PlayerOverlayPositionReadTest {
    private val overlayBodies = BodyCounter("me.paxton.yanamix.videoplayer.ui.PlayerOverlayContent (")
    private val controlsBodies = BodyCounter("me.paxton.yanamix.videoplayer.ui.PlayerOverlayControls (")

    @AfterTest
    fun resetTracer() {
        Composer.setTracer(IdleTracer)
    }

    @Test
    fun hiddenControlsDoNotRecomposeOnPositionChange() {
        val position = mutableStateOf(PlayerPosition(10.seconds, 100.seconds))
        runComposeUiTest {
            mainClock.autoAdvance = false
            installTracer()
            setContent { Harness(PlayerState.Playing, position) }
            // 跨过自动隐藏的 3 秒等待与 300ms 淡出，控件条进入 Hidden 并卸载。
            mainClock.advanceTimeBy((OverlayAutoHideDelay + OverlayFadeDuration + 1.seconds).inWholeMilliseconds)
            waitForIdle()
            onNodeWithText("00:10").assertDoesNotExist()
            assertTrue(overlayBodies.count > 0, "前提失效：overlay 函数体从未执行，计数无法判别")

            val overlayBaseline = overlayBodies.count
            val controlsBaseline = controlsBodies.count
            for (second in 11..15) {
                position.value = PlayerPosition(second.seconds, 100.seconds)
                advanceFrame()
            }

            assertEquals(overlayBaseline, overlayBodies.count, "控件隐藏时位置变化不得重跑 overlay 函数体")
            assertEquals(controlsBaseline, controlsBodies.count, "控件隐藏时位置变化不得组合控件条")
            assertEquals(PlayerPosition(15.seconds, 100.seconds), position.value, "前提：位置状态确实被写入")
        }
    }

    @Test
    fun visibleControlsShowLatestPositionWithoutRerunningOverlayBody() {
        val position = mutableStateOf(PlayerPosition(10.seconds, 100.seconds))
        runComposeUiTest {
            mainClock.autoAdvance = false
            installTracer()
            // Paused 不触发自动隐藏，控件条保持可见。
            setContent { Harness(PlayerState.Paused, position) }
            advanceFrame()
            onNodeWithText("00:10").assertExists()
            assertTrue(overlayBodies.count > 0, "前提失效：overlay 函数体从未执行，计数无法判别")
            assertTrue(controlsBodies.count > 0, "前提失效：控件条函数体从未执行，计数无法判别")

            val overlayBaseline = overlayBodies.count
            val controlsBaseline = controlsBodies.count
            position.value = PlayerPosition(20.seconds, 100.seconds)
            advanceFrame()

            onNodeWithText("00:20").assertExists()
            assertEquals(controlsBaseline, controlsBodies.count, "位置变化只重跑时间轴读取作用域，不重跑控件条函数体")
            assertEquals(overlayBaseline, overlayBodies.count, "位置变化只重跑时间轴读取作用域，不重跑 overlay 函数体")
        }
    }

    private fun ComposeUiTest.advanceFrame() {
        mainClock.advanceTimeByFrame()
        waitForIdle()
    }

    private fun installTracer() {
        Composer.setTracer(object : CompositionTracer {
            override fun isTraceInProgress(): Boolean = true
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
                overlayBodies.accept(info)
                controlsBodies.accept(info)
            }
            override fun traceEventEnd() = Unit
        })
    }

    @androidx.compose.runtime.Composable
    private fun Harness(state: PlayerState, position: MutableState<PlayerPosition>) {
        val provider: () -> PlayerPosition = remember(position) { { position.value } }
        Box(Modifier.background(Color.Black).size(width = 900.dp, height = 600.dp)) {
            PlayerOverlayContent(
                state = state,
                positionProvider = provider,
                buffering = PlayerBufferingState(isBuffering = false),
                tracks = PlayerTracks(),
                selected = SelectedTrackState(),
                sources = emptyList(),
                commandError = null,
                onPlayPause = {},
                onSeek = {},
                onStop = {},
                onExit = {},
                onVideoSelected = {},
                onAudioSelected = {},
                onSubtitleSelected = {},
                onSourceSelected = {},
                pageLock = PlayerPageLockState(),
            )
        }
    }

    private class BodyCounter(private val prefix: String) {
        var count = 0
            private set

        fun accept(info: String) {
            if (info.startsWith(prefix)) count++
        }
    }

    private object IdleTracer : CompositionTracer {
        override fun isTraceInProgress(): Boolean = false
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) = Unit
        override fun traceEventEnd() = Unit
    }
}

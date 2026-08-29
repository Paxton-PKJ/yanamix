package me.paxton.yanamix.ui.foundation.image

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 图源交接门控测试（导航壳整窗毛玻璃背景换图用）。
 *
 * 守两条：
 * 1. 换图必须等新图就绪。否则 `Crossfade` 按时间推进，旧图立刻淡出、新层还没有像素，过渡中段退化成纯色——
 *    媒体库↔详情、跨服务器媒体库互切时观感即「先变实色背景再换成新页面背景」。
 * 2. 换图必须等页面过渡动画结束。两张全窗模糊图的 crossfade 与页面滑动 / 淡入淡出同时跑会掉帧。
 */
@OptIn(ExperimentalTestApi::class)
class SettledImageSourceDesktopTest {

    @Test
    fun sourceHoldsThePreviousImageUntilTheIncomingOneIsWarm() = runComposeUiTest {
        val gate = CompletableDeferred<Unit>()
        val warmed = mutableListOf<String>()
        var url by mutableStateOf("first")
        var exposed: String? = null

        setContent {
            exposed = rememberSettledImageSource(url, deferAdvance = false) { incoming ->
                warmed += incoming
                gate.await()
            }
        }

        waitForIdle()
        assertEquals("first", exposed, "首个图源无需交接，直接生效")
        assertEquals(emptyList(), warmed, "首个图源不应发起预热")

        url = "second"
        waitForIdle()
        assertEquals("first", exposed, "新图源未就绪前必须继续显示旧图，而不是换成尚无像素的新层")
        assertEquals(listOf("second"), warmed)

        gate.complete(Unit)
        waitForIdle()
        assertEquals("second", exposed, "新图源就绪后才交接")
    }

    @Test
    fun readySourceStillWaitsForThePageTransitionToFinish() = runComposeUiTest {
        val warmed = mutableListOf<String>()
        var url by mutableStateOf("first")
        var pageTransitionRunning by mutableStateOf(false)
        var exposed: String? = null

        setContent {
            exposed = rememberSettledImageSource(url, deferAdvance = pageTransitionRunning) { incoming ->
                warmed += incoming
            }
        }

        waitForIdle()
        // 页面过渡动画开始，随后新页上报了自己的背景图（图已就绪，预热立即返回）。
        pageTransitionRunning = true
        url = "second"
        waitForIdle()

        assertEquals(listOf("second"), warmed, "预热不受过渡门控：提前热好才能一结束就换图")
        assertEquals("first", exposed, "过渡动画进行中不得换图")

        pageTransitionRunning = false
        waitForIdle()
        assertEquals("second", exposed, "过渡动画结束后才换图")
    }

    @Test
    fun warmFailureStillAdvancesSoTheTargetIsNotStuckOnTheOldImage() = runComposeUiTest {
        // 预热失败在 ImagePreloadExecutor 里是「正常返回 Failure」，故此处以正常返回表示取不到图。
        var url by mutableStateOf("first")
        var exposed: String? = null

        setContent {
            exposed = rememberSettledImageSource(url, deferAdvance = false) { /* 取不到图，直接返回 */ }
        }

        waitForIdle()
        url = "second"
        waitForIdle()

        assertEquals("second", exposed, "预热失败也要推进，不能让背景永远停在上一页的图")
    }

    @Test
    fun newerSourceSupersedesAnInFlightHandoff() = runComposeUiTest {
        val gates = mutableMapOf("second" to CompletableDeferred<Unit>(), "third" to CompletableDeferred())
        var url by mutableStateOf("first")
        var exposed: String? = null
        val observed = mutableListOf<String?>()

        setContent {
            val settled = rememberSettledImageSource(url, deferAdvance = false) { incoming ->
                gates.getValue(incoming).await()
            }
            if (observed.lastOrNull() != settled) observed += settled
            exposed = settled
        }

        waitForIdle()
        url = "second"
        waitForIdle()
        url = "third"
        waitForIdle()

        // second 的交接已被取消：即使此刻放行它，也不得回落到 second。
        gates.getValue("second").complete(Unit)
        waitForIdle()
        assertEquals("first", exposed)

        gates.getValue("third").complete(Unit)
        waitForIdle()
        assertEquals("third", exposed)
        assertEquals(listOf<String?>("first", "third"), observed, "不应经过中间那张 second")
    }

    @Test
    fun repeatingTheCurrentSourceDoesNotStartAHandoff() = runComposeUiTest {
        val warmed = mutableListOf<String>()
        var url by mutableStateOf("same")
        var exposed: String? = null

        setContent {
            exposed = rememberSettledImageSource(url, deferAdvance = false) { incoming ->
                warmed += incoming
                CompletableDeferred<Unit>().await() // 永不完成：一旦误判为换图，exposed 会卡住
            }
        }

        waitForIdle()
        // 同一图源被重复上报（场景页每次重组都会回传当前图源）。
        url = "same"
        waitForIdle()

        assertEquals("same", exposed)
        assertEquals(emptyList(), warmed, "重复上报同一图源不应发起交接")
    }
}

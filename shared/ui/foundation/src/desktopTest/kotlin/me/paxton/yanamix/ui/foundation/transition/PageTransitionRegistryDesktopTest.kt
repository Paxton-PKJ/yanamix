package me.paxton.yanamix.ui.foundation.transition

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 页面过渡登记表测试。
 *
 * 关键在「进场 + 离场两个条目同时在动」与「离场条目在动画途中被移除」两种情形下计数不能算错：
 * 前者要求计数而非布尔，后者要求注销挂在组合生命周期上（否则计数漏减，背景从此再也不换图）。
 */
@OptIn(ExperimentalTestApi::class)
class PageTransitionRegistryDesktopTest {

    @Test
    fun concurrentTransitionsKeepRunningUntilTheLastOneEnds() = runComposeUiTest {
        val registry = PageTransitionRegistry()
        var outgoing by mutableStateOf(false)
        var incoming by mutableStateOf(false)

        setContent {
            registry.Register(outgoing)
            registry.Register(incoming)
        }

        waitForIdle()
        assertFalse(registry.running, "无过渡时为 idle")

        outgoing = true
        incoming = true
        waitForIdle()
        assertTrue(registry.running)

        // 离场条目先停，进场条目还在动：整体仍算「过渡进行中」。
        outgoing = false
        waitForIdle()
        assertTrue(registry.running, "仍有一处在动就不算结束")

        incoming = false
        waitForIdle()
        assertFalse(registry.running)
    }

    @Test
    fun registrationIsReleasedWhenTheCallSiteLeavesCompositionMidTransition() = runComposeUiTest {
        val registry = PageTransitionRegistry()
        var entryPresent by mutableStateOf(true)

        setContent {
            if (entryPresent) registry.Register(active = true)
        }

        waitForIdle()
        assertTrue(registry.running)

        // 离场条目在过渡途中被移出组合：登记必须随之注销，否则计数永远回不到 0。
        entryPresent = false
        waitForIdle()
        assertFalse(registry.running, "调用点离开组合后必须注销登记")
    }
}

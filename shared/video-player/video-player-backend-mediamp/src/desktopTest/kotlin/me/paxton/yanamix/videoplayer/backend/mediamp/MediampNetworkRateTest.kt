package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.openani.mediamp.ExperimentalMediampApi
import org.openani.mediamp.features.NetworkStats

class MediampNetworkRateTest {
    @Test
    fun unknownIsNotIdle() {
        assertNull(mediampNetworkRateOrNull(-1L))
        assertEquals(0L, mediampNetworkRateOrNull(0L))
        assertEquals(4096L, mediampNetworkRateOrNull(4096L))
    }

    /**
     * 映射只在「上游用 -1 表示未知」这件事上成立。上游把它写在 [NetworkStats.UNKNOWN_SPEED] 里，
     * 若该常量被改掉（实验 API，可能随版本变动），第一例会继续通过但生产侧会**静默失效**——
     * 本地文件重新变成「0 B/s」而不是隐藏。这里把哨兵值本身钉住，让这种变动在编译后的运行时暴露。
     */
    @OptIn(ExperimentalMediampApi::class)
    @Test
    fun upstreamSentinelIsStillMinusOne() {
        assertEquals(-1L, NetworkStats.UNKNOWN_SPEED)
    }
}

package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.openani.mediamp.mpv.MPVHandle

/**
 * demuxer 缓存容量覆盖的真实 runtime 验证。
 *
 * 背景：MediaMP 对所有平台统一把前后向 demuxer 缓存压到 64 MiB（其源码注释写明是为移动端内存
 * 约束）。64 MiB 后向缓存在 20 Mbps 下只有约 26 秒，往回拖超出该范围就会重新拉流——即"已经播过
 * 的部分往回拉要重新加载"。适配器在桌面端放宽该容量，本测试确认覆盖真的写进了 native 层，
 * 而不是被 mpv 静默拒绝（属性写失败只会打印告警，不会让播放失败，因此需要测试守住）。
 */
class MediampDemuxerCacheOverrideTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test
    fun desktopWidensDemuxerCacheBeyondTheMobileOrientedDefault() {
        if (!isWindows) return
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            try {
                val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle
                val forward = handle.getPropertyString("demuxer-max-bytes")?.toLongOrNull()
                val back = handle.getPropertyString("demuxer-max-back-bytes")?.toLongOrNull()

                assertEquals(512L * 1024 * 1024, forward, "forward demuxer cache override did not take effect")
                assertEquals(256L * 1024 * 1024, back, "back demuxer cache override did not take effect")

                // 回退能命中缓存还依赖这两项：cache 对网络流启用、seek 可用缓存。
                // 它们是 mediamp 侧的默认值，一旦上游改动会让上面的容量放宽失去意义，故一并守住。
                assertTrue(
                    handle.getPropertyString("cache") in setOf("auto", "yes"),
                    "mpv cache must be enabled for cached backward seeks; got ${handle.getPropertyString("cache")}",
                )
                assertTrue(
                    handle.getPropertyString("demuxer-seekable-cache") in setOf("auto", "yes"),
                    "seekable cache must be enabled; got ${handle.getPropertyString("demuxer-seekable-cache")}",
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }
}

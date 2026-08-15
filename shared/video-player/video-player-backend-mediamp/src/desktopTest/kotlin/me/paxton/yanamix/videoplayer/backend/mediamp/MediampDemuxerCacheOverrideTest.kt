package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import org.openani.mediamp.mpv.MPVHandle

/**
 * 缓存设置 → mpv 参数映射的真实 runtime 验证。
 *
 * 属性写失败只会打印告警、不会让播放失败，因此必须由测试守住"设置真的进了 native 层"。
 * 本测试对真实 libmpv 逐项回读，验证 ADR-0048 v2.0 的四项映射：
 *
 * | 设置项 | mpv 属性 |
 * |---|---|
 * | 前向预读时长 | `cache-secs` |
 * | 前向缓存容量上限 | `demuxer-max-bytes` |
 * | 回退缓存容量 | `demuxer-max-back-bytes` |
 * | 磁盘缓存 | `cache-on-disk` |
 */
class MediampDemuxerCacheOverrideTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test
    fun cacheSettingsMapOntoNativeMpvProperties() {
        if (!isWindows) return
        runBlocking {
            // 用与平台默认值不同的取值，确保读回的是本次下发的值而不是恰好相同的内置默认。
            val settings = PlayerCacheSettings(
                forwardDuration = 4.minutes,
                forwardCapacityBytes = 256L * 1024 * 1024,
                backwardCapacityBytes = 128L * 1024 * 1024,
                diskCacheEnabled = false,
                diskCacheDir = null,
            )
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(
                    mainDispatcher = mediampTestMachineDispatcher(),
                    cacheSettings = settings,
                ).createPlayer()
            }
            try {
                val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle

                assertEquals(
                    240.0,
                    handle.getPropertyString("cache-secs")?.toDoubleOrNull(),
                    "forward read-ahead duration did not reach cache-secs",
                )
                assertEquals(
                    256L * 1024 * 1024,
                    handle.getPropertyString("demuxer-max-bytes")?.toLongOrNull(),
                    "forward capacity did not reach demuxer-max-bytes",
                )
                assertEquals(
                    128L * 1024 * 1024,
                    handle.getPropertyString("demuxer-max-back-bytes")?.toLongOrNull(),
                    "backward capacity did not reach demuxer-max-back-bytes",
                )

                // donate-buffer 必须为 no：默认 yes 时后向可借用前向预算（mpv 文档「the back buffer
                // may use memory up to the sum of the forward and back buffer options」），
                // 设置页上的"回退 64 MB"实际会占到 64+128 MB，两个设置项互相串味。
                assertEquals(
                    "no",
                    handle.getPropertyString("demuxer-donate-buffer"),
                    "forward/backward budgets must be independent; donate-buffer must be no",
                )

                // 回退能命中缓存还依赖这两项：cache 对网络流启用、seek 可用缓存。
                // 它们是 mediamp 侧的默认值，一旦上游改动会让上面的容量设置失去意义，故一并守住。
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

    @Test
    fun diskCacheIsOffUnlessEnabledWithAnExplicitDirectory() {
        if (!isWindows) return
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            try {
                val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle
                // 产品默认关闭磁盘缓存；关闭时不得写 cache-on-disk。
                assertEquals(
                    "no",
                    handle.getPropertyString("cache-on-disk"),
                    "disk cache must stay off when the setting is disabled",
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }
}

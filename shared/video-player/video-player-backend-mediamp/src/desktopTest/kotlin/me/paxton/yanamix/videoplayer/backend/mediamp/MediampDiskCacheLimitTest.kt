package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import org.openani.mediamp.mpv.MPVHandle

/**
 * 磁盘缓存与其上限对**真实 libmpv** 的验证。
 *
 * 三条只有真实 runtime 能证伪的事实：
 * 1. `cache-on-disk` 必须配 `demuxer-cache-dir`——留空时 mpv 记录
 *    `[lavf] Failed to create file cache` 并**静默**退回内存缓存（实测踩过）。
 * 2. 上限触发后关闭落盘，**已落盘部分仍可 seek**（这是"停止落盘但已缓存内容仍有效"的前提，
 *    实测确认：关闭后 seekable-ranges 不变、前后向 seek 均零重新下载）。
 * 3. 触发靠的是 `demuxer-cache-state/file-cache-bytes`，该键只在启用磁盘缓存时才出现。
 *
 * 阈值取 512 KiB 而非产品默认的 4 GiB：上限是**可注入**的，因此验证其真的会触发无需下载数 GB。
 * 该样片实测总落盘量约 990 KB，512 KiB 可稳定触达。
 */
class MediampDiskCacheLimitTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()
    private val url = "https://test-videos.co.uk/vids/bigbuckbunny/mp4/h264/360/Big_Buck_Bunny_360_10s_1MB.mp4"

    @Test
    fun diskCacheWritesToTheConfiguredDirectoryAndStopsAtTheLimit() {
        if (!isWindows) return
        runBlocking {
            val dir = java.nio.file.Files.createTempDirectory("yanamix-disk-cache-test")
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(
                    mainDispatcher = mediampTestMachineDispatcher(),
                    cacheSettings = PlayerCacheSettings(
                        forwardBytes = 512L * 1024 * 1024,
                        backwardBytes = 256L * 1024 * 1024,
                        // 极小上限：确保这个 1 MB 的样片就能触达，无需下载数 GB。
                        diskLimitBytes = 512L * 1024,
                        diskCacheDir = dir.toString(),
                    ),
                ).createPlayer()
            }
            try {
                val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle

                // 事实 1：目录与开关真的写进了 native 层——写失败只打日志不阻断播放，故需测试守住。
                assertEquals("yes", handle.getPropertyString("cache-on-disk"), "cache-on-disk was not enabled")
                assertEquals(
                    dir.toString(),
                    handle.getPropertyString("demuxer-cache-dir"),
                    "demuxer-cache-dir was not applied; mpv would fail to create the file cache and " +
                        "silently fall back to memory caching",
                )

                player.load(PlayerMedia("disk", listOf(PlayerMediaSource("s", url))), null)
                player.play()
                withTimeout(60_000) { player.events.first { it is PlayerEvent.FirstFrameRendered } }

                // 缓冲快照每秒一次，上限判定挂在同一采样上；样片约 990 KB 落盘，数秒内必然触达上限。
                withTimeout(30_000) {
                    while (handle.getPropertyString("cache-on-disk") != "no") {
                        delay(500)
                    }
                }

                // 事实 2：关闭落盘后，**已落盘区间内**的 seek 仍然命中缓存、不重新下载。
                // 必须等 ranges 覆盖到目标点再 seek——上限是在缓存进行中触发的，此刻 ranges 尚未
                // 覆盖全片，跳到未覆盖处本来就该重新拉流，那不是缺陷。
                withTimeout(30_000) {
                    while (cachedEndSeconds(handle) < 9.0) {
                        delay(500)
                    }
                }
                val before = byteLevelSeeks(handle)
                listOf("8", "1", "5").forEach { target ->
                    handle.command("seek", target, "absolute+exact")
                    delay(1500)
                }
                val after = byteLevelSeeks(handle)
                assertEquals(
                    before,
                    after,
                    "seeking inside the already-cached range after the disk cache was disabled triggered " +
                        "byte-level seeks, i.e. content already written to disk had to be re-downloaded",
                )

                // 缓存文件确实落在了指定目录（unlink-files 默认 immediate，文件可能已不可见，
                // 故只断言此前统计到过用量）。
                assertTrue(
                    fileCacheBytes(handle) != null,
                    "file-cache-bytes disappeared; mpv only reports it while the file cache exists",
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    private fun byteLevelSeeks(handle: MPVHandle): String =
        Regex("\"debug-byte-level-seeks\":([^,}]*)")
            .find(handle.getPropertyString("demuxer-cache-state").orEmpty())
            ?.groupValues?.get(1)
            .orEmpty()

    /** 已缓存区间的末端（秒）；用于等待缓存覆盖到 seek 目标点。 */
    private fun cachedEndSeconds(handle: MPVHandle): Double =
        me.paxton.yanamix.videoplayer.api.mpv.DemuxerCacheStateParser
            .parseSeekableRanges(handle.getPropertyString("demuxer-cache-state"))
            ?.maxOfOrNull { it.end.inWholeMilliseconds / 1000.0 }
            ?: 0.0

    private fun fileCacheBytes(handle: MPVHandle): String? =
        Regex("\"file-cache-bytes\":([^,}]*)")
            .find(handle.getPropertyString("demuxer-cache-state").orEmpty())
            ?.groupValues?.get(1)
}

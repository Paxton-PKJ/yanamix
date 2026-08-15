package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerCacheStorage
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.mpv.DemuxerCacheStateParser
import org.openani.mediamp.mpv.MPVHandle

/**
 * 临时文件缓存上限的**真实 libmpv 端到端**验证：走生产判定路径（
 * [DesktopMediampMediaPlayer.enforceDiskCacheCutoff] 挂在既有 1 秒缓冲采样上），
 * 确认触达上限后 mpv 真的停止落盘，且五条前提成立。
 *
 * 上限注入一个**很小**的值（64 MiB）而非用户档位的 GB 量级：这样几秒内即可触达，无需下载数 GB。
 * 这正是把上限做成构造参数而非硬编码常量的可测试性收益。
 *
 * 需要能产生持续下载的网络源，故用环境变量 `YANAMIX_CACHE_PROBE_URL` 显式开启；未设置即跳过
 * （合成 `av://lavfi` 源不走 HTTP，mpv 不会维护磁盘缓存）。
 */
class MediampDiskCacheCutoffTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()
    private val url: String? = System.getenv("YANAMIX_CACHE_PROBE_URL")

    @Test
    fun reachingTheTempFileLimitStopsDiskWritesWithoutBreakingPlayback() {
        if (!isWindows || url.isNullOrBlank()) return
        runBlocking {
            val dir = System.getProperty("java.io.tmpdir") + "yanamix-cutoff-test"
            java.io.File(dir).mkdirs()
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(
                    mainDispatcher = mediampTestMachineDispatcher(),
                    cacheSettings = PlayerCacheSettings(
                        forwardDuration = 2.minutes,
                        // 64 MiB：本样片首个预读窗口即超过它，几秒内必然触达。
                        storage = PlayerCacheStorage.TempFile(fileSizeLimitBytes = 64L * 1024 * 1024),
                        diskCacheDir = dir,
                    ),
                ).createPlayer()
            }
            try {
                val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle
                player.load(PlayerMedia("cutoff", listOf(PlayerMediaSource("s", url))), null)
                player.play()
                withTimeout(60_000) { player.events.first { it is PlayerEvent.FirstFrameRendered } }

                // 判定挂在 1 秒一次的缓冲采样上，故等到 mpv 侧属性真的翻转为 no。
                withTimeout(60_000) {
                    while (handle.getPropertyString("cache-on-disk") != "no") {
                        player.events.first { it is PlayerEvent.BufferingChanged }
                    }
                }
                val fileAtCutoff = fileCacheBytes(handle)
                val memoryAtCutoff = totalBytes(handle)

                // 1. 播放不中断：状态仍是 Playing，且位置继续前进。
                val positionAtCutoff = handle.getPropertyDouble("time-pos")
                val advanced = withTimeout(30_000) {
                    player.events.first {
                        it is PlayerEvent.PositionChanged &&
                            it.position.position.inWholeSeconds > positionAtCutoff.toLong() + 4
                    }
                }
                assertTrue(advanced is PlayerEvent.PositionChanged)
                assertEquals(PlayerState.Playing, player.state.value, "playback must continue after the cutoff")

                // 2. file-cache-bytes 基本停止增长：只允许一次采样间隔内的少量残余写入。
                val fileAfter = fileCacheBytes(handle)
                assertTrue(
                    fileAfter != null && fileAtCutoff != null &&
                        fileAfter - fileAtCutoff < 8L * 1024 * 1024,
                    "the temporary cache file must stop growing after the cutoff " +
                        "(was $fileAtCutoff, now $fileAfter)",
                )

                // 4. 后续缓存转为内存：同一段继续播放期间，内存中的 packet 量明显增长
                //    （磁盘模式下内存只放 metadata，切换后媒体数据开始进内存）。
                //    在回跳之前检查——seek 会重置前向缓冲，之后需要时间重新填充。
                val memoryAfter = totalBytes(handle)
                assertTrue(
                    memoryAfter != null && memoryAtCutoff != null &&
                        memoryAfter - memoryAtCutoff > 1L * 1024 * 1024,
                    "further caching must fall back to memory after the cutoff " +
                        "(total-bytes was $memoryAtCutoff, now $memoryAfter)",
                )

                // 3+5. 已有磁盘缓存仍可用、seekable-ranges 正常：回跳到切换点之前仍落在缓存区间内。
                val ranges = DemuxerCacheStateParser.parseSeekableRanges(
                    handle.getPropertyString("demuxer-cache-state"),
                )
                assertTrue(ranges != null && ranges.isNotEmpty(), "seekable ranges must stay available")
                player.seek(PlayerPosition(2.seconds))
                withTimeout(30_000) { player.events.first { it is PlayerEvent.SeekCompleted } }
                assertEquals(PlayerState.Playing, player.state.value, "seeking into cached data must not stall")

                // 本次会话不再自动重新开启。
                assertEquals(
                    "no",
                    handle.getPropertyString("cache-on-disk"),
                    "the cutoff must not be undone within the same playback session",
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    private fun fileCacheBytes(handle: MPVHandle): Long? =
        DemuxerCacheStateParser.parseFileCacheBytes(handle.getPropertyString("demuxer-cache-state"))

    private fun totalBytes(handle: MPVHandle): Long? =
        Regex("\"total-bytes\":([^,}]*)")
            .find(handle.getPropertyString("demuxer-cache-state").orEmpty())
            ?.groupValues?.get(1)?.trim()?.toLongOrNull()
}

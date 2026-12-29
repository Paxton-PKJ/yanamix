package me.paxton.yanamix.videoplayer.backend.mediamp

import java.nio.file.Files
import java.nio.file.Path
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
import org.junit.Assume.assumeTrue
import org.openani.mediamp.mpv.MPVHandle

/**
 * 临时文件缓存上限的**真实 libmpv 端到端**验证：走生产判定路径（
 * [DesktopMediampMediaPlayer.enforceDiskCacheCutoff] 挂在既有 1 秒缓冲采样上），
 * 确认触达上限后 mpv 真的停止落盘，且五条前提成立。
 *
 * 上限注入一个**很小**的值（64 MiB）而非用户档位的 GB 量级：这样几秒内即可触达，无需下载数 GB。
 * 这正是把上限做成构造参数而非硬编码常量的可测试性收益。
 *
 * ## 来源选择（必须显式，坏路径不回退）
 *
 * - `YANAMIX_NETWORK_RATE_FIXTURE` 指向本地样片 → **本地 fixture 模式**：用 [MediampTestHttpMediaServer]
 *   以 6 MiB/s 节流提供该文件。节流是必要的：环回不限速时整段片源在截止前就被读完，内存增长断言便
 *   没有「后续下载」这一对象。本地模式下用例会在截止时断言服务端**仍有未完成响应**（剩余数据），
 *   证明后续下载前提成立。
 * - 否则 `YANAMIX_CACHE_PROBE_URL` 指向 HTTP 媒体 URL → 旧 URL 模式（不控制服务端节奏，仍保留全部
 *   行为断言，但不做「未完成响应」断言）。
 * - 两者都缺才 `Assume` 显式跳过；配置了坏路径（变量存在但不是文件）**显式失败**，绝不回退到另一模式。
 *
 * 合成 `av://lavfi` 源不走 HTTP，mpv 不会维护磁盘缓存，不能替代本用例。
 *
 * MediaMP 0.5 起 Windows 首次 open 依赖实际 surface（见 [withMediampTestSurface]），故播放体包在真
 * 窗口夹具内；图形环境不可用同样以 `Assume` 跳过。
 */
class MediampDiskCacheCutoffTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test(timeout = 240_000)
    fun reachingTheTempFileLimitStopsDiskWritesWithoutBreakingPlayback() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()

        // 显式选择来源：本地 fixture 优先；配置了却不可用必须显式失败，不静默回退。
        val fixtureRaw = System.getenv(FIXTURE_ENV)
        val localFixture: Path? = if (!fixtureRaw.isNullOrBlank()) {
            val path = Path.of(fixtureRaw)
            check(Files.isRegularFile(path)) {
                "$FIXTURE_ENV is set but does not point to an existing file: $path " +
                    "(refusing to silently fall back to $CACHE_PROBE_URL_ENV)"
            }
            path
        } else {
            null
        }
        val probeRaw = System.getenv(CACHE_PROBE_URL_ENV)
        assumeTrue(
            "either $FIXTURE_ENV (local sample) or $CACHE_PROBE_URL_ENV (HTTP media URL) must be provided; " +
                "synthetic lavfi sources have no disk cache and cannot substitute",
            localFixture != null || !probeRaw.isNullOrBlank(),
        )
        val localServer: MediampTestHttpMediaServer? =
            localFixture?.let { MediampTestHttpMediaServer(it, THROTTLED_SERVER_BYTES_PER_SECOND) }
        val mode = if (localServer != null) {
            "local-fixture($FIXTURE_ENV, ${THROTTLED_SERVER_BYTES_PER_SECOND} B/s)"
        } else {
            "remote-url($CACHE_PROBE_URL_ENV)"
        }
        val probeUrl = localServer?.url ?: requireNotNull(probeRaw) { "$CACHE_PROBE_URL_ENV must be set" }
        println("[cutoff] mode=$mode url=$probeUrl")

        try {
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
                    withMediampTestSurface(player) {
                        // 首次 load 与 PlaybackLoop 用例一致地套 60s 测试终止预算：MediaMP 0.5 首次 open
                        // 依赖 surface redrawer，卡在 Opening 时必须有限时退出（测试失败检测，非产品限制）。
                        withTimeout(60_000) {
                            player.load(PlayerMedia("cutoff", listOf(PlayerMediaSource("s", probeUrl))), null)
                        }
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

                        // 0. 前提：本地模式截止时服务端仍有未完成响应（剩余数据），后续下载才存在。
                        if (localServer != null) {
                            val unfinished = localServer.requests.filter {
                                !it.aborted && it.remainingBytes > 0
                            }
                            assertTrue(
                                unfinished.isNotEmpty(),
                                "at the cutoff the local server must still have an unfinished response " +
                                    "(remaining data) for the \"further caching falls back to memory\" premise; " +
                                    "requests=${localServer.requests}",
                            )
                        }
                        assertTrue(
                            localServer == null || localServer.errors.isEmpty(),
                            "the test HTTP server must not fail on the server side; errors=${localServer?.errors}",
                        )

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
                        println(
                            "[cutoff] fileAtCutoff=$fileAtCutoff memoryAtCutoff=$memoryAtCutoff " +
                                "fileAfter=$fileAfter memoryAfter=$memoryAfter " +
                                "serverRequests=${localServer?.requests} serverErrors=${localServer?.errors}",
                        )
                    }
                } finally {
                    withContext(Dispatchers.IO) { player.release() }
                }
            }
        } finally {
            localServer?.close()
        }
    }

    private fun fileCacheBytes(handle: MPVHandle): Long? =
        DemuxerCacheStateParser.parseFileCacheBytes(handle.getPropertyString("demuxer-cache-state"))

    private fun totalBytes(handle: MPVHandle): Long? =
        Regex("\"total-bytes\":([^,}]*)")
            .find(handle.getPropertyString("demuxer-cache-state").orEmpty())
            ?.groupValues?.get(1)?.trim()?.toLongOrNull()

    private companion object {
        const val FIXTURE_ENV = "YANAMIX_NETWORK_RATE_FIXTURE"
        const val CACHE_PROBE_URL_ENV = "YANAMIX_CACHE_PROBE_URL"

        /**
         * 本地 fixture 模式下每连接节流目标（同网络速率用例的口径）：远高于样片码率（不饿死播放），
         * 又使整段下载持续足够长，确保截止时服务端仍有未服务完的数据。这是**夹具属性**，不是产品限制。
         */
        const val THROTTLED_SERVER_BYTES_PER_SECOND = 6L * 1024 * 1024
    }
}

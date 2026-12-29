package me.paxton.yanamix.videoplayer.backend.mediamp

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerCacheStorage
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import org.openani.mediamp.mpv.MPVHandle
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 流末尾解码诊断日志（`Stream ends prematurely` / `Invalid NAL` / `Packet corrupt` 等）的**归因对照**，
 * 以及磁盘缓存的**回访零回源**测量（D5 未决项）。
 *
 * ## 归因口径（不做无依据结论）
 *
 * 「错误签名相同」不证明「无害」。本类用**同一素材**做两组对照：
 * - **本地 file + 连续播放、无 seek**（对照组）：若随后仍出现这些签名，说明它们**不一定**来自 HTTP 中断；
 * - **受控 localhost HTTP + seek / stop**（实验组）：记录签名出现点与**服务端请求中断事实**
 *   （[MediampTestHttpMediaServer.requests] 的 `aborted` / `servedBytes` / `remainingBytes`）是否相关。
 *
 * 本类**只记录事实并断言服务端自身无失败**，不对签名是否无害下断言——归因结论由运行输出与主管裁定给出。
 *
 * ## 磁盘回访（D5）
 *
 * [backwardSeekIntoAlreadyDownloadedRegionReportsWhetherItRefetches] 在磁盘缓存模式下前向下载一段、
 * 再**回退 seek 到已下载区间内**，记录回访前后服务端请求数/字节——**零新增**才称「零回源」。同时打印
 * 观察到的 `seekable-ranges`，若从未出现多段（多岛）则如实标注「本机未构造出多岛」，不把单段当多岛。
 *
 * 缺 Windows / 图形环境 / 样片时用 JUnit `Assume` 显式跳过。
 */
class MediampStreamLogAttributionTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test(timeout = 180_000)
    fun localFileContinuousPlaybackWithoutSeekIsTheControlGroup() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        val fixture = fixture()
        assumeTrue("$FIXTURES_ENV must contain standard-16x9.mp4", fixture != null)
        runBlocking {
            val sink = SignatureLogSink()
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(mediampTestMachineDispatcher(), logSink = sink).createPlayer()
            }
            try {
                val adapter = assertIs<DesktopMediampMediaPlayer>(player)
                withMediampTestSurface(adapter) {
                    assertIs<PlayerResult.Success<Unit>>(
                        withTimeout(60_000) { adapter.load(media("control", fixture!!.toUri().toString()), null) },
                    )
                    assertIs<PlayerResult.Success<Unit>>(adapter.play())
                    // 连续播放到 3 秒位置（无 seek）——用真实位置事件推进，不用 sleep。
                    withTimeout(30_000) {
                        adapter.events.first { it is PlayerEvent.PositionChanged && it.position.position >= 3.seconds }
                    }
                    assertIs<PlayerResult.Success<Unit>>(adapter.stop())
                }
                println("[stream-log][control:local-file-no-seek] signatures=${sink.signatures}")
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { player.release() }
            }
        }
    }

    @Test(timeout = 180_000)
    fun controlledHttpSeekAndStopCorrelatesSignaturesWithRequestInterruption() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        val fixture = fixture()
        assumeTrue("$FIXTURES_ENV must contain standard-16x9.mp4", fixture != null)
        val server = MediampTestHttpMediaServer(fixture!!, throttleBytesPerSecond = 2L * 1024 * 1024)
        try {
            runBlocking {
                val sink = SignatureLogSink()
                val player = withTimeout(60_000) {
                    WindowsMediampMediaPlayerFactory(mediampTestMachineDispatcher(), logSink = sink).createPlayer()
                }
                try {
                    val adapter = assertIs<DesktopMediampMediaPlayer>(player)
                    withMediampTestSurface(adapter) {
                        assertIs<PlayerResult.Success<Unit>>(
                            withTimeout(60_000) { adapter.load(media("http", server.url), null) },
                        )
                        assertIs<PlayerResult.Success<Unit>>(adapter.play())
                        withTimeout(30_000) {
                            adapter.events.first { it is PlayerEvent.PositionChanged && it.position.position >= 1.seconds }
                        }
                        val requestsBeforeSeek = server.requests.size
                        // 受控 seek：中断当前仍在进行的 HTTP 响应。
                        assertIs<PlayerResult.Success<Unit>>(adapter.seek(PlayerPosition(6.seconds, 30.seconds)))
                        withTimeout(15_000) { adapter.events.first { it is PlayerEvent.SeekCompleted } }
                        withTimeout(30_000) {
                            adapter.events.first { it is PlayerEvent.PositionChanged && it.position.position >= 6.seconds }
                        }
                        assertIs<PlayerResult.Success<Unit>>(adapter.stop())
                        println(
                            "[stream-log][http-seek-stop] requestsBeforeSeek=$requestsBeforeSeek " +
                                "totalRequests=${server.requests.size} " +
                                "abortedRequests=${server.requests.count { it.aborted }}",
                        )
                        server.requests.forEach { println("[stream-log][http-request] $it") }
                        println("[stream-log][http-seek-stop] signatures=${sink.signatures}")
                    }
                    // 服务端自身无失败（客户端断开是正常路径，不计入 errors）。
                    assertEquals(emptyList(), server.errors.map { it.message }, "the test HTTP fixture must not fail")
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) { player.release() }
                }
            }
        } finally {
            server.close()
        }
    }

    @Test(timeout = 240_000)
    fun multiIslandCacheRevisitReportsWhetherItRefetches() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        // 多岛需要「前向已缓存一段 + 远跳后另一段」，故优先用大文件（缺席才退回标准样片）。
        val fixture = largeFixture() ?: fixture()
        assumeTrue("a local fixture (large or standard) is required", fixture != null)
        val cacheDir = Files.createTempDirectory("yanamix-f1-cache-")
        val server = MediampTestHttpMediaServer(fixture!!, throttleBytesPerSecond = 2L * 1024 * 1024)
        try {
            runBlocking {
                val player = withTimeout(60_000) {
                    WindowsMediampMediaPlayerFactory(
                        mainDispatcher = mediampTestMachineDispatcher(),
                        // 磁盘缓存模式：payload 落临时文件，才能谈「已下载区间内回退是否零回源」。
                        cacheSettings = PlayerCacheSettings(
                            forwardDuration = 120.seconds,
                            storage = PlayerCacheStorage.TempFile(fileSizeLimitBytes = 512L * 1024 * 1024),
                            diskCacheDir = cacheDir.toAbsolutePath().toString(),
                        ),
                    ).createPlayer()
                }
                try {
                    val adapter = assertIs<DesktopMediampMediaPlayer>(player)
                    val handle = assertIs<MPVHandle>(adapter.mediamp.impl)
                    // 保留每次 BufferingChanged 的非空区间快照，取「最近一次」判断当前岛集合。
                    val latestRanges = CopyOnWriteArrayList<List<Pair<Duration, Duration>>>()
                    val collector = CoroutineScope(Dispatchers.Default).launch {
                        adapter.events.collect { event ->
                            if (event is PlayerEvent.BufferingChanged) {
                                val ranges = event.buffering.cachedRanges
                                if (ranges != null) latestRanges.add(ranges.map { it.start to it.end })
                            }
                        }
                    }
                    try {
                        withMediampTestSurface(adapter) {
                            assertIs<PlayerResult.Success<Unit>>(
                                withTimeout(60_000) { adapter.load(media("ranges", server.url), null) },
                            )
                            assertIs<PlayerResult.Success<Unit>>(adapter.play())
                            withTimeout(30_000) {
                                adapter.events.first { it is PlayerEvent.PositionChanged && it.position.position >= 2.seconds }
                            }
                            delay(2_500) // 让岛 A（起始段）在节流下部分落地
                            val islandsA = latestRanges.lastOrNull { it.isNotEmpty() }
                            val durationMillis = adapter.mediamp.mediaProperties.value?.durationMillis ?: 0L

                            // 远跳，制造与岛 A 不连续的第二段（岛 B）。
                            val farSeconds = (durationMillis / 1000 * 3 / 5).coerceAtLeast(30L)
                            assertIs<PlayerResult.Success<Unit>>(
                                adapter.seek(PlayerPosition(farSeconds.seconds, (durationMillis / 1000).seconds)),
                            )
                            withTimeout(20_000) { adapter.events.first { it is PlayerEvent.SeekCompleted } }
                            assertIs<PlayerResult.Success<Unit>>(adapter.play())
                            withTimeout(30_000) {
                                adapter.events.first { it is PlayerEvent.PositionChanged && it.position.position >= farSeconds.seconds }
                            }
                            delay(2_500)
                            val islandsB = latestRanges.lastOrNull { it.isNotEmpty() }

                            // 回访岛 A（回到 1 秒）：记录前后请求数/字节。
                            val requestsBefore = server.requests.size
                            val bytesBefore = server.requests.sumOf { it.servedBytes }
                            assertIs<PlayerResult.Success<Unit>>(
                                adapter.seek(PlayerPosition(1.seconds, (durationMillis / 1000).seconds)),
                            )
                            withTimeout(20_000) { adapter.events.first { it is PlayerEvent.SeekCompleted } }
                            delay(2_000)
                            val requestsAfter = server.requests.size
                            val bytesAfter = server.requests.sumOf { it.servedBytes }

                            println("[ranges] durationSeconds=${durationMillis / 1000} farTargetSeconds=$farSeconds")
                            println("[ranges] islandsA(start段)=$islandsA")
                            println("[ranges] islandsB(远跳后)=$islandsB")
                            println(
                                "[ranges][revisit] multiIsland=${(islandsB?.size ?: 0) >= 2} " +
                                    "requestsBefore=$requestsBefore requestsAfter=$requestsAfter " +
                                    "newRequests=${requestsAfter - requestsBefore} " +
                                    "bytesBefore=$bytesBefore bytesAfter=$bytesAfter newBytes=${bytesAfter - bytesBefore}",
                            )
                            println(
                                "[ranges][revisit] cacheState=" +
                                    withContext(adapter.mediamp.mainDispatcher) {
                                        handle.getPropertyString("demuxer-cache-state")
                                    },
                            )
                            server.requests.forEach { println("[ranges][request] $it") }
                            assertTrue(server.errors.isEmpty(), "the test HTTP fixture must not fail")
                        }
                    } finally {
                        collector.cancel()
                    }
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) { player.release() }
                }
            }
        } finally {
            server.close()
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun media(id: String, uri: String): PlayerMedia = PlayerMedia(
        id = id,
        title = id,
        duration = 30.seconds,
        sources = listOf(PlayerMediaSource(id = "$id-src", uri = uri)),
    )

    private fun fixture(): Path? {
        val raw = System.getenv(FIXTURES_ENV) ?: return null
        val file = Path.of(raw).resolve("standard-16x9.mp4")
        return if (Files.isRegularFile(file)) file else null
    }

    /** 大样片（多岛构造用）；缺省则返回 null 由调用方退回标准样片。 */
    private fun largeFixture(): Path? {
        val raw = System.getenv(NETWORK_RATE_FIXTURE_ENV) ?: return null
        val file = Path.of(raw)
        return if (Files.isRegularFile(file)) file else null
    }

    /** 采集流/解码错误签名行（非阻塞，跑在 mpv 日志回调线程上）。 */
    private class SignatureLogSink : MpvLogSink {
        val signatures = CopyOnWriteArrayList<String>()
        override fun beginSession(label: String?) = Unit
        override fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long) {
            if (STREAM_ERROR_SIGNATURES.any { line.contains(it, ignoreCase = true) }) {
                signatures.add("[$prefix] $line")
            }
        }
    }

    private companion object {
        const val FIXTURES_ENV = "YANAMIX_MEDIAMP_DISPLAY_SIZE_FIXTURES"
        const val NETWORK_RATE_FIXTURE_ENV = "YANAMIX_NETWORK_RATE_FIXTURE"
        val STREAM_ERROR_SIGNATURES = listOf(
            "ends prematurely",
            "Invalid NAL",
            "corrupt",
            "Error while decoding",
            "error decoding",
            "Packet corrupt",
        )
    }
}

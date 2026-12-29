package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import org.junit.Assume.assumeTrue

/**
 * 缓存区间上报：验证适配器确实从真实 libmpv 读到 `demuxer-cache-state/seekable-ranges` 并作为
 * [me.paxton.yanamix.videoplayer.api.PlayerBufferingState.cachedRanges] 外发——
 * 进度条的缓存段完全依赖该字段，为 null 时 UI 不画缓存段。
 *
 * 这条链路有两处只能对真实 runtime 才能证伪的假设：
 * 1. `demuxer-cache-state` 是 NODE 属性，其**子路径不可读**（实测全部返回 null），只有整体读为
 *    字符串才拿得到内容——若上游哪天改了表示形式，解析会静默失败、缓存段永远不画。
 * 2. mpv 输出的 JSON 里 `ts-per-stream` 含有与顶层同名的 `cache-end`/`reader-pts`，解析必须
 *    按结构定位而非全文搜索。
 *
 * 数据源用 mpv 内建 lavfi 合成源：它**不产生 seekable-ranges**（实测恒为 `[]`——合成源不经
 * 可 seek 的流缓存），因此这里断言的是「解析成功且语义正确」——即上报**非 null**（区别于
 * 「该指标不可用」）且每一段都是合法区间。区间非空需要真实可 seek 的流，属集成环境范畴，
 * 不在单机测试里依赖外网。
 *
 * MediaMP 0.5 起 Windows 首次 open 依赖实际 surface（见 [withMediampTestSurface]），故本测试用真
 * 窗口夹具包住播放体；非 Windows 或图形环境不可用以 JUnit `Assume` 显式跳过。
 */
class MediampCachedRangesTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test
    fun bufferingEventsCarryParsedSeekableRangesFromRealRuntime() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            try {
                withMediampTestSurface(player) {
                    val media = PlayerMedia(
                        id = "cached-ranges",
                        sources = listOf(
                            PlayerMediaSource(
                                id = "src-1",
                                uri = "av://lavfi:testsrc2=duration=30:size=320x180:rate=30",
                            ),
                        ),
                    )
                    assertIsSuccess(withTimeout(60_000) { player.load(media, null) })
                    assertIsSuccess(player.play())

                    withTimeout(30_000) { player.events.first { it is PlayerEvent.FirstFrameRendered } }
                    // 等首个「携带已解析区间」的缓冲事件：BufferingChanged 每秒一次，最早的几次可能
                    // 早于 demuxer 建立缓存（此时属性尚不可读，字段为 null）。这里要验证的是
                    // 「能读到并解析成功」，因此等到第一次非 null 为准；等不到即链路真的断了。
                    val event = withTimeout(30_000) {
                        player.events.first {
                            it is PlayerEvent.BufferingChanged && it.buffering.cachedRanges != null
                        } as PlayerEvent.BufferingChanged
                    }

                    // 非 null 才说明 demuxer-cache-state 被成功读出并解析：null 表示「该指标不可用」，
                    // 一旦上游改了属性表示形式或子路径可读性，这里会立刻失败而不是静默不画缓存段。
                    val ranges = assertNotNull(
                        event.buffering.cachedRanges,
                        "cachedRanges is null: demuxer-cache-state could not be read or parsed from the " +
                            "real runtime, so the progress bar would silently never draw a cached segment",
                    )
                    // 解析出的每一段都必须是合法区间（端点为绝对时刻、非退化）。
                    ranges.forEach { range ->
                        assertTrue(
                            range.end > range.start,
                            "degenerate cached range $range; endpoints must be absolute timestamps with end > start",
                        )
                        assertTrue(
                            range.start >= Duration.ZERO,
                            "cached range start must be a non-negative absolute timestamp, got ${range.start}",
                        )
                    }
                }
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    private fun assertIsSuccess(result: PlayerResult<Unit>) {
        assertTrue(result is PlayerResult.Success, "expected success, got $result")
    }
}

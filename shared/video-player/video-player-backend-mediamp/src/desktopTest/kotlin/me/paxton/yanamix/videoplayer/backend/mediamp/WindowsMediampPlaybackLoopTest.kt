package me.paxton.yanamix.videoplayer.backend.mediamp

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import org.junit.Assume.assumeTrue
import kotlin.time.Duration.Companion.seconds

/**
 * 真实 native runtime 播放回路测试：用 mpv 内建 lavfi 合成源（无网络/外部文件依赖）驱动完整
 * 适配器状态机——load→play→FirstFrameRendered/PositionChanged→pause→seek→stop。
 *
 * MediaMP 0.3.0（state-v2）起播放命令受主调度器线程约束，适配器已在内部切换（onMachineThread），
 * 因此测试仍可从 runBlocking 直接调用适配器方法。
 *
 * MediaMP 0.5 起 Windows 首次 open 是 surface-dependent（见 [withMediampTestSurface]）：load 会停在
 * Opening 等真实 SkiaLayer redrawer，故本类用真窗口夹具包住播放体。非 Windows 或图形环境不可用时
 * 以 JUnit `Assume` 显式跳过，不靠 return 假装通过。
 *
 * 各 withTimeout 为**测试终止保障**（无 UI 的 CI/本地测试必须有限时退出），不属于产品路径限制。
 */
class WindowsMediampPlaybackLoopTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test
    fun fullPlaybackLoopAgainstSyntheticSource() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        runBlocking {
            val factory = windowsMediampTestFactory()
            val player = withTimeout(60_000) { factory.createPlayer() }
            // 收集器在 Dispatchers.Default 上追加，断言在测试线程上遍历——必须用并发安全容器，
            // 否则遍历期间的追加会抛 ConcurrentModificationException（缓冲事件频率提高后必现）。
            val collected = java.util.concurrent.CopyOnWriteArrayList<PlayerEvent>()
            val acceptSteadyRate = AtomicBoolean(false)
            val steadyRateObserved = CompletableDeferred<Long>()
            val collector = CoroutineScope(Dispatchers.Default).launch {
                player.events.collect { event ->
                    collected.add(event)
                    if (event is PlayerEvent.BufferingChanged) {
                        if (
                            acceptSteadyRate.get() &&
                            !event.buffering.isBuffering &&
                            event.buffering.downloadRateBytesPerSec != null
                        ) {
                            steadyRateObserved.complete(event.buffering.downloadRateBytesPerSec!!)
                        }
                    }
                }
            }
            try {
                withMediampTestSurface(player) {
                    val media = PlayerMedia(
                        id = "synthetic",
                        sources = listOf(
                            PlayerMediaSource(
                                id = "src-1",
                                // mpv 的 av:// 协议 + lavfi 合成 30s 测试图，纯本地解码。
                                uri = "av://lavfi:testsrc2=duration=30:size=320x180:rate=30",
                            ),
                        ),
                    )

                    assertIs<PlayerResult.Success<Unit>>(withTimeout(60_000) { player.load(media, null) })
                    // v2 eager open：load 返回即媒体已打开；未表达播放意图时为 Ready（暂停）。
                    assertEquals(PlayerState.Ready, player.state.value)

                    assertIs<PlayerResult.Success<Unit>>(player.play())
                    // 首帧信号（load epoch 首个 time-pos）必须到达。
                    withTimeout(30_000) {
                        player.events.first { it is PlayerEvent.FirstFrameRendered }
                    }
                    withTimeout(10_000) {
                        player.events.first { it is PlayerEvent.PositionChanged }
                    }
                    acceptSteadyRate.set(true)
                    assertTrue(withTimeout(5_000) { steadyRateObserved.await() } >= 0L)

                    assertIs<PlayerResult.Success<Unit>>(player.pause())
                    assertEquals(PlayerState.Paused, player.state.value)

                    // seek 完成现在由 MediaMP 的 PlaybackEvent.SeekCompleted 转发（不再轮询 mpv seeking）。
                    assertIs<PlayerResult.Success<Unit>>(player.seek(PlayerPosition(10.seconds, 30.seconds)))
                    withTimeout(10_000) {
                        player.events.first { it is PlayerEvent.SeekCompleted }
                    }

                    assertIs<PlayerResult.Success<Unit>>(player.play())
                    assertEquals(PlayerState.Playing, player.state.value)

                    assertIs<PlayerResult.Success<Unit>>(player.stop())
                    assertEquals(PlayerState.Stopped, player.state.value)

                    assertTrue(collected.any { it is PlayerEvent.SourceChanged && it.sourceId == "src-1" })
                    assertTrue(collected.any { it is PlayerEvent.TracksChanged })
                }
            } finally {
                collector.cancelAndJoin()
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    @Test
    fun inPlaceReloadResumesWhenPlaying() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        runBlocking {
            val factory = windowsMediampTestFactory()
            val player = withTimeout(60_000) { factory.createPlayer() }
            try {
                withMediampTestSurface(player) {
                    fun media(id: String) = PlayerMedia(
                        id = id,
                        sources = listOf(
                            PlayerMediaSource(
                                id = "$id-src",
                                uri = "av://lavfi:testsrc2=duration=30:size=320x180:rate=30",
                            ),
                        ),
                    )

                    assertIs<PlayerResult.Success<Unit>>(withTimeout(60_000) { player.load(media("ep1"), null) })
                    assertIs<PlayerResult.Success<Unit>>(player.play())
                    withTimeout(30_000) { player.events.first { it is PlayerEvent.FirstFrameRendered } }

                    // 原地换集（ADR-0029 语义）：stop 旧集 → load 新集；播放意图延续，load 后自动续播。
                    // v2 起起播位置与播放意图都作为 setMediaData 的参数随 open 原生下发，因此 load
                    // 返回时已是 Playing（不再有 Ready→resume 的二段式）。
                    assertIs<PlayerResult.Success<Unit>>(player.stop())
                    // 第二次 load 与首次 load 一致地套 60s 测试终止预算（测试失败检测，非产品限制）。
                    assertIs<PlayerResult.Success<Unit>>(
                        withTimeout(60_000) { player.load(media("ep2"), PlayerPosition(5.seconds, 30.seconds)) },
                    )
                    assertEquals(PlayerState.Playing, player.state.value)
                    withTimeout(10_000) {
                        player.events.first { it is PlayerEvent.PositionChanged }
                    }
                }
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }
}

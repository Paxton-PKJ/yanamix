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
import kotlin.time.Duration.Companion.seconds

/**
 * 真实 native runtime 播放回路测试：用 mpv 内建 lavfi 合成源（无网络/外部文件依赖）驱动完整
 * 适配器状态机——load→play→FirstFrameRendered/PositionChanged→pause→seek→stop。
 *
 * 各 withTimeout 为**测试终止保障**（无 UI 的 CI/本地测试必须有限时退出），不属于产品路径限制。
 */
class WindowsMediampPlaybackLoopTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test
    fun fullPlaybackLoopAgainstSyntheticSource() {
        if (!isWindows) return
        runBlocking {
            val factory = WindowsMediampMediaPlayerFactory()
            val player = withTimeout(60_000) { factory.createPlayer() }
            val collected = mutableListOf<PlayerEvent>()
            val acceptSteadyRate = AtomicBoolean(false)
            val steadyRateObserved = CompletableDeferred<Long>()
            val acceptSeekBuffering = AtomicBoolean(false)
            val seekBufferingStarted = CompletableDeferred<Unit>()
            val seekBufferingFinished = CompletableDeferred<Unit>()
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
                        if (acceptSeekBuffering.get()) {
                            if (event.buffering.isBuffering) {
                                seekBufferingStarted.complete(Unit)
                            } else if (seekBufferingStarted.isCompleted) {
                                seekBufferingFinished.complete(Unit)
                            }
                        }
                    }
                }
            }
            try {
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

                assertIs<PlayerResult.Success<Unit>>(player.load(media, null))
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

                acceptSeekBuffering.set(true)
                assertIs<PlayerResult.Success<Unit>>(player.seek(PlayerPosition(10.seconds, 30.seconds)))
                withTimeout(10_000) { seekBufferingStarted.await() }
                withTimeout(10_000) { seekBufferingFinished.await() }

                assertIs<PlayerResult.Success<Unit>>(player.play())
                assertEquals(PlayerState.Playing, player.state.value)

                assertIs<PlayerResult.Success<Unit>>(player.stop())
                assertEquals(PlayerState.Stopped, player.state.value)

                assertTrue(collected.any { it is PlayerEvent.SourceChanged && it.sourceId == "src-1" })
                assertTrue(collected.any { it is PlayerEvent.TracksChanged })
            } finally {
                collector.cancelAndJoin()
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    @Test
    fun inPlaceReloadResumesWhenPlaying() {
        if (!isWindows) return
        runBlocking {
            val factory = WindowsMediampMediaPlayerFactory()
            val player = withTimeout(60_000) { factory.createPlayer() }
            try {
                fun media(id: String) = PlayerMedia(
                    id = id,
                    sources = listOf(
                        PlayerMediaSource(
                            id = "$id-src",
                            uri = "av://lavfi:testsrc2=duration=30:size=320x180:rate=30",
                        ),
                    ),
                )

                assertIs<PlayerResult.Success<Unit>>(player.load(media("ep1"), null))
                assertIs<PlayerResult.Success<Unit>>(player.play())
                withTimeout(30_000) { player.events.first { it is PlayerEvent.FirstFrameRendered } }

                // 原地换集（ADR-0029 语义）：stop 旧集 → load 新集；播放意图延续，load 后自动续播。
                assertIs<PlayerResult.Success<Unit>>(player.stop())
                assertIs<PlayerResult.Success<Unit>>(
                    player.load(media("ep2"), PlayerPosition(5.seconds, 30.seconds)),
                )
                withTimeout(30_000) {
                    player.events.first { event ->
                        event is PlayerEvent.StateChanged && event.to == PlayerState.Playing
                    }
                }
                withTimeout(10_000) {
                    player.events.first { it is PlayerEvent.PositionChanged }
                }
                // 起播位置折入 mpv `start` 选项（读回属性验证已生效地写入）。lavfi 合成源不可 seek，
                // 无法端到端断言实际起播时刻——该行为已由真实媒体路径（Emby 流可 range-seek）承载。
                val adapter = player as DesktopMediampMediaPlayer
                val startOption = (adapter.mediamp.impl as org.openani.mediamp.mpv.MPVHandle)
                    .getPropertyString("start")
                assertTrue(
                    startOption != null && startOption.startsWith("5"),
                    "expected start option folded to 5s, got $startOption",
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }
}

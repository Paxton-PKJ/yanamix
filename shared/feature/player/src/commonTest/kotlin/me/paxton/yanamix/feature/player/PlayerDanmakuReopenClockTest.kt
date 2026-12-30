package me.paxton.yanamix.feature.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerDanmakuReopenClockTest {
    @Test
    fun reopenAfterOffscreenResumeAndSpeedChangeUsesLatestPositionOnceWithoutRefetch() = runTest {
        val host = DanmakuHostState()
        val target = CountingHost(host)
        val clock = PlayerDanmakuPlaybackClock(host)
        val useCase = FakeDanmakuUseCase()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), target, DanmakuPanelState(), null,
            currentPlaybackPositionMs = { clock.latestPositionMs })
        val identity = testIdentity(testMedia("A", "Show"), null)
        fun event(event: PlayerEvent) = clock.onEvent(event, loader::onPlaybackLoading)

        loader.onMediaScopeChanged(identity, true)
        advanceUntilIdle()
        event(PlayerEvent.PositionChanged(PlayerPosition(1_000.milliseconds)))
        event(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing))
        event(PlayerEvent.FirstFrameRendered())
        host.tick(1_000_000_000L)
        host.tick(1_100_000_000L)
        loader.onMediaScopeChanged(identity, false)
        // Host 卸载后无 tick；这些事件会留下旧的待重锚位置。
        event(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused))
        event(PlayerEvent.PositionChanged(PlayerPosition(1_100.milliseconds)))
        event(PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing))
        event(PlayerEvent.SpeedChanged(PlaybackSpeed(2f)))
        event(PlayerEvent.PositionChanged(PlayerPosition(9_000.milliseconds)))

        loader.onMediaScopeChanged(identity, true)
        assertEquals(listOf(9_000L), target.seeks)
        assertEquals(9_000L, host.currentPositionMs)
        host.tick(20_000_000_000L)
        host.tick(20_100_000_000L)
        assertEquals(9_200L, host.currentPositionMs, "重开后从当前视频位置按原倍率推进")
        loader.onMediaScopeChanged(identity.copy(), true)
        assertEquals(listOf(9_000L), target.seeks, "普通重组不得重复校时")
        assertEquals(1, useCase.resolveQueries.size)
    }

    @Test
    fun reopenPreservesPauseAndBufferingAndSeekUsesTheLatestSample() = runTest {
        for (buffering in listOf(false, true)) {
            val host = DanmakuHostState()
            val clock = PlayerDanmakuPlaybackClock(host)
            val target = CountingHost(host)
            val loader = PlayerDanmakuLoader(this, FakeDanmakuUseCase(), TestDanmakuSettings(), target, DanmakuPanelState(), null,
                currentPlaybackPositionMs = { clock.latestPositionMs })
            val identity = testIdentity(testMedia("A", "Show"), null)
            fun event(event: PlayerEvent) = clock.onEvent(event, loader::onPlaybackLoading)
            loader.onMediaScopeChanged(identity, true)
            advanceUntilIdle()
            event(PlayerEvent.FirstFrameRendered())
            event(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing))
            loader.onMediaScopeChanged(identity, false)
            if (buffering) event(PlayerEvent.BufferingChanged(PlayerBufferingState(true)))
            else event(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused))
            event(PlayerEvent.SeekCompleted(PlayerPosition(7_000.milliseconds)))
            loader.onMediaScopeChanged(identity, true)
            host.tick(10_000_000_000L)
            host.tick(11_000_000_000L)
            assertEquals(7_000L, host.currentPositionMs, "重开不得把合法冻结状态变成播放")
            assertEquals(listOf(7_000L), target.seeks)
            if (buffering) event(PlayerEvent.BufferingChanged(PlayerBufferingState(false)))
            else event(PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing))
            host.tick(12_000_000_000L)
            host.tick(12_100_000_000L)
            assertEquals(7_100L, host.currentPositionMs)
            loader.dispose()
        }
    }

    @Test
    fun reopenBeforeFirstFrameDoesNotStartTheClock() = runTest {
        val host = DanmakuHostState()
        val clock = PlayerDanmakuPlaybackClock(host)
        val loader = PlayerDanmakuLoader(this, FakeDanmakuUseCase(), TestDanmakuSettings(), DanmakuHostLoadTarget(host), DanmakuPanelState(), null,
            currentPlaybackPositionMs = { clock.latestPositionMs })
        val identity = testIdentity(testMedia("A", "Show"), null)
        loader.onMediaScopeChanged(identity, true)
        advanceUntilIdle()
        clock.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing), loader::onPlaybackLoading)
        loader.onMediaScopeChanged(identity, false)
        clock.onEvent(PlayerEvent.PositionChanged(PlayerPosition(6_000.milliseconds)), loader::onPlaybackLoading)
        loader.onMediaScopeChanged(identity, true)
        host.tick(10_000_000_000L)
        host.tick(11_000_000_000L)
        assertEquals(6_000L, host.currentPositionMs)
        clock.onEvent(PlayerEvent.FirstFrameRendered(), loader::onPlaybackLoading)
        host.tick(12_000_000_000L)
        host.tick(12_100_000_000L)
        assertEquals(6_100L, host.currentPositionMs)
    }

    @Test
    fun enablingAnUnloadedMediaCalibratesOnceAndMediaChangeDoesNotSeekTheOldSample() = runTest {
        val host = RecordingDanmakuLoadHost()
        val useCase = FakeDanmakuUseCase(onResolve = { DomainResult.Success(testOutcome("source", "show", listOf("one"))) })
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), host, DanmakuPanelState(), null,
            currentPlaybackPositionMs = { 99_000L })
        val a = testIdentity(testMedia("A", "A"), null)
        loader.onMediaScopeChanged(a, false)
        loader.onMediaScopeChanged(a, true)
        advanceUntilIdle()
        loader.onMediaScopeChanged(a, false)
        loader.onMediaScopeChanged(testIdentity(testMedia("B", "B"), null), true)
        advanceUntilIdle()
        assertEquals(listOf(99_000L), host.seeks)
        assertEquals(2, useCase.resolveQueries.size)
    }

    private class CountingHost(host: DanmakuHostState) : DanmakuLoadHost by DanmakuHostLoadTarget(host) {
        private val target = DanmakuHostLoadTarget(host)
        val seeks = mutableListOf<Long>()
        override fun seek(positionMs: Long) {
            seeks += positionMs
            target.seek(positionMs)
        }
    }
}

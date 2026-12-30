package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.isSessionScoped
import me.paxton.yanamix.videoplayer.api.matchesSessionEpoch
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer

/**
 * 验证弹幕事件订阅（[collectPlayerDanmakuEvents] -> [PlayerDanmakuPlaybackClock] / [PlayerDanmakuLoader]）
 * 与会话边界同口径过滤：
 * - 旧会话（A）滞留的 `Loading` / `SeekCompleted` / `PositionChanged` / `FirstFrameRendered` / `BufferingChanged`
 *   以及无 epoch 标签的事件，在新会话（B）生效后不得复位 B 的时钟、不得清空/重拉 B 的弹幕、也不得提前解除 B 的首帧门控；
 * - 新会话（B）自身的事件照常生效；
 * - 未接线 `currentSessionEpoch == null` 的过渡后端在双 `null` 口径下继续正常工作。
 */
class PlayerDanmakuSessionIsolationTest {

    @Test
    fun staleSessionLoadingSeekPositionFirstFrameAndBufferingDoNotMutateActiveDanmakuOrClock() = runTest {
        val delegate = FakeMediaPlayer()
        val injectedEvents = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 32)
        val player = object : MediaPlayer by delegate {
            override val events: Flow<PlayerEvent> = merge(delegate.events, injectedEvents)
        }
        val guard = PlayerSessionErrorGuard()
        val bridgeA = Any()
        val bridgeB = Any()

        val useCase = FakeDanmakuUseCase(
            onResolve = { query ->
                val id = if (query.title == "ShowB") "b1" else "a1"
                DomainResult.Success(testOutcome("Src", query.title, listOf(id)))
            },
        )
        val loadHost = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(this, useCase, TestDanmakuSettings(), loadHost, panelState, logger = null)
        val hostState = DanmakuHostState()
        val playbackClock = PlayerDanmakuPlaybackClock(hostState)

        var activeBridge: Any = bridgeA
        val collectorJob = launch {
            collectPlayerDanmakuEvents(
                player = player,
                playbackClock = playbackClock,
                onPlaybackLoading = loader::onPlaybackLoading,
                shouldAcceptEvent = { event ->
                    guard.shouldAcceptSessionEvent(
                        bridgeIdentity = activeBridge,
                        eventSessionEpoch = event.sessionEpoch,
                        isSessionScoped = event.isSessionScoped,
                        currentBackendSessionEpoch = player.currentSessionEpoch,
                    )
                },
            )
        }
        advanceUntilIdle()

        // 1) 加载并激活会话 A
        val mediaA = PlayerMedia(id = "A", title = "ShowA", duration = 30.seconds, sources = listOf(PlayerMediaSource("sA", "fake://A")))
        val routeEpochA = guard.beginMediaSession()
        guard.markSessionLoading(routeEpochA, bridgeA)
        player.load(mediaA)
        player.play()
        val epochA = checkNotNull(player.currentSessionEpoch)
        guard.markSessionActive(routeEpochA, bridgeA, backendSessionEpoch = epochA)
        loader.onMediaScopeChanged(testIdentity(testMedia("A", "ShowA"), null), enabled = true)
        advanceUntilIdle()
        assertEquals(1, useCase.resolveQueries.size)
        assertEquals(listOf("a1"), loadHost.loadedIds)

        // 2) 切换到会话 B，先通过 B 的 Loading 把时钟置为等待首帧状态
        val mediaB = PlayerMedia(id = "B", title = "ShowB", duration = 30.seconds, sources = listOf(PlayerMediaSource("sB", "fake://B")))
        val routeEpochB = guard.beginMediaSession(supersededBackendSessionEpoch = epochA)
        activeBridge = bridgeB
        guard.markSessionLoading(routeEpochB, bridgeB)
        player.load(mediaB)
        player.play()
        val epochB = checkNotNull(player.currentSessionEpoch)
        assertTrue(epochB > epochA)
        guard.markSessionActive(routeEpochB, bridgeB, backendSessionEpoch = epochB)
        loader.onMediaScopeChanged(testIdentity(testMedia("B", "ShowB"), null), enabled = true)
        advanceUntilIdle()
        assertEquals(2, useCase.resolveQueries.size)
        assertEquals(listOf("b1"), loadHost.loadedIds)

        // 模拟 B 重新进入等待首帧阶段（尚未收到 B 的 FirstFrameRendered）
        injectedEvents.tryEmit(PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading, sessionEpoch = epochB))
        advanceUntilIdle()
        assertEquals(3, useCase.resolveQueries.size, "B 自身 Loading 触发 B 重装")
        assertEquals(listOf("b1"), loadHost.loadedIds)
        injectedEvents.tryEmit(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing, sessionEpoch = epochB))
        advanceUntilIdle()
        hostState.tick(1_000_000_000L)
        hostState.tick(1_500_000_000L)
        assertEquals(0L, hostState.currentPositionMs, "B 尚未收到首帧前弹幕时钟应保持暂停")

        // 3) 释放旧会话 A 的迟到 FirstFrameRendered 与无标签 FirstFrameRendered：不得提前解除 B 的首帧门控
        injectedEvents.tryEmit(PlayerEvent.FirstFrameRendered(sessionEpoch = epochA))
        injectedEvents.tryEmit(PlayerEvent.FirstFrameRendered(sessionEpoch = null))
        advanceUntilIdle()
        hostState.tick(2_000_000_000L)
        hostState.tick(2_500_000_000L)
        assertEquals(0L, hostState.currentPositionMs, "旧会话或无标签的 FirstFrameRendered 不得解除 B 的首帧门控")

        // 4) B 自身收到 FirstFrameRendered + SeekCompleted(12s)：正常解除首帧门控并推进位置
        injectedEvents.tryEmit(PlayerEvent.FirstFrameRendered(sessionEpoch = epochB))
        injectedEvents.tryEmit(PlayerEvent.SeekCompleted(PlayerPosition(12.seconds, 30.seconds), sessionEpoch = epochB))
        advanceUntilIdle()
        assertEquals(12_000L, playbackClock.latestPositionMs)
        assertEquals(12_000L, hostState.currentPositionMs)
        hostState.tick(3_000_000_000L)
        hostState.tick(3_100_000_000L)
        assertEquals(12_100L, hostState.currentPositionMs, "B 自身首帧到达后应恢复弹幕时钟并随帧推进")

        // 5) B 生效后释放旧会话 A 的全部滞留事件（Loading / SeekCompleted / PositionChanged / BufferingChanged）与无标签事件
        listOf(
            PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Loading, sessionEpoch = epochA),
            PlayerEvent.SeekCompleted(PlayerPosition(29.seconds, 30.seconds), sessionEpoch = epochA),
            PlayerEvent.PositionChanged(PlayerPosition(28.seconds, 30.seconds), sessionEpoch = epochA),
            PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = true), sessionEpoch = epochA),
            PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Loading, sessionEpoch = null),
            PlayerEvent.SeekCompleted(PlayerPosition(27.seconds, 30.seconds), sessionEpoch = null),
            PlayerEvent.PositionChanged(PlayerPosition(26.seconds, 30.seconds), sessionEpoch = null),
            PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = true), sessionEpoch = null),
        ).forEach { injectedEvents.tryEmit(it) }
        advanceUntilIdle()

        assertEquals(3, useCase.resolveQueries.size, "旧会话迟到 Loading 不得清空并重拉 B 的弹幕")
        assertEquals(listOf("b1"), loadHost.loadedIds, "旧会话迟到 Loading 不得清空 B 的已装载弹幕")
        assertEquals(12_000L, playbackClock.latestPositionMs, "旧会话迟到 Position/Loading 不得改写 B 的时钟位置")
        assertEquals(12_100L, hostState.currentPositionMs, "旧会话迟到 SeekCompleted/PositionChanged 不得驱动 B 弹幕跳转")
        hostState.tick(3_200_000_000L)
        assertEquals(12_200L, hostState.currentPositionMs, "旧会话迟到 Loading/Buffering 不得暂停 B 的弹幕时钟")

        // 6) B 自身的 SeekCompleted 仍照常生效
        injectedEvents.tryEmit(PlayerEvent.SeekCompleted(PlayerPosition(20.seconds, 30.seconds), sessionEpoch = epochB))
        advanceUntilIdle()
        assertEquals(20_000L, playbackClock.latestPositionMs)
        assertEquals(20_000L, hostState.currentPositionMs)

        collectorJob.cancel()
        loader.dispose()
    }

    @Test
    fun transitionalBackendWithoutSessionEpochContinuesWorkingWithDanmakuCollector() = runTest {
        val delegate = FakeMediaPlayer()
        val injectedEvents = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 16)
        val player = object : MediaPlayer by delegate {
            override val currentSessionEpoch: Long? = null
            override val events: Flow<PlayerEvent> = injectedEvents
        }
        val hostState = DanmakuHostState()
        val playbackClock = PlayerDanmakuPlaybackClock(hostState)
        var loadingCallbacks = 0

        val collectorJob = launch {
            collectPlayerDanmakuEvents(
                player = player,
                playbackClock = playbackClock,
                onPlaybackLoading = { loadingCallbacks++ },
                shouldAcceptEvent = { it.matchesSessionEpoch(player.currentSessionEpoch) },
            )
        }
        advanceUntilIdle()

        injectedEvents.tryEmit(PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading))
        injectedEvents.tryEmit(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
        injectedEvents.tryEmit(PlayerEvent.FirstFrameRendered())
        injectedEvents.tryEmit(PlayerEvent.SeekCompleted(PlayerPosition(8.seconds, 30.seconds)))
        // 即使在过渡态，带非空 epoch 的不一致事件仍被拒绝
        injectedEvents.tryEmit(PlayerEvent.PositionChanged(PlayerPosition(25.seconds, 30.seconds), sessionEpoch = 1L))
        advanceUntilIdle()

        assertEquals(1, loadingCallbacks)
        assertEquals(8_000L, playbackClock.latestPositionMs)
        assertEquals(8_000L, hostState.currentPositionMs)
        hostState.tick(1_000_000_000L)
        hostState.tick(1_100_000_000L)
        assertEquals(8_100L, hostState.currentPositionMs)

        collectorJob.cancel()
    }

    @Test
    fun futureEpochDuringLoadingDoesNotMutateDanmakuClockWhileLegitimateNewEpochBeforeLoadReturnWorks() = runTest {
        val delegate = FakeMediaPlayer()
        val injectedEvents = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 32)
        val player = object : MediaPlayer by delegate {
            override val events: Flow<PlayerEvent> = merge(delegate.events, injectedEvents)
        }
        val guard = PlayerSessionErrorGuard()
        val bridgeA = Any()
        val bridgeB = Any()
        val hostState = DanmakuHostState()
        val playbackClock = PlayerDanmakuPlaybackClock(hostState)
        var loadingCallbacks = 0

        var activeBridge: Any = bridgeA
        val collectorJob = launch {
            collectPlayerDanmakuEvents(
                player = player,
                playbackClock = playbackClock,
                onPlaybackLoading = { loadingCallbacks++ },
                shouldAcceptEvent = { event ->
                    guard.shouldAcceptSessionEvent(
                        bridgeIdentity = activeBridge,
                        eventSessionEpoch = event.sessionEpoch,
                        isSessionScoped = event.isSessionScoped,
                        currentBackendSessionEpoch = player.currentSessionEpoch,
                    )
                },
            )
        }
        advanceUntilIdle()

        // 1) 激活会话 A
        val mediaA = PlayerMedia(id = "A", title = "ShowA", duration = 30.seconds, sources = listOf(PlayerMediaSource("sA", "fake://A")))
        val routeEpochA = guard.beginMediaSession()
        guard.markSessionLoading(routeEpochA, bridgeA)
        player.load(mediaA)
        player.play()
        val epochA = checkNotNull(player.currentSessionEpoch)
        guard.markSessionActive(routeEpochA, bridgeA, backendSessionEpoch = epochA)
        advanceUntilIdle()
        val loadingCountAfterA = loadingCallbacks

        // 2) 进入会话 B 的 Loading 阶段，后端尚未推进（currentSessionEpoch 仍为 epochA）
        val routeEpochB = guard.beginMediaSession(supersededBackendSessionEpoch = epochA)
        activeBridge = bridgeB
        guard.markSessionLoading(routeEpochB, bridgeB)

        val rogueEpoch = epochA + 10L
        injectedEvents.tryEmit(PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading, sessionEpoch = rogueEpoch))
        injectedEvents.tryEmit(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing, sessionEpoch = rogueEpoch))
        injectedEvents.tryEmit(PlayerEvent.FirstFrameRendered(sessionEpoch = rogueEpoch))
        injectedEvents.tryEmit(PlayerEvent.SeekCompleted(PlayerPosition(27.seconds, 30.seconds), sessionEpoch = rogueEpoch))
        injectedEvents.tryEmit(PlayerEvent.PositionChanged(PlayerPosition(28.seconds, 30.seconds), sessionEpoch = rogueEpoch))
        advanceUntilIdle()

        assertEquals(loadingCountAfterA, loadingCallbacks, "Loading 阶段错误来源的 Loading 不得触发弹幕重载")
        assertTrue(playbackClock.latestPositionMs < 27_000L, "Loading 阶段错误来源的进度/跳转不得污染弹幕时钟")

        // 3) 真实后端开始加载 B（推进 currentSessionEpoch 至 epochB），但尚未调用 markSessionActive（仍在 Loading 阶段）：
        //    合法新源 epochB 发出的 Playing / FirstFrameRendered / PositionChanged 必须被接受。
        val mediaB = PlayerMedia(id = "B", title = "ShowB", duration = 30.seconds, sources = listOf(PlayerMediaSource("sB", "fake://B")))
        player.load(mediaB)
        val epochB = checkNotNull(player.currentSessionEpoch)
        assertTrue(epochB > epochA)
        injectedEvents.tryEmit(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing, sessionEpoch = epochB))
        injectedEvents.tryEmit(PlayerEvent.FirstFrameRendered(sessionEpoch = epochB))
        injectedEvents.tryEmit(PlayerEvent.SeekCompleted(PlayerPosition(9.seconds, 30.seconds), sessionEpoch = epochB))
        advanceUntilIdle()

        assertEquals(9_000L, playbackClock.latestPositionMs, "Loading 阶段合法新源在 load 返回前发出的事件应正常生效")
        assertEquals(9_000L, hostState.currentPositionMs)
        hostState.tick(5_000_000_000L)
        hostState.tick(5_100_000_000L)
        assertEquals(9_100L, hostState.currentPositionMs)

        collectorJob.cancel()
    }
}

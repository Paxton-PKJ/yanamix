package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerPlaybackEventQueueTest {
    private val session = PlaybackSessionRef(PlaybackSessionId("session-1"))
    private val ref = MediaRef(ServerId("server-1"), MediaId("ep-1"))
    private val nextRef = MediaRef(ServerId("server-1"), MediaId("ep-2"))

    @Test
    fun enqueueNeverSuspendsDuringSlowHttpAndPreservesStrictSessionOrder() = runTest {
        val useCase = GatedPlaybackUseCase()
        val startGate = CompletableDeferred<Unit>()
        useCase.startGate = startGate

        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        val callbackOrder = mutableListOf<String>()
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            onEventResult = { _, event, result ->
                assertIs<DomainResult.Success<Unit>>(result)
                callbackOrder += event::class.simpleName.orEmpty()
            },
        )

        // 连续非挂起入队超过 32 条事件（Started + 40 条 PositionChanged + Completed）。
        queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing))
        for (sec in 1..40) {
            queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds)))
        }
        queue.enqueue(PlayerEvent.PlaybackCompleted)

        // 推进调度：worker 应停在 reportStarted 的 gate 上，不得并发触发后续 progress/completed。
        advanceUntilIdle()
        assertEquals(listOf("start:0s"), useCase.calls)
        assertEquals(1, useCase.maxConcurrentCalls)

        // 放行 reportStarted：队列按严格 FIFO 顺序处理所有 40 条 progress 与最后的 completed。
        startGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, useCase.maxConcurrentCalls, "同一会话桥内不得并发调用 onEvent")
        assertEquals(42, useCase.calls.size)
        assertEquals("start:0s", useCase.calls.first())
        for (sec in 1..40) {
            assertEquals("progress:${sec}s", useCase.calls[sec])
        }
        assertEquals("completed:40s", useCase.calls.last())
        assertEquals(42, callbackOrder.size)
        assertEquals("PlaybackCompleted", callbackOrder.last())

        assertIs<DomainResult.Success<Unit>>(queue.close())
    }

    @Test
    fun cancelPendingAndCloseSupersedeStalledReportsWithoutOverlapAndAreIdempotent() = runTest {
        val useCase = GatedPlaybackUseCase()
        val startGate = CompletableDeferred<Unit>()
        useCase.startGate = startGate

        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        var callbackCount = 0
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            onEventResult = { _, _, _ -> callbackCount++ },
        )

        queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing))
        for (sec in 1..40) {
            queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds)))
        }
        advanceUntilIdle()
        assertEquals(listOf("start:0s"), useCase.calls)

        // 退出/换集路径：先 cancelPending 再 close，应立即取消在途 start 并跳过排队的 40 条 progress。
        queue.cancelPending()
        assertIs<DomainResult.Success<Unit>>(queue.close())
        // 幂等关闭：二次调用不再重复触发 close。
        assertIs<DomainResult.Success<Unit>>(queue.close())
        // 关闭后再入队必须静默忽略。
        queue.enqueue(PlayerEvent.PlaybackCompleted)
        advanceUntilIdle()

        assertEquals(1, useCase.maxConcurrentCalls, "close 必须等待 worker 退出后才执行，绝不与 onEvent 并发")
        assertEquals(listOf("start:0s", "close"), useCase.calls)
        assertEquals(0, callbackCount)
    }

    @Test
    fun synchronousAutoNextEligibilityUpdatesDoNotWaitForQueuedHttpAndFailureInvalidatesDuplicate() = runTest {
        val useCase = GatedPlaybackUseCase().apply {
            startGate = CompletableDeferred()
            failCompleted = true
        }
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        val autoNextController = PlayerAutoNextController()
        autoNextController.beginSession(identity = bridge, ref = ref, next = nextRef)

        var claimedNext: MediaRef? = null
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            onEventResult = { resultBridge, event, result ->
                when (result) {
                    is DomainResult.Success -> if (event is PlayerEvent.PlaybackCompleted) {
                        claimedNext = autoNextController.claimCompletion(resultBridge, ref)
                    }
                    is DomainResult.Failure -> if (event is PlayerEvent.PlaybackCompleted) {
                        autoNextController.invalidateSession(resultBridge)
                    }
                }
            },
        )

        // 模拟 PlayerRoute 采集器：同步更新 autoNextController，再非挂起入队。
        fun collectLikeRoute(event: PlayerEvent) {
            if (event is PlayerEvent.StateChanged && event.to == PlayerState.Playing) {
                autoNextController.markPlaying(bridge)
            }
            if (
                event is PlayerEvent.StateChanged &&
                (event.to == PlayerState.Stopped || event.to == PlayerState.Error || event.to == PlayerState.Released)
            ) {
                autoNextController.invalidateActiveSession(bridge)
            }
            queue.enqueue(event)
        }

        collectLikeRoute(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing))
        // 即使 reportStarted 仍挂起，Playing 已同步激活会话；随后连续两个 PlaybackCompleted 入队。
        collectLikeRoute(PlayerEvent.PlaybackCompleted)
        collectLikeRoute(PlayerEvent.PlaybackCompleted)
        advanceUntilIdle()
        assertEquals(listOf("start:0s"), useCase.calls)

        // 放行 start：第一次 Completed 失败并作废会话，第二次 Completed 即使 bridge 返回 no-op Success 也不得认领。
        useCase.startGate!!.complete(Unit)
        advanceUntilIdle()

        assertNull(claimedNext, "首次完成上报失败后，队列里的重复 PlaybackCompleted 不得触发续播")
        assertTrue(useCase.calls.contains("completed:0s"))
        assertIs<DomainResult.Success<Unit>>(queue.close())
    }

    private class GatedPlaybackUseCase : PlaybackUseCase {
        var startGate: CompletableDeferred<Unit>? = null
        var failCompleted: Boolean = false
        val calls = mutableListOf<String>()
        var inFlight = 0
        var maxConcurrentCalls = 0

        private suspend fun <T> track(label: String, block: suspend () -> T): T {
            inFlight++
            if (inFlight > maxConcurrentCalls) maxConcurrentCalls = inFlight
            calls += label
            return try {
                block()
            } finally {
                inFlight--
            }
        }

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> =
            error("unused")

        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> = error("unused")

        override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
            track("start:$position") {
                startGate?.await()
                DomainResult.Success(Unit)
            }

        override suspend fun reportProgress(
            session: PlaybackSessionRef,
            position: Duration,
            reason: PlaybackProgressReason,
            isPaused: Boolean,
        ): DomainResult<Unit> = track("progress:$position") {
            DomainResult.Success(Unit)
        }

        override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
            track("completed:$position") {
                if (failCompleted) {
                    DomainResult.Failure(PlaybackError.NetworkFailure("completed failed"))
                } else {
                    DomainResult.Success(Unit)
                }
            }

        override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
            track("stopped:$position") {
                DomainResult.Success(Unit)
            }

        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> =
            track("close") {
                DomainResult.Success(Unit)
            }
    }

    private object NoopTrackSelectionRepository : TrackSelectionRepository {
        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = DomainResult.Success(null)
        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> =
            DomainResult.Success(Unit)
        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = flowOf(null)
    }
}

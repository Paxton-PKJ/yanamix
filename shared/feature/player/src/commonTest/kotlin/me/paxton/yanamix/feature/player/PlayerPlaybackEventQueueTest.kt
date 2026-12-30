package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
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
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerPlaybackEventQueueTest {
    private val session = PlaybackSessionRef(PlaybackSessionId("session-1"))
    private val session2 = PlaybackSessionRef(PlaybackSessionId("session-2"))
    private val ref = MediaRef(ServerId("server-1"), MediaId("ep-1"))
    private val nextRef = MediaRef(ServerId("server-1"), MediaId("ep-2"))

    @Test
    fun highFrequencyPositionUpdatesCoalesceWithoutDroppingCriticalEventsOrUnboundedBacklog() = runTest {
        val useCase = GatedPlaybackUseCase()
        val startGate = CompletableDeferred<Unit>()
        useCase.startGate = startGate

        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        val callbackEvents = mutableListOf<PlayerEvent>()
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            onEventResult = { _, event, result ->
                assertIs<DomainResult.Success<Unit>>(result)
                callbackEvents += event
            },
        )

        // 先入队 Playing 并推进调度，使 worker 停在慢网络 reportStarted 上。
        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        advanceUntilIdle()
        assertEquals(listOf("start:0s"), useCase.calls)
        assertEquals(1, useCase.maxConcurrentCalls)

        // 慢网络期间涌入 500 条高频 PositionChanged + SeekCompleted + 500 条 PositionChanged + Paused + Completed。
        for (sec in 1..500) {
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds))))
        }
        assertTrue(queue.enqueue(PlayerEvent.SeekCompleted(PlayerPosition(600.seconds))))
        for (sec in 601..1_100) {
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds))))
        }
        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
        assertTrue(queue.enqueue(PlayerEvent.PlaybackCompleted))

        // 相邻位置更新合并为单槽：队列长度保持 O(关键事件数)（5 项），绝不产生 1,000+ 无界积压。
        assertEquals(
            5,
            queue.pendingCountForTest(),
            "连续 PositionChanged 应原地合并，避免无界积压且保留关键事件因果边界",
        )

        // 放行 reportStarted：按严格因果序依次送达合并后的位置与全部关键事件，无一丢弃。
        startGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, useCase.maxConcurrentCalls, "同一会话桥内不得并发调用 onEvent")
        assertEquals(
            listOf(
                "start:0s",
                "progress:500s:Periodic:paused=false",
                "progress:600s:Checkpoint:paused=false",
                "progress:1100s:Periodic:paused=false",
                "progress:1100s:Checkpoint:paused=true",
                "completed:1100s",
            ),
            useCase.calls,
        )
        assertEquals(6, callbackEvents.size)
        assertEquals(PlayerEvent.PlaybackCompleted, callbackEvents.last())

        // Completed 已上报终态，随后 close() 必须幂等不重复上报 stop。
        assertIs<DomainResult.Success<Unit>>(queue.close())
        assertEquals(6, useCase.calls.size)
    }

    @Test
    fun exitPersistsFinalPlaybackPositionWhileCancellingStalledHttpWithoutOverlap() = runTest {
        val useCase = GatedPlaybackUseCase()
        val progressGate = CompletableDeferred<Unit>()
        useCase.progressGate = progressGate

        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
        )

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(10.seconds))))
        advanceUntilIdle()
        // worker 已完成 start:0s，当前卡在 10s 的慢网络 progress 上。
        assertEquals(listOf("start:0s", "progress:10s:Periodic:paused=false"), useCase.calls)

        // 在慢请求挂起期间继续播放到 95s，随后用户退出。
        for (sec in 11..95) {
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds))))
        }

        // 模拟 PlayerRoute 退出路径：先 cancelPending 取消在途慢请求，再立即释放播放器，最后 close 持久化最终位置。
        val executionOrder = mutableListOf<String>()
        queue.cancelPending()
        executionOrder += "native-release"
        assertIs<DomainResult.Success<Unit>>(queue.close())
        executionOrder += "session-closed"

        // 幂等关闭：二次调用不再重复触发 stop。
        assertIs<DomainResult.Success<Unit>>(queue.close())
        // 关闭后再入队必须返回 false 并被忽略。
        assertFalse(queue.enqueue(PlayerEvent.PlaybackCompleted))
        advanceUntilIdle()

        assertEquals(listOf("native-release", "session-closed"), executionOrder)
        assertEquals(1, useCase.maxConcurrentCalls, "close 必须等待 worker 退出后才执行，绝不与 onEvent 并发")
        assertEquals(
            listOf(
                "start:0s",
                "progress:10s:Periodic:paused=false",
                "stopped:95s",
            ),
            useCase.calls,
            "退出时即便在途 progress 被取消，仍必须显式持久化最新播放位置 95s",
        )
    }

    @Test
    fun blockedNetworkIoNeverBlocksNativeReleaseOrderOnExit() = runTest {
        val useCase = GatedPlaybackUseCase().apply {
            progressGate = CompletableDeferred()
            stopGate = CompletableDeferred()
        }
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        val queue = PlayerPlaybackEventQueue(bridge = bridge, scope = this)

        queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing))
        queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(30.seconds)))
        advanceUntilIdle()
        // progress:30s 永久阻塞在网络门上；随后位置推进到 42s。
        queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(42.seconds)))

        var playerReleased = false
        var closeCompleted = false

        val exitJob = launch {
            queue.cancelPending()
            // 原生释放必须在任何慢网络关闭之前完成。
            playerReleased = true
            queue.close()
            closeCompleted = true
        }
        advanceUntilIdle()

        assertTrue(playerReleased, "慢/阻塞网络 IO 不得阻塞原生播放器 release()")
        assertFalse(closeCompleted, "reportStopped 仍停在网络门上，但 release 已完成")

        useCase.stopGate!!.complete(Unit)
        advanceUntilIdle()
        exitJob.join()

        assertTrue(closeCompleted)
        assertEquals("stopped:42s", useCase.calls.last())
    }

    @Test
    fun episodeSwitchPersistsFinalPositionAndIsolatesLateEventsFromSupersededSession() = runTest {
        val useCase = GatedPlaybackUseCase().apply {
            progressGate = CompletableDeferred()
        }
        val bridge1 = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        val queue1 = PlayerPlaybackEventQueue(bridge = bridge1, scope = this)

        // 第一集起播并播放到 88s（期间 15s 的周期上报挂起在慢网络上）。
        assertTrue(queue1.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertTrue(queue1.enqueue(PlayerEvent.PositionChanged(PlayerPosition(15.seconds))))
        advanceUntilIdle()
        for (sec in 16..88) {
            assertTrue(queue1.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds))))
        }

        // 换集：关闭旧会话队列（显式持久化第一集最终位置 88s），构造开启会话隔离门的新会话队列。
        assertIs<DomainResult.Success<Unit>>(queue1.close())
        assertEquals(
            listOf(
                "start:0s",
                "progress:15s:Periodic:paused=false",
                "stopped:88s",
            ),
            useCase.calls,
        )

        // 放行新会话的 progress（模拟正常网络）并记录第二集的调用。
        useCase.progressGate = null
        val ep2UseCase = GatedPlaybackUseCase()
        val bridge2 = PlayerPlaybackEventBridge(
            playbackUseCase = ep2UseCase,
            session = session2,
            ref = nextRef,
            trackSelectionRepository = NoopTrackSelectionRepository,
            initialPosition = 5.seconds,
        )
        val queue2 = PlayerPlaybackEventQueue(
            bridge = bridge2,
            scope = this,
            awaitingSessionStart = true,
        )

        // 旧会话的迟到事件在第二集 load 边界前到达：必须全部被隔离拒绝，绝不污染第二集位置或终态。
        assertFalse(queue2.enqueue(PlayerEvent.PositionChanged(PlayerPosition(88.seconds))))
        assertFalse(queue2.enqueue(PlayerEvent.StateChanged(PlayerState.Buffering, PlayerState.Playing)))
        assertFalse(queue2.enqueue(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped)))
        assertFalse(queue2.enqueue(PlayerEvent.PlaybackCompleted))
        assertFalse(queue2.enqueue(PlayerEvent.ErrorOccurred(PlayerError.PlaybackFailed("stale error"))))
        advanceUntilIdle()
        assertTrue(ep2UseCase.calls.isEmpty(), "旧会话迟到事件不得触发新会话任何上报")

        // 第二集 load 边界到达（Stopped → Loading → Playing）：隔离门打开，按第二集自身初始位置 5s 正常上报。
        assertTrue(queue2.enqueue(PlayerEvent.StateChanged(PlayerState.Stopped, PlayerState.Loading)))
        assertTrue(queue2.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        assertTrue(queue2.enqueue(PlayerEvent.PositionChanged(PlayerPosition(12.seconds))))
        advanceUntilIdle()

        assertEquals(
            listOf(
                "start:5s",
                "progress:12s:Periodic:paused=false",
            ),
            ep2UseCase.calls,
            "第二集必须以自身初始位置 5s 起播，不被旧会话的 88s 或 Stopped 污染",
        )
        assertIs<DomainResult.Success<Unit>>(queue2.close())
        assertEquals("stopped:12s", ep2UseCase.calls.last())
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

        // 模拟 PlayerRoute 采集器：先经 queue.enqueue 过滤与入队，再同步更新 autoNextController。
        fun collectLikeRoute(event: PlayerEvent) {
            if (!queue.enqueue(event)) return
            if (event is PlayerEvent.StateChanged && event.to == PlayerState.Playing) {
                autoNextController.markPlaying(bridge)
            }
            if (
                event is PlayerEvent.StateChanged &&
                (event.to == PlayerState.Stopped || event.to == PlayerState.Error || event.to == PlayerState.Released)
            ) {
                autoNextController.invalidateActiveSession(bridge)
            }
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

    @Test
    fun alternatingPositionAndBufferingStayBoundedAndDeliverSeekPauseUserTracksAndCompletionInOrder() = runTest {
        val useCase = GatedPlaybackUseCase().apply {
            startGate = CompletableDeferred()
        }
        val trackRepo = RecordingTrackSelectionRepository()
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = trackRepo,
        )
        val queue = PlayerPlaybackEventQueue(bridge = bridge, scope = this)

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        advanceUntilIdle()
        assertEquals(listOf("start:0s"), useCase.calls)

        // 上报端停滞期间：PositionChanged 与 BufferingChanged 交替 500 轮，穿插 seek、暂停、用户选轨、自然完成。
        for (sec in 1..500) {
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds))))
            assertTrue(
                queue.enqueue(
                    PlayerEvent.BufferingChanged(
                        PlayerBufferingState(isBuffering = sec % 2 == 0, downloadRateBytesPerSec = sec * 1024L),
                    ),
                ),
            )
        }
        assertTrue(queue.enqueue(PlayerEvent.SeekCompleted(PlayerPosition(600.seconds))))
        assertTrue(
            queue.enqueue(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "2", subtitleTrackId = "5"),
                    origin = TrackChangeOrigin.User,
                ),
            ),
        )
        for (sec in 601..900) {
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds))))
            assertTrue(
                queue.enqueue(
                    PlayerEvent.BufferingChanged(
                        PlayerBufferingState(isBuffering = false, downloadRateBytesPerSec = sec * 1024L),
                    ),
                ),
            )
        }
        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
        assertTrue(queue.enqueue(PlayerEvent.PlaybackCompleted))

        // 交替 PositionChanged + BufferingChanged 不得破坏合并，队列长度只等于 6 个有效桥事件。
        assertEquals(
            6,
            queue.pendingCountForTest(),
            "BufferingChanged 不得打断 PositionChanged 合并或导致队列随交替轮次增长",
        )

        useCase.startGate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            listOf(
                "start:0s",
                "progress:500s:Periodic:paused=false",
                "progress:600s:Checkpoint:paused=false",
                "progress:900s:Periodic:paused=false",
                "progress:900s:Checkpoint:paused=true",
                "completed:900s",
            ),
            useCase.calls,
        )
        assertEquals(
            listOf(ref to UserTrackSelection(audioTrackId = "2", subtitleTrackId = "5")),
            trackRepo.writes,
        )
        assertIs<DomainResult.Success<Unit>>(queue.close())
    }

    @Test
    fun cancelPendingAndClosePreservesReceivedUserTrackSelectionAndFinalPositionOnExitAndSwitch() = runTest {
        val useCase = GatedPlaybackUseCase().apply {
            progressGate = CompletableDeferred()
        }
        val trackRepo = RecordingTrackSelectionRepository()
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = trackRepo,
        )
        val queue = PlayerPlaybackEventQueue(bridge = bridge, scope = this)

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(15.seconds))))
        advanceUntilIdle()
        assertEquals(listOf("start:0s", "progress:15s:Periodic:paused=false"), useCase.calls)

        // progress:15s 停滞期间：用户 seek、暂停并切换音轨/字幕轨，随后立即退出（cancelPending → release → close）。
        assertTrue(queue.enqueue(PlayerEvent.SeekCompleted(PlayerPosition(120.seconds))))
        assertTrue(queue.enqueue(PlayerEvent.PauseCheckpoint(PlayerPosition(125.seconds))))
        assertTrue(
            queue.enqueue(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "3", subtitleTrackId = "7"),
                    origin = TrackChangeOrigin.User,
                ),
            ),
        )

        queue.cancelPending()
        assertIs<DomainResult.Success<Unit>>(queue.close())
        advanceUntilIdle()

        assertEquals(
            listOf(ref to UserTrackSelection(audioTrackId = "3", subtitleTrackId = "7")),
            trackRepo.writes,
            "cancelPending 后 close() 仍必须完成已接收的用户选轨持久化",
        )
        assertEquals(
            listOf(
                "start:0s",
                "progress:15s:Periodic:paused=false",
                "stopped:125s",
            ),
            useCase.calls,
            "退出必须保留最后有效位置 125s",
        )
    }

    @Test
    fun exitCancellingInFlightReportCompletedStillPersistsFinalPositionWithoutAutoNext() = runTest {
        val completedGate = CompletableDeferred<Unit>()
        val useCase = GatedPlaybackUseCase().apply {
            this.completedGate = completedGate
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
                if (result is DomainResult.Success && event is PlayerEvent.PlaybackCompleted) {
                    claimedNext = autoNextController.claimCompletion(resultBridge, ref)
                }
            },
        )

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        autoNextController.markPlaying(bridge)
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(300.seconds))))
        assertTrue(queue.enqueue(PlayerEvent.PlaybackCompleted))
        advanceUntilIdle()
        // worker 正停在等待服务端确认的 reportCompleted 上。
        assertEquals(
            listOf("start:0s", "progress:300s:Periodic:paused=false", "completed:300s"),
            useCase.calls,
        )

        // 用户在等待完成确认期间退出：cancelPending 取消在途 reportCompleted，close() 仍须落盘 stopped:300s 且不触发续播。
        queue.cancelPending()
        assertIs<DomainResult.Success<Unit>>(queue.close())
        advanceUntilIdle()

        assertNull(claimedNext, "退出取消在途完成上报后不得触发自动续播")
        assertEquals(
            "stopped:300s",
            useCase.calls.last(),
            "在途 reportCompleted 被取消后，close() 仍必须持久化最后有效位置",
        )
    }

    @Test
    fun episodeSwitchFlushesOutgoingUserTrackSelectionAndBlocksStaleUserTracksOnIncomingSession() = runTest {
        val ep1UseCase = GatedPlaybackUseCase().apply {
            progressGate = CompletableDeferred()
        }
        val trackRepo = RecordingTrackSelectionRepository()
        val bridge1 = PlayerPlaybackEventBridge(
            playbackUseCase = ep1UseCase,
            session = session,
            ref = ref,
            trackSelectionRepository = trackRepo,
        )
        val queue1 = PlayerPlaybackEventQueue(bridge = bridge1, scope = this)

        assertTrue(queue1.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertTrue(queue1.enqueue(PlayerEvent.PositionChanged(PlayerPosition(20.seconds))))
        advanceUntilIdle()

        // 旧集 progress 停滞期间：交替高频事件 + 用户选轨，随后立即换集。
        for (sec in 21..40) {
            assertTrue(queue1.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds))))
            assertTrue(queue1.enqueue(PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = false))))
        }
        assertTrue(
            queue1.enqueue(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "1", subtitleTrackId = "4"),
                    origin = TrackChangeOrigin.User,
                ),
            ),
        )
        assertIs<DomainResult.Success<Unit>>(queue1.close())
        assertEquals("stopped:40s", ep1UseCase.calls.last())
        assertEquals(
            listOf(ref to UserTrackSelection(audioTrackId = "1", subtitleTrackId = "4")),
            trackRepo.writes,
            "换集关闭旧会话时不得丢失已接收的用户选轨",
        )

        // 新集开启会话隔离门：旧集迟到的位置、缓冲、用户选轨与完成事件均必须拒绝。
        val ep2UseCase = GatedPlaybackUseCase()
        val bridge2 = PlayerPlaybackEventBridge(
            playbackUseCase = ep2UseCase,
            session = session2,
            ref = nextRef,
            trackSelectionRepository = trackRepo,
            initialPosition = 0.seconds,
        )
        val queue2 = PlayerPlaybackEventQueue(
            bridge = bridge2,
            scope = this,
            awaitingSessionStart = true,
        )
        assertFalse(
            queue2.enqueue(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "99"),
                    origin = TrackChangeOrigin.User,
                ),
            ),
        )
        assertFalse(queue2.enqueue(PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = true))))
        assertFalse(queue2.enqueue(PlayerEvent.PositionChanged(PlayerPosition(40.seconds))))
        assertFalse(queue2.enqueue(PlayerEvent.PlaybackCompleted))

        assertTrue(queue2.enqueue(PlayerEvent.StateChanged(PlayerState.Stopped, PlayerState.Loading)))
        assertTrue(queue2.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        advanceUntilIdle()

        assertEquals(listOf("start:0s"), ep2UseCase.calls)
        assertEquals(
            1,
            trackRepo.writes.size,
            "旧集迟到的 TracksChanged(User) 不得污染新集轨道记录",
        )
        assertIs<DomainResult.Success<Unit>>(queue2.close())
    }

    private class GatedPlaybackUseCase : PlaybackUseCase {
        var startGate: CompletableDeferred<Unit>? = null
        var progressGate: CompletableDeferred<Unit>? = null
        var completedGate: CompletableDeferred<Unit>? = null
        var stopGate: CompletableDeferred<Unit>? = null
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
            track("start:${position.inWholeSeconds}s") {
                startGate?.await()
                DomainResult.Success(Unit)
            }

        override suspend fun reportProgress(
            session: PlaybackSessionRef,
            position: Duration,
            reason: PlaybackProgressReason,
            isPaused: Boolean,
        ): DomainResult<Unit> = track("progress:${position.inWholeSeconds}s:$reason:paused=$isPaused") {
            progressGate?.await()
            DomainResult.Success(Unit)
        }

        override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
            track("completed:${position.inWholeSeconds}s") {
                completedGate?.await()
                if (failCompleted) {
                    DomainResult.Failure(PlaybackError.NetworkFailure("completed failed"))
                } else {
                    DomainResult.Success(Unit)
                }
            }

        override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
            track("stopped:${position.inWholeSeconds}s") {
                stopGate?.await()
                DomainResult.Success(Unit)
            }

        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> =
            track("close") {
                DomainResult.Success(Unit)
            }
    }

    private class RecordingTrackSelectionRepository : TrackSelectionRepository {
        val writes = mutableListOf<Pair<MediaRef, UserTrackSelection>>()

        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = DomainResult.Success(null)
        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> {
            writes += ref to selection
            return DomainResult.Success(Unit)
        }
        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = flowOf(null)
    }

    private object NoopTrackSelectionRepository : TrackSelectionRepository {
        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = DomainResult.Success(null)
        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> =
            DomainResult.Success(Unit)
        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = flowOf(null)
    }
}

package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
import me.paxton.yanamix.domain.error.DomainError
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
        val progressGate = CompletableDeferred<Unit>()
        useCase.progressGate = progressGate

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

        // 先入队 Playing + 初始 PositionChanged 并推进调度，使 worker 停在慢进度上报上。
        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(1.seconds))))
        advanceUntilIdle()
        assertEquals(listOf("start:0s", "progress:1s:Periodic:paused=false"), useCase.calls)
        assertEquals(1, useCase.maxConcurrentCalls)

        // 慢上报期间涌入 500 条高频 PositionChanged + SeekCompleted + 500 条 PositionChanged + Paused + Completed。
        for (sec in 2..500) {
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds))))
        }
        assertTrue(queue.enqueue(PlayerEvent.SeekCompleted(PlayerPosition(600.seconds))))
        for (sec in 601..1_100) {
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds))))
        }
        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
        assertTrue(queue.enqueue(PlayerEvent.PlaybackCompleted()))

        // 相邻位置更新合并为单槽：队列长度保持 O(关键事件数)（5 项），绝不产生 1,000+ 无界积压。
        assertEquals(
            5,
            queue.pendingCountForTest(),
            "连续 PositionChanged 应原地合并，避免无界积压且保留关键事件因果边界",
        )

        // 放行慢上报：按严格因果序依次送达合并后的位置与全部关键事件，无一丢弃。
        progressGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, useCase.maxConcurrentCalls, "同一会话桥内顺序 worker 不得并发调用 onEvent")
        assertEquals(
            listOf(
                "start:0s",
                "progress:1s:Periodic:paused=false",
                "progress:500s:Periodic:paused=false",
                "progress:600s:Checkpoint:paused=false",
                "progress:1100s:Periodic:paused=false",
                "progress:1100s:Checkpoint:paused=true",
                "completed:1100s",
            ),
            useCase.calls,
        )
        assertEquals(7, callbackEvents.size)
        assertEquals(PlayerEvent.PlaybackCompleted(), callbackEvents.last())

        // Completed 已上报终态，随后 close() 必须幂等不重复上报 stop。
        assertIs<DomainResult.Success<Unit>>(queue.close())
        assertEquals(7, useCase.calls.size)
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
        assertFalse(queue.enqueue(PlayerEvent.PlaybackCompleted()))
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
        assertFalse(queue2.enqueue(PlayerEvent.PlaybackCompleted()))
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
        // reportStarted 已解耦到独立通道，不阻塞 worker 立即处理 PlaybackCompleted。
        collectLikeRoute(PlayerEvent.PlaybackCompleted())
        collectLikeRoute(PlayerEvent.PlaybackCompleted())
        advanceUntilIdle()
        assertEquals(listOf("start:0s", "completed:0s", "completed:0s"), useCase.calls)

        // 放行 start：第一次 Completed 已失败并作废会话，第二次 Completed 即使 bridge 返回 no-op Success 也不得认领。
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
        assertTrue(queue.enqueue(PlayerEvent.PlaybackCompleted()))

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
        assertTrue(queue.enqueue(PlayerEvent.PlaybackCompleted()))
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
        assertFalse(queue2.enqueue(PlayerEvent.PlaybackCompleted()))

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

    @Test
    fun userTrackSelectionFailureIsRetainedAndCloseStillPersistsFinalPositionWithoutFalseSuccess() = runTest {
        val useCase = GatedPlaybackUseCase()
        val trackRepo = RecordingTrackSelectionRepository().apply {
            failResult = DomainResult.Failure(
                me.paxton.yanamix.domain.error.DomainError.StorageFailure("disk busy"),
            )
        }
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = trackRepo,
        )
        val queue = PlayerPlaybackEventQueue(bridge = bridge, scope = this)

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(30.seconds))))
        assertTrue(
            queue.enqueue(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "2", subtitleTrackId = "6"),
                    origin = TrackChangeOrigin.User,
                ),
            ),
        )
        advanceUntilIdle()
        assertEquals(1, trackRepo.attempts, "worker 应已尝试写入用户选轨一次")

        // worker 中选轨返回 Failure 时不得清除待存选轨；close() 必须保留失败诊断、仍持久化最终位置，且不假报成功。
        val firstClose = queue.close()
        assertIs<DomainResult.Failure>(firstClose, "选轨补写失败时 close() 不得假报 Success")
        assertTrue(firstClose.error.message.contains("disk busy"))
        assertEquals(
            listOf("start:0s", "progress:30s:Periodic:paused=false", "stopped:30s"),
            useCase.calls,
            "最终有效位置 30s 的交接必须独立于选轨成功与否",
        )
        assertEquals(2, trackRepo.attempts, "close() 应补写此前返回 Failure 的用户选轨")

        // 选轨仍失败时再次 close() 不得假报已完成，且不得重复上报 stopped。
        val secondClose = queue.close()
        assertIs<DomainResult.Failure>(secondClose, "选轨仍未成功时二次 close() 不得假报已完成")
        assertEquals(
            1,
            useCase.calls.count { it.startsWith("stopped:") },
            "bridge.close 已成功后重试 close() 不得重复上报 stopped",
        )

        // 恢复存储后再次 close()：补写成功并返回 Success，且仍不重复上报 stopped。
        trackRepo.failResult = null
        assertIs<DomainResult.Success<Unit>>(queue.close())
        assertEquals(listOf(ref to UserTrackSelection(audioTrackId = "2", subtitleTrackId = "6")), trackRepo.writes)
        assertEquals(1, useCase.calls.count { it.startsWith("stopped:") })
    }

    @Test
    fun userTrackSelectionExceptionDuringCloseStillPersistsFinalPositionAndDoesNotReportFalseSuccess() = runTest {
        val useCase = GatedPlaybackUseCase().apply {
            progressGate = CompletableDeferred()
        }
        val trackRepo = RecordingTrackSelectionRepository().apply {
            throwOnSet = IllegalStateException("track db corrupted")
        }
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

        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(75.seconds))))
        assertTrue(
            queue.enqueue(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "4"),
                    origin = TrackChangeOrigin.User,
                ),
            ),
        )
        queue.cancelPending()

        val thrown = runCatching { queue.close() }.exceptionOrNull()
        assertIs<IllegalStateException>(thrown, "选轨写入直接抛错时必须保留异常诊断")
        assertEquals("track db corrupted", thrown.message)
        assertEquals(
            listOf("start:0s", "progress:15s:Periodic:paused=false", "stopped:75s"),
            useCase.calls,
            "bridge.onEvent(trackToFlush) 直接抛错时不得跳过 bridge.close(75s)",
        )

        // 异常未恢复前再次 close() 不得假报已完成。
        val secondThrown = runCatching { queue.close() }.exceptionOrNull()
        assertIs<IllegalStateException>(secondThrown, "抛错后下次 close() 不得直接返回假成功")
        assertEquals(1, useCase.calls.count { it.startsWith("stopped:") })

        // 恢复后再次 close() 补写成功并返回 Success。
        trackRepo.throwOnSet = null
        assertIs<DomainResult.Success<Unit>>(queue.close())
        assertEquals(listOf(ref to UserTrackSelection(audioTrackId = "4")), trackRepo.writes)
        assertEquals(1, useCase.calls.count { it.startsWith("stopped:") })
    }

    @Test
    fun cancellationDuringCloseDoesNotCauseSubsequentCloseToReturnFalseSuccess() = runTest {
        val stopGate = CompletableDeferred<Unit>()
        val useCase = GatedPlaybackUseCase().apply {
            this.stopGate = stopGate
        }
        val trackGate = CompletableDeferred<Unit>()
        val trackRepo = RecordingTrackSelectionRepository().apply {
            setGate = trackGate
        }
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = trackRepo,
        )
        val queue = PlayerPlaybackEventQueue(bridge = bridge, scope = this)

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(65.seconds))))
        advanceUntilIdle()

        // 挂起选轨写入并在第一次 close() 中取消调用方。
        assertTrue(
            queue.enqueue(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "9"),
                    origin = TrackChangeOrigin.User,
                ),
            ),
        )
        queue.cancelPending()

        val firstCloseJob = launch { queue.close() }
        advanceUntilIdle()
        assertEquals(1, trackRepo.attempts)
        assertTrue(useCase.calls.none { it.startsWith("stopped:") })

        // 取消正在写选轨的第一次 close()。
        firstCloseJob.cancel()
        advanceUntilIdle()

        // 放行选轨，但在 reportStopped（远端 HTTP）上再次取消第二次 close()，确认远端 HTTP 不在不可取消区。
        trackGate.complete(Unit)
        val secondCloseJob = launch { queue.close() }
        advanceUntilIdle()
        assertEquals(listOf(ref to UserTrackSelection(audioTrackId = "9")), trackRepo.writes)
        assertEquals(1, useCase.calls.count { it == "stopped:65s" })
        secondCloseJob.cancel()
        advanceUntilIdle()

        // 放行 stopGate 后第三次 close() 才真正完成最终位置交接，绝不在前两次取消后假报成功。
        stopGate.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(queue.close())
        assertEquals(2, useCase.calls.count { it == "stopped:65s" })
        // 真正完成后再次 close() 幂等返回 Success，不再重复上报。
        assertIs<DomainResult.Success<Unit>>(queue.close())
        assertEquals(2, useCase.calls.count { it == "stopped:65s" })
    }

    @Test
    fun alternatingPositionAndIndependentSeekPauseCompactsSupersededPeriodicWithoutDroppingCriticalEvents() = runTest {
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
        val overloadSizes = mutableListOf<Int>()
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            compactionWatermark = 16,
            onOverload = { overloadSizes += it },
        )

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        advanceUntilIdle()
        assertEquals(listOf("start:0s"), useCase.calls)

        // 慢上报期间：位置与 20 次独立 seek / 暂停 / 恢复 / 用户选轨交替到达。
        for (round in 1..20) {
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition((round * 10 + 1).seconds))))
            assertTrue(queue.enqueue(PlayerEvent.SeekCompleted(PlayerPosition((round * 10 + 2).seconds))))
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition((round * 10 + 3).seconds))))
            assertTrue(queue.enqueue(PlayerEvent.PauseCheckpoint(PlayerPosition((round * 10 + 4).seconds))))
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)))
            assertTrue(
                queue.enqueue(
                    PlayerEvent.TracksChanged(
                        tracks = PlayerTracks(),
                        selected = SelectedTrackState(audioTrackId = "$round"),
                        origin = TrackChangeOrigin.User,
                    ),
                ),
            )
        }

        // 压缩已触发：被紧随的 SeekCompleted / PauseCheckpoint 覆盖的周期 PositionChanged、旧选轨与冗余 Playing 被折叠。
        assertTrue(queue.compactionCountForTest() > 0, "超过水位后应触发无损语义压缩")
        assertTrue(queue.overloadCountForTest() > 0, "独立关键动作超过水位时应暴露可观测过载信号")
        assertTrue(overloadSizes.isNotEmpty())
        // 若未压缩队列会达 120 项；压缩后保留 20 Seek + 20 PauseCheckpoint + 20 真正暂停后恢复 Playing + 1 最新 Tracks = 61 项。
        assertTrue(
            queue.pendingCountForTest() <= 65,
            "压缩应折叠所有被覆盖周期快照与旧选轨并保留全部真正暂停后恢复，实际 pending=${queue.pendingCountForTest()}",
        )

        // 放行上报：全部 20 次独立 SeekCompleted 与 20 次独立 PauseCheckpoint 必须按因果序无损送达。
        useCase.startGate!!.complete(Unit)
        advanceUntilIdle()

        val expectedCheckpoints = (1..20).flatMap { round ->
            listOf(
                "progress:${round * 10 + 2}s:Checkpoint:paused=false",
                "progress:${round * 10 + 4}s:Checkpoint:paused=true",
            )
        }
        val actualCheckpoints = useCase.calls.filter { it.contains(":Checkpoint:") }
        assertEquals(expectedCheckpoints, actualCheckpoints, "所有独立 seek 与 pause 检查点必须按因果顺序全部保留")
        assertEquals(
            listOf(ref to UserTrackSelection(audioTrackId = "20")),
            trackRepo.writes,
            "同会话重复选轨应合并保留最新一次用户选择",
        )
        assertIs<DomainResult.Success<Unit>>(queue.close())
    }

    @Test
    fun crossSessionPausedSubscriberHandsOffOldTerminalToOldBridgeAndNeverActivatesOrAutoNextsNewBridge() = runTest {
        val ep1UseCase = GatedPlaybackUseCase()
        val ep2UseCase = GatedPlaybackUseCase()
        val trackRepo = RecordingTrackSelectionRepository()

        val bridge1 = PlayerPlaybackEventBridge(
            playbackUseCase = ep1UseCase,
            session = session,
            ref = ref,
            trackSelectionRepository = trackRepo,
        )
        val bridge2 = PlayerPlaybackEventBridge(
            playbackUseCase = ep2UseCase,
            session = session2,
            ref = nextRef,
            trackSelectionRepository = trackRepo,
            initialPosition = 5.seconds,
        )

        val autoNextController = PlayerAutoNextController()
        autoNextController.beginSession(identity = bridge1, ref = ref, next = nextRef)
        var autoNextClaimed: MediaRef? = null

        val queue1 = PlayerPlaybackEventQueue(
            bridge = bridge1,
            scope = this,
            expectedSessionEpoch = 1L,
        )

        // 模拟播放器总线侧在消费者暂停期间积压了旧集的 Loading / Playing / 位置 / seek / 选轨 / PlaybackCompleted，
        // 消费者本身并未消费这些旧事件（因此 queue1 从未通过 collect 收到它们）。
        val ep1Tracks = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "2", subtitleTrackId = "8"),
            origin = TrackChangeOrigin.User,
        )
        val outgoingSnapshot = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
            sessionEpoch = 1L,
            playingObserved = true,
            latestPosition = 88.seconds,
            latestUserTrackSelection = ep1Tracks,
            terminalEvent = PlayerEvent.PlaybackCompleted(),
        )

        // 换集：PlayerRoute 在切集前将总线侧旧会话快照交接给 queue1.close(...)，确保旧集最终位置与选轨可靠落盘。
        assertIs<DomainResult.Success<Unit>>(queue1.close(sessionSnapshot = outgoingSnapshot))
        assertEquals(
            listOf("progress:88s:Checkpoint:paused=false", "stopped:88s"),
            ep1UseCase.calls,
            "即使消费者一直暂停未收到事件，旧会话桥也必须通过会话快照先记录本地进度再可靠落盘最终位置 88s",
        )
        assertEquals(
            listOf(ref to UserTrackSelection(audioTrackId = "2", subtitleTrackId = "8")),
            trackRepo.writes,
            "旧集未及消费的用户选轨也必须可靠交接给旧会话",
        )

        // 安装新集 bridge2 / queue2（awaitingSessionStart = true），并开启新会话自动续播资格。
        autoNextController.invalidate()
        autoNextController.beginSession(identity = bridge2, ref = nextRef, next = MediaRef(ServerId("server-1"), MediaId("ep-3")))
        val queue2 = PlayerPlaybackEventQueue(
            bridge = bridge2,
            scope = this,
            awaitingSessionStart = true,
            onEventResult = { resultBridge, event, result ->
                if (result is DomainResult.Success && event is PlayerEvent.PlaybackCompleted) {
                    autoNextClaimed = autoNextController.claimCompletion(resultBridge, nextRef)
                }
            },
        )

        // 此时若新集尚未发出自身 Loading/Playing，旧集的迟到位置、seek、终态不得激活新 bridge 或触发自动续播。
        assertFalse(queue2.enqueue(PlayerEvent.PositionChanged(PlayerPosition(88.seconds))))
        assertFalse(queue2.enqueue(PlayerEvent.SeekCompleted(PlayerPosition(60.seconds))))
        assertFalse(queue2.enqueue(PlayerEvent.PlaybackCompleted()))
        advanceUntilIdle()
        assertTrue(ep2UseCase.calls.isEmpty(), "新 bridge 不得被旧集事件激活或收到旧位置")
        assertNull(autoNextClaimed, "旧集 PlaybackCompleted 不得触发新会话自动续播")

        // 新集自身边界到达后，新 bridge 才按自身初始位置 5s 正常启动。
        assertTrue(queue2.enqueue(PlayerEvent.StateChanged(PlayerState.Stopped, PlayerState.Loading)))
        assertTrue(queue2.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        assertTrue(queue2.enqueue(PlayerEvent.PositionChanged(PlayerPosition(12.seconds))))
        advanceUntilIdle()

        assertEquals(
            listOf("start:5s", "progress:12s:Periodic:paused=false"),
            ep2UseCase.calls,
        )
        assertIs<DomainResult.Success<Unit>>(queue2.close())
    }

    @Test
    fun routeExitCleanupStillRunsLocalTeardownAndCancellableCloseWhenNativeReleaseThrows() = runTest {
        val stopGate = CompletableDeferred<Unit>()
        val useCase = GatedPlaybackUseCase().apply {
            this.stopGate = stopGate
        }
        val trackRepo = RecordingTrackSelectionRepository()
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = trackRepo,
        )
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            expectedSessionEpoch = 1L,
        )
        val ep1Tracks = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "5"),
            origin = TrackChangeOrigin.User,
        )

        var diagnosticReleased = false
        val diagnostic = object : PlayerDiagnosticScenario {
            override val mediaId: String = "ep-1"
            override val start: Duration = Duration.ZERO
            override val end: Duration = 90.seconds
            override val segments: List<PlayerDiagnosticScenario.Segment> = emptyList()
            override fun mark(step: String, segment: Int, danmakuVisible: Boolean, position: Duration?) = Unit
            override fun finished(failure: String?) = Unit
            override fun playerReleased() {
                diagnosticReleased = true
            }
        }
        val throwingPlayer = ThrowingReleaseMediaPlayer(
            snapshot = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 1L,
                playingObserved = true,
                latestPosition = 90.seconds,
                latestUserTrackSelection = ep1Tracks,
            ),
            releaseException = IllegalStateException("native mpv release crash"),
        )

        // 原生 release() 直接抛错时：cleanupPlayerRouteOnExit 不得崩溃，仍必须执行本地收尾（diagnostic.playerReleased）
        // 并启动可取消的 closingQueue.close(...)。
        val closeJob = cleanupPlayerRouteOnExit(
            activePlayer = throwingPlayer,
            closingQueue = queue,
            appLogger = null,
            diagnosticScenario = diagnostic,
        )
        assertTrue(throwingPlayer.releaseCalled, "应已调用原生 release()")
        assertTrue(diagnosticReleased, "原生 release() 直接抛错时仍必须执行 diagnosticScenario.playerReleased() 本地收尾")
        assertTrue(closeJob != null)

        advanceUntilIdle()
        // 本地用户选轨已写盘，快照观测到的未消费进度已记录，远端 reportStopped 正停在 stopGate 上。
        assertEquals(listOf(ref to UserTrackSelection(audioTrackId = "5")), trackRepo.writes)
        assertEquals(listOf("progress:90s:Checkpoint:paused=false", "stopped:90s"), useCase.calls)
        assertFalse(closeJob.isCompleted, "远端 HTTP reportStopped 应挂在 stopGate 上")

        // 取消 closeJob 必须能立即取消远端 HTTP（证明远端 HTTP 不在 NonCancellable 中）。
        closeJob.cancel()
        advanceUntilIdle()
        assertTrue(closeJob.isCancelled, "远端 HTTP 关闭协程必须可取消，不得放入 NonCancellable")

        // 放行 stopGate 后再次显式 close()，验证取消后未假报完成，仍可补齐最终位置。
        stopGate.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(queue.close())
        assertEquals(2, useCase.calls.count { it == "stopped:90s" })
    }

    @Test
    fun closeRejectsSessionSnapshotWithMismatchedOrUnboundEpoch() = runTest {
        val trackRepo = RecordingTrackSelectionRepository()
        val ep1Tracks = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "1", subtitleTrackId = "2"),
            origin = TrackChangeOrigin.User,
        )
        val ep1Snapshot = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
            sessionEpoch = 1L,
            playingObserved = true,
            latestPosition = 90.seconds,
            latestUserTrackSelection = ep1Tracks,
            terminalEvent = PlayerEvent.PlaybackCompleted(),
        )

        // 1. 绑定代际为 2L 的队列（ep2）拒绝来自 ep1（sessionEpoch = 1L）与未来会话（sessionEpoch = 3L）的快照。
        val ep2UseCase = GatedPlaybackUseCase()
        val ep2Bridge = PlayerPlaybackEventBridge(
            playbackUseCase = ep2UseCase,
            session = session2,
            ref = nextRef,
            trackSelectionRepository = trackRepo,
        )
        val ep2Queue = PlayerPlaybackEventQueue(
            bridge = ep2Bridge,
            scope = this,
            expectedSessionEpoch = 2L,
        )
        assertIs<DomainResult.Success<Unit>>(ep2Queue.close(sessionSnapshot = ep1Snapshot))
        assertEquals(
            listOf("close"),
            ep2UseCase.calls,
            "错误代际（1L != 2L）的快照不得用 A 的已播标记或位置关闭 B",
        )
        assertTrue(trackRepo.writes.isEmpty(), "错误代际快照中的用户选轨不得写入 B")

        // 2. 未绑定任何代际的队列同样拒绝盲目吸收快照。
        val unboundUseCase = GatedPlaybackUseCase()
        val unboundBridge = PlayerPlaybackEventBridge(
            playbackUseCase = unboundUseCase,
            session = session2,
            ref = nextRef,
            trackSelectionRepository = trackRepo,
        )
        val unboundQueue = PlayerPlaybackEventQueue(
            bridge = unboundBridge,
            scope = this,
        )
        assertIs<DomainResult.Success<Unit>>(unboundQueue.close(sessionSnapshot = ep1Snapshot))
        assertEquals(listOf("close"), unboundUseCase.calls, "未绑定代际的队列不得盲目吸收外部快照")
        assertTrue(trackRepo.writes.isEmpty())
    }

    @Test
    fun midLoadExitRejectsSupersededSessionSnapshotAndAcceptsNewerEpochSnapshot() = runTest {
        val trackRepo = RecordingTrackSelectionRepository()
        val ep1Tracks = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "1"),
            origin = TrackChangeOrigin.User,
        )
        val ep2Tracks = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "2"),
            origin = TrackChangeOrigin.User,
        )

        // 场景 A：load(ep2) 在途且尚未推进后端代际（快照仍停留在旧会话 2L），必须拒绝。
        val preBeginUseCase = GatedPlaybackUseCase()
        val preBeginBridge = PlayerPlaybackEventBridge(
            playbackUseCase = preBeginUseCase,
            session = session2,
            ref = nextRef,
            trackSelectionRepository = trackRepo,
        )
        val preBeginQueue = PlayerPlaybackEventQueue(
            bridge = preBeginBridge,
            scope = this,
            supersededSessionEpoch = 2L,
        )
        assertIs<DomainResult.Success<Unit>>(
            preBeginQueue.close(
                sessionSnapshot = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                    sessionEpoch = 2L,
                    playingObserved = true,
                    latestPosition = 88.seconds,
                    latestUserTrackSelection = ep1Tracks,
                ),
            ),
        )
        assertEquals(listOf("close"), preBeginUseCase.calls, "load 未推进代际前必须拒绝上一会话 2L 的快照")
        assertTrue(trackRepo.writes.isEmpty())

        // 场景 B：load(ep2) 已推进代际至 3L（> 2L），即使在 load 返回前退出也应准确吸收属于 ep2 自身的快照。
        val postBeginUseCase = GatedPlaybackUseCase()
        val postBeginBridge = PlayerPlaybackEventBridge(
            playbackUseCase = postBeginUseCase,
            session = session2,
            ref = nextRef,
            trackSelectionRepository = trackRepo,
        )
        val postBeginQueue = PlayerPlaybackEventQueue(
            bridge = postBeginBridge,
            scope = this,
            supersededSessionEpoch = 2L,
        )
        assertIs<DomainResult.Success<Unit>>(
            postBeginQueue.close(
                sessionSnapshot = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                    sessionEpoch = 3L,
                    playingObserved = true,
                    latestPosition = 12.seconds,
                    latestUserTrackSelection = ep2Tracks,
                ),
            ),
        )
        assertEquals(listOf("progress:12s:Checkpoint:paused=false", "stopped:12s"), postBeginUseCase.calls)
        assertEquals(listOf(nextRef to UserTrackSelection(audioTrackId = "2")), trackRepo.writes)
    }

    @Test
    fun stalledConsumerWithPureIncompressibleCheckpointsAvoidsQuadraticRescansAndPreservesOrder() = runTest {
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
        val overloadSizes = mutableListOf<Int>()
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            compactionWatermark = 16,
            onOverload = { overloadSizes += it },
        )

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        advanceUntilIdle()
        assertEquals(listOf("start:0s"), useCase.calls)

        // 消费者停滞期间：连续注入 200 个纯不可压缩的独立关键检查点（100 SeekCompleted + 100 PauseCheckpoint）。
        for (round in 1..100) {
            assertTrue(queue.enqueue(PlayerEvent.SeekCompleted(PlayerPosition((round * 10 + 1).seconds))))
            assertTrue(queue.enqueue(PlayerEvent.PauseCheckpoint(PlayerPosition((round * 10 + 2).seconds))))
        }

        assertEquals(200, queue.pendingCountForTest(), "独立关键检查点绝不得被静默丢弃")
        assertEquals(1, queue.overloadCountForTest(), "超过水位应记录一次过载事件")
        assertEquals(listOf(17), overloadSizes)
        assertEquals(
            0,
            queue.compactionScanCountForTest(),
            "纯不可压缩检查点序列应由 O(1) 门控直接跳过，扫描次数必须为 0（避免 O(N²) 退化）",
        )
        assertEquals(
            0,
            queue.compactionScannedItemsForTest(),
            "纯不可压缩检查点序列的总扫描条目数必须为 0",
        )

        // 放行停滞消费者：所有 200 个独立检查点必须按严格因果序完整恢复，且队列回落至水位以下。
        useCase.startGate!!.complete(Unit)
        advanceUntilIdle()

        val expected = (1..100).flatMap { round ->
            listOf(
                "progress:${round * 10 + 1}s:Checkpoint:paused=false",
                "progress:${round * 10 + 2}s:Checkpoint:paused=true",
            )
        }
        assertEquals(expected, useCase.calls.filter { it.contains(":Checkpoint:") })
        assertEquals(0, queue.pendingCountForTest())
        assertIs<DomainResult.Success<Unit>>(queue.close())

        // 混合最坏情况：大量不可压缩检查点穿插可压缩选轨，几何退避必须保证扫描次数为 O(log N)、总扫描量线性 O(N)。
        val mixedUseCase = GatedPlaybackUseCase().apply {
            startGate = CompletableDeferred()
        }
        val mixedTrackRepo = RecordingTrackSelectionRepository()
        val mixedBridge = PlayerPlaybackEventBridge(
            playbackUseCase = mixedUseCase,
            session = session2,
            ref = nextRef,
            trackSelectionRepository = mixedTrackRepo,
        )
        val mixedQueue = PlayerPlaybackEventQueue(
            bridge = mixedBridge,
            scope = this,
            compactionWatermark = 16,
        )
        assertTrue(mixedQueue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        advanceUntilIdle()

        for (round in 1..100) {
            assertTrue(mixedQueue.enqueue(PlayerEvent.SeekCompleted(PlayerPosition((round * 10 + 1).seconds))))
            assertTrue(mixedQueue.enqueue(PlayerEvent.PauseCheckpoint(PlayerPosition((round * 10 + 2).seconds))))
            assertTrue(
                mixedQueue.enqueue(
                    PlayerEvent.TracksChanged(
                        tracks = PlayerTracks(),
                        selected = SelectedTrackState(audioTrackId = "$round"),
                        origin = TrackChangeOrigin.User,
                    ),
                ),
            )
        }
        assertTrue(
            mixedQueue.compactionScanCountForTest() <= 15,
            "几何退避下 300 条混合事件扫描次数应为 O(log N)，实际=${mixedQueue.compactionScanCountForTest()}",
        )
        assertTrue(
            mixedQueue.compactionScannedItemsForTest() <= 900,
            "几何退避下总扫描条目数应保持线性 O(N)，实际=${mixedQueue.compactionScannedItemsForTest()}",
        )

        mixedUseCase.startGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(expected, mixedUseCase.calls.filter { it.contains(":Checkpoint:") })
        assertEquals(
            listOf(nextRef to UserTrackSelection(audioTrackId = "100")),
            mixedTrackRepo.writes,
            "恢复后同会话用户选轨仅保留最新一次写入",
        )
        assertIs<DomainResult.Success<Unit>>(mixedQueue.close())
    }

    @Test
    fun authoritativeMatchingEpochSnapshotRevokesStalePendingTrackOnABASelectionWithoutRewritingA() = runTest {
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
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            expectedSessionEpoch = 1L,
        )
        val trackA = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "a1", subtitleTrackId = "s1"),
            origin = TrackChangeOrigin.User,
        )
        val trackB = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "b2", subtitleTrackId = "s2"),
            origin = TrackChangeOrigin.User,
        )
        val trackAAgain = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "a1", subtitleTrackId = "s1"),
            origin = TrackChangeOrigin.User,
        )

        // 1. 用户选 A 交给队列并成功落盘。
        assertTrue(queue.enqueue(trackA))
        advanceUntilIdle()
        assertEquals(listOf(ref to UserTrackSelection(audioTrackId = "a1", subtitleTrackId = "s1")), trackRepo.writes)
        assertEquals(1, trackRepo.attempts)

        // 2. Playing 令 worker 挂在可取消的 reportStarted 上。
        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        advanceUntilIdle()
        assertEquals(listOf("start:0s"), useCase.calls)

        // 3. 用户选 B（bus 与 queue 均已收到），随后用户再选回与第一次值相等的 A（仅 bus 已收到，模拟收集者滞后）。
        assertTrue(queue.enqueue(trackB))
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(45.seconds))))
        val authoritativeSnapshot = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
            sessionEpoch = 1L,
            playingObserved = true,
            latestPosition = 50.seconds,
            latestUserTrackSelection = trackAAgain,
        )

        // 4. 关闭并传入同代际权威快照：必须撤销过期 pending B，不得重写已持久化的 A，且最终位置 50s 交接一次。
        assertIs<DomainResult.Success<Unit>>(queue.close(sessionSnapshot = authoritativeSnapshot))
        assertEquals(
            listOf(ref to UserTrackSelection(audioTrackId = "a1", subtitleTrackId = "s1")),
            trackRepo.writes,
            "同会话 A -> B -> A 关闭时，权威快照 A 必须撤销过期 pending B，且不重复写已持久化的 A",
        )
        assertEquals(1, trackRepo.attempts, "已持久化的 A 不得重复写入")
        assertEquals(
            listOf("start:0s", "progress:50s:Checkpoint:paused=false", "stopped:50s"),
            useCase.calls,
            "最终有效位置仍须先记录未消费进度并恰好交接一次停止",
        )
    }

    @Test
    fun trackSelectionSnapshotMatrixCoversInFlightCancelBPersistedBackToAAndWrongEpochPreservesPending() = runTest {
        val trackA = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "a1"),
            origin = TrackChangeOrigin.User,
        )
        val trackB = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "b2"),
            origin = TrackChangeOrigin.User,
        )
        val trackAAgain = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "a1"),
            origin = TrackChangeOrigin.User,
        )

        // 场景 1：A 已落盘，B 已在途（挂在 setGate 上被 cancelPending 取消），同代际权威快照已切回 A。
        run {
            val useCase = GatedPlaybackUseCase()
            val trackRepo = RecordingTrackSelectionRepository()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = trackRepo,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                expectedSessionEpoch = 3L,
            )
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
            assertTrue(queue.enqueue(trackA))
            advanceUntilIdle()
            assertEquals(listOf(ref to UserTrackSelection(audioTrackId = "a1")), trackRepo.writes)

            val bGate = CompletableDeferred<Unit>()
            trackRepo.setGate = bGate
            assertTrue(queue.enqueue(trackB))
            advanceUntilIdle()
            assertEquals(2, trackRepo.attempts, "B 应已进入在途写入并挂在 setGate 上")

            // 放行/取消 B 后以同代际权威快照 A 关闭：不得重试已取消的 B，也不得重复写 A，最终位置仍交接一次。
            trackRepo.setGate = null
            val snapshotA = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 3L,
                playingObserved = true,
                latestPosition = 62.seconds,
                latestUserTrackSelection = trackAAgain,
            )
            assertIs<DomainResult.Success<Unit>>(queue.close(sessionSnapshot = snapshotA))
            assertEquals(
                listOf(ref to UserTrackSelection(audioTrackId = "a1")),
                trackRepo.writes,
                "B 已在途被取消且权威快照回到 A 时，不得再落盘 B 或重写 A",
            )
            assertEquals(2, trackRepo.attempts)
            assertEquals(listOf("start:0s", "stopped:62s"), useCase.calls)
        }

        // 场景 2：A 落盘 -> B 已生效落盘 -> 收集者滞后未收到切回 A，同代际权威快照为 A，必须落盘 A。
        run {
            val useCase = GatedPlaybackUseCase()
            val trackRepo = RecordingTrackSelectionRepository()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = trackRepo,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                expectedSessionEpoch = 4L,
            )
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
            assertTrue(queue.enqueue(trackA))
            advanceUntilIdle()
            assertTrue(queue.enqueue(trackB))
            advanceUntilIdle()
            assertEquals(
                listOf(
                    ref to UserTrackSelection(audioTrackId = "a1"),
                    ref to UserTrackSelection(audioTrackId = "b2"),
                ),
                trackRepo.writes,
            )

            val snapshotA = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 4L,
                playingObserved = true,
                latestPosition = 74.seconds,
                latestUserTrackSelection = trackAAgain,
            )
            assertIs<DomainResult.Success<Unit>>(queue.close(sessionSnapshot = snapshotA))
            assertEquals(
                listOf(
                    ref to UserTrackSelection(audioTrackId = "a1"),
                    ref to UserTrackSelection(audioTrackId = "b2"),
                    ref to UserTrackSelection(audioTrackId = "a1"),
                ),
                trackRepo.writes,
                "B 已生效后再切回 A（仅快照观测到）时，必须把 A 落盘",
            )
            assertEquals(listOf("start:0s", "stopped:74s"), useCase.calls)
        }

        // 场景 3：错误代际快照（即使携带有值的 A）绝不能清除当前会话的合法 pending B。
        run {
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
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                expectedSessionEpoch = 5L,
            )
            assertTrue(queue.enqueue(trackA))
            advanceUntilIdle()
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
            advanceUntilIdle()
            assertTrue(queue.enqueue(trackB))
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(33.seconds))))

            val wrongEpochSnapshot = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 6L,
                playingObserved = true,
                latestPosition = 999.seconds,
                latestUserTrackSelection = trackAAgain,
            )
            assertIs<DomainResult.Success<Unit>>(queue.close(sessionSnapshot = wrongEpochSnapshot))
            assertEquals(
                listOf(
                    ref to UserTrackSelection(audioTrackId = "a1"),
                    ref to UserTrackSelection(audioTrackId = "b2"),
                ),
                trackRepo.writes,
                "错误代际快照绝不得清除当前会话的合法 pending B",
            )
            assertEquals(
                listOf("start:0s", "progress:33s:Checkpoint:paused=false", "stopped:33s"),
                useCase.calls,
                "错误代际位置不得覆盖当前会话最终位置 33s",
            )
        }
    }

    @Test
    fun inFlightTrackWritePersistedBeforeCancellationDoesNotLoseLatestSnapshotTrackAndCoversReadWriteFailures() = runTest {
        val trackA = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "a1"),
            origin = TrackChangeOrigin.User,
        )
        val trackB = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "b2"),
            origin = TrackChangeOrigin.User,
        )
        val trackAAgain = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "a1"),
            origin = TrackChangeOrigin.User,
        )

        // 场景 1：A 成功，B 已写入 persisted=b2 后挂起 awaitCancellation() 被 cancelPending 取消；
        // 用同 epoch、最终位置 62s、选轨 A 的权威快照 close，必须核实实际落盘状态并补写 A，最终读回 a1。
        run {
            val useCase = GatedPlaybackUseCase()
            val trackRepo = RecordingTrackSelectionRepository()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = trackRepo,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                expectedSessionEpoch = 3L,
            )
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
            assertTrue(queue.enqueue(trackA))
            advanceUntilIdle()
            assertEquals(
                DomainResult.Success(UserTrackSelection(audioTrackId = "a1")),
                trackRepo.get(ref),
            )

            val written = CompletableDeferred<Unit>()
            trackRepo.onSet = { targetRef, selection ->
                trackRepo.writes += targetRef to selection
                written.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            assertTrue(queue.enqueue(trackB))
            written.await()
            assertEquals(
                DomainResult.Success(UserTrackSelection(audioTrackId = "b2")),
                trackRepo.get(ref),
                "B 的底层写入在取消返回前已生效",
            )

            trackRepo.onSet = null
            val snapshotA = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 3L,
                playingObserved = true,
                latestPosition = 62.seconds,
                latestUserTrackSelection = trackAAgain,
            )
            assertIs<DomainResult.Success<Unit>>(queue.close(sessionSnapshot = snapshotA))
            assertEquals(
                DomainResult.Success(UserTrackSelection(audioTrackId = "a1")),
                trackRepo.get(ref),
                "B 写入已生效后在返回前被取消，权威快照回到 A 时最终读回必须是 a1",
            )
            assertEquals(listOf("start:0s", "stopped:62s"), useCase.calls, "终态位置必须独立交接一次")
        }

        // 场景 2：不确定写入后核实读盘返回 Failure 时，明确透出读失败、终态位置仍独立交接一次，且不假报成功；
        // 故障恢复后再次 close 可完成核实与补写，且终态位置不重复上报。
        run {
            val useCase = GatedPlaybackUseCase()
            val trackRepo = RecordingTrackSelectionRepository()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = trackRepo,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                expectedSessionEpoch = 4L,
            )
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
            assertTrue(queue.enqueue(trackA))
            advanceUntilIdle()

            val written = CompletableDeferred<Unit>()
            trackRepo.onSet = { targetRef, selection ->
                trackRepo.writes += targetRef to selection
                written.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            assertTrue(queue.enqueue(trackB))
            written.await()

            trackRepo.onSet = null
            trackRepo.getFailResult = DomainResult.Failure(DomainError.ExternalFailure("track read failed"))
            val snapshotA = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 4L,
                playingObserved = true,
                latestPosition = 62.seconds,
                latestUserTrackSelection = trackAAgain,
            )
            val firstClose = queue.close(sessionSnapshot = snapshotA)
            assertIs<DomainResult.Failure>(firstClose, "核实选轨读盘失败必须明确透出，不得假报成功")
            assertEquals(listOf("start:0s", "stopped:62s"), useCase.calls, "读失败时终态位置仍须独立交接一次")

            trackRepo.getFailResult = null
            assertIs<DomainResult.Success<Unit>>(queue.close())
            assertEquals(
                DomainResult.Success(UserTrackSelection(audioTrackId = "a1")),
                trackRepo.get(ref),
            )
            assertEquals(listOf("start:0s", "stopped:62s"), useCase.calls, "重试关闭不得重复上报终态位置")
        }

        // 场景 3：核实读盘发现是 b2 后补写 A 返回 Failure 时，明确透出写失败、终态位置仍独立交接一次，且重试可补齐。
        run {
            val useCase = GatedPlaybackUseCase()
            val trackRepo = RecordingTrackSelectionRepository()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = trackRepo,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                expectedSessionEpoch = 5L,
            )
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
            assertTrue(queue.enqueue(trackA))
            advanceUntilIdle()

            val written = CompletableDeferred<Unit>()
            trackRepo.onSet = { targetRef, selection ->
                trackRepo.writes += targetRef to selection
                written.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            assertTrue(queue.enqueue(trackB))
            written.await()

            trackRepo.onSet = null
            trackRepo.failResult = DomainResult.Failure(DomainError.ExternalFailure("track write failed"))
            val snapshotA = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 5L,
                playingObserved = true,
                latestPosition = 62.seconds,
                latestUserTrackSelection = trackAAgain,
            )
            val firstClose = queue.close(sessionSnapshot = snapshotA)
            assertIs<DomainResult.Failure>(firstClose, "补写 A 返回 Failure 必须明确透出")
            assertEquals(listOf("start:0s", "stopped:62s"), useCase.calls, "写失败时终态位置仍须独立交接一次")

            trackRepo.failResult = null
            assertIs<DomainResult.Success<Unit>>(queue.close())
            assertEquals(
                DomainResult.Success(UserTrackSelection(audioTrackId = "a1")),
                trackRepo.get(ref),
            )
            assertEquals(listOf("start:0s", "stopped:62s"), useCase.calls)
        }

        // 场景 4：核实读盘直接抛非取消异常时，仍独立交接终态位置一次并透出异常，重试可补写 A。
        run {
            val useCase = GatedPlaybackUseCase()
            val trackRepo = RecordingTrackSelectionRepository()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = trackRepo,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                expectedSessionEpoch = 6L,
            )
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
            assertTrue(queue.enqueue(trackA))
            advanceUntilIdle()

            val written = CompletableDeferred<Unit>()
            trackRepo.onSet = { targetRef, selection ->
                trackRepo.writes += targetRef to selection
                written.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            assertTrue(queue.enqueue(trackB))
            written.await()

            trackRepo.onSet = null
            trackRepo.throwOnGet = IllegalStateException("track read exploded")
            val snapshotA = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 6L,
                playingObserved = true,
                latestPosition = 62.seconds,
                latestUserTrackSelection = trackAAgain,
            )
            val thrown = assertFailsWith<IllegalStateException> {
                queue.close(sessionSnapshot = snapshotA)
            }
            assertEquals("track read exploded", thrown.message)
            assertEquals(listOf("start:0s", "stopped:62s"), useCase.calls, "读盘抛异常时终态位置仍须独立交接一次")

            trackRepo.throwOnGet = null
            assertIs<DomainResult.Success<Unit>>(queue.close())
            assertEquals(
                DomainResult.Success(UserTrackSelection(audioTrackId = "a1")),
                trackRepo.get(ref),
            )
            assertEquals(listOf("start:0s", "stopped:62s"), useCase.calls)
        }

        // 场景 5：B 写入不确定时收到错误代际快照（携带 A 和错误位置 999s），不得覆盖当前会话选轨 B 或最终位置。
        run {
            val useCase = GatedPlaybackUseCase()
            val trackRepo = RecordingTrackSelectionRepository()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = trackRepo,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                expectedSessionEpoch = 7L,
            )
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(44.seconds))))
            assertTrue(queue.enqueue(trackA))
            advanceUntilIdle()

            val written = CompletableDeferred<Unit>()
            trackRepo.onSet = { targetRef, selection ->
                trackRepo.writes += targetRef to selection
                written.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            assertTrue(queue.enqueue(trackB))
            written.await()

            trackRepo.onSet = null
            val wrongEpochSnapshot = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 8L,
                playingObserved = true,
                latestPosition = 999.seconds,
                latestUserTrackSelection = trackAAgain,
            )
            assertIs<DomainResult.Success<Unit>>(queue.close(sessionSnapshot = wrongEpochSnapshot))
            assertEquals(
                DomainResult.Success(UserTrackSelection(audioTrackId = "b2")),
                trackRepo.get(ref),
                "错误代际快照不得覆盖当前会话选轨 B",
            )
            assertEquals(listOf("start:0s", "progress:44s:Periodic:paused=false", "stopped:44s"), useCase.calls)
        }
    }

    @Test
    fun resumePlayingRetryAndAssociatedPositionSurviveCompactionAfterInitialStartFailure() = runTest {
        val useCase = GatedPlaybackUseCase().apply {
            progressGate = CompletableDeferred()
            // 首次 start(0s) 与前 4 轮恢复播放重试失败，第 5 轮恢复播放重试才成功，
            // 验证压缩期间绝不会跨过独立 Paused 把中间恢复 Playing 及其关联位置折掉。
            startFailuresRemaining = 5
        }
        val trackRepo = RecordingTrackSelectionRepository()
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = trackRepo,
        )
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            compactionWatermark = 12,
        )

        // 首次 Playing 失败，随后由初始 PositionChanged 令 worker 停在 progressGate 上以积压并触发压缩。
        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(1.seconds))))
        advanceUntilIdle()
        assertEquals(listOf("start:0s", "progress:1s:Periodic:paused=false"), useCase.calls)

        // 积压 8 轮暂停再恢复，同时穿插可压缩的周期位置与重复用户选轨确保触发压缩。
        for (round in 1..8) {
            val pausePos = (round * 10).seconds
            val resumePos = (round * 10 + 5).seconds
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(pausePos))))
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(resumePos))))
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)))
            // 同播放区间内的连续/冗余 Playing 抖动应与真正暂停后恢复区分开。
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition((round * 10 + 6).seconds))))
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Buffering, PlayerState.Playing)))
            assertTrue(
                queue.enqueue(
                    PlayerEvent.TracksChanged(
                        tracks = PlayerTracks(),
                        selected = SelectedTrackState(audioTrackId = "$round"),
                        origin = TrackChangeOrigin.User,
                    ),
                ),
            )
        }

        assertTrue(queue.compactionCountForTest() > 0, "超过水位且含可压缩条目时应触发压缩")

        useCase.progressGate!!.complete(Unit)
        advanceUntilIdle()

        // 首次 0s 失败，随后第 1..5 轮暂停后恢复的 Playing 均携带各自准确位置 15s, 25s, 35s, 45s, 55s 重试，
        // 第 5 轮（55s）成功后第 6..8 轮恢复 Playing 因 started=true 幂等不再重复上报 start。
        val startCalls = useCase.calls.filter { it.startsWith("start:") }
        assertEquals(
            listOf("start:0s", "start:15s", "start:25s", "start:35s", "start:45s", "start:55s"),
            startCalls,
            "首次 start 失败后，多轮暂停再恢复的有效重试与关联位置不得因压缩消失",
        )
        val pauseCheckpoints = useCase.calls.filter { it.contains(":Checkpoint:paused=true") }
        assertEquals(
            (1..8).map { "progress:${it * 10}s:Checkpoint:paused=true" },
            pauseCheckpoints,
            "每一轮暂停检查点及其关联位置都必须保留",
        )
        assertEquals(
            listOf(ref to UserTrackSelection(audioTrackId = "8")),
            trackRepo.writes,
        )
        assertIs<DomainResult.Success<Unit>>(queue.close())
    }

    @Test
    fun purePauseResumeCyclesDoNotTriggerUnnecessaryScansWhileSameIntervalRedundantPlayingCompacts() = runTest {
        // 1. 纯「暂停 -> 恢复」周期无冗余 Playing，不得触发无效全队列扫描（0 次扫描）。
        run {
            val useCase = GatedPlaybackUseCase().apply {
                startGate = CompletableDeferred()
            }
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = NoopTrackSelectionRepository,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                compactionWatermark = 8,
            )
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
            advanceUntilIdle()

            for (round in 1..20) {
                assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
                assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)))
            }
            assertEquals(0, queue.compactionScanCountForTest(), "纯暂停/恢复周期不含冗余 Playing，扫描次数必须为 0")
            assertEquals(0, queue.compactionScannedItemsForTest())
            useCase.startGate!!.complete(Unit)
            advanceUntilIdle()
            assertIs<DomainResult.Success<Unit>>(queue.close())
        }

        // 2. 同一连续播放区间内（无 Paused）反复 Buffering -> Playing 抖动 + 周期位置应被无损压缩。
        run {
            val useCase = GatedPlaybackUseCase().apply {
                startGate = CompletableDeferred()
            }
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session2,
                ref = nextRef,
                trackSelectionRepository = NoopTrackSelectionRepository,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                compactionWatermark = 8,
            )
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
            advanceUntilIdle()

            for (sec in 1..30) {
                assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds))))
                assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Buffering, PlayerState.Playing)))
            }
            assertTrue(queue.compactionCountForTest() > 0, "同一连续播放区间内的冗余 Playing 抖动应触发压缩")
            assertTrue(
                queue.pendingCountForTest() <= 10,
                "冗余 Playing 与中间位置应被折叠，实际 pending=${queue.pendingCountForTest()}",
            )
            useCase.startGate!!.complete(Unit)
            advanceUntilIdle()
            assertIs<DomainResult.Success<Unit>>(queue.close())
        }
    }

    @Test
    fun onEventOutcomeDistinguishesNoOpDuplicateCompletionAndShouldDispatchSkipsStaleQueuedEvents() = runTest {
        val useCase = GatedPlaybackUseCase().apply {
            startGate = CompletableDeferred()
        }
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        var allowDispatch = true
        val outcomes = mutableListOf<Pair<PlayerEvent, PlayerPlaybackEventBridge.BridgeEventOutcome>>()
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            shouldDispatchEvent = { _, _ -> allowDispatch },
            onEventOutcome = { _, event, outcome, _ -> outcomes += event to outcome },
        )

        // 1) start 挂起期间入队一条待派发事件，随后在派发前将其标记为失效（模拟同集换源后队列里残留旧源事件）。
        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        advanceUntilIdle()
        assertTrue(queue.enqueue(PlayerEvent.PlaybackCompleted()))
        allowDispatch = false
        useCase.startGate!!.complete(Unit)
        advanceUntilIdle()

        assertTrue(
            useCase.calls.none { it.startsWith("completed:") },
            "shouldDispatchEvent 返回 false 时不得派发已入队的旧源事件",
        )
        assertEquals(1, outcomes.size, "仅已派发的 Playing 应收到 outcome 回调")

        // 2) 恢复派发：首次真实完成上报 completionReported == true，重复 PlaybackCompleted 走 no-op 时为 false。
        allowDispatch = true
        assertTrue(queue.enqueue(PlayerEvent.PlaybackCompleted()))
        assertTrue(queue.enqueue(PlayerEvent.PlaybackCompleted()))
        advanceUntilIdle()

        val completedOutcomes = outcomes.filter { it.first is PlayerEvent.PlaybackCompleted }
        assertEquals(2, completedOutcomes.size)
        assertTrue(completedOutcomes[0].second.completionReported, "首次真实完成上报应返回 completionReported=true")
        assertFalse(completedOutcomes[1].second.completionReported, "重复 no-op 成功不得返回 completionReported=true")
        assertEquals(1, useCase.calls.count { it.startsWith("completed:") })
        assertIs<DomainResult.Success<Unit>>(queue.close())
    }

    @Test
    fun stalledReportStartDoesNotBlockProgressCheckpointsPausedOrUserTracksAndPersistsStopOnClose() = runTest {
        val startEntered = CompletableDeferred<Unit>()
        val startGate = CompletableDeferred<Unit>()
        var startCancelled = false
        val useCase = LocalFirstPlaybackUseCase(
            onStart = {
                startEntered.complete(Unit)
                try {
                    startGate.await()
                    DomainResult.Success(Unit)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    startCancelled = true
                    throw e
                }
            },
        )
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
        assertTrue(queue.enqueue(PlayerEvent.SeekCompleted(PlayerPosition(42.seconds))))
        assertTrue(queue.enqueue(PlayerEvent.PauseCheckpoint(PlayerPosition(50.seconds))))
        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
        assertTrue(
            queue.enqueue(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "2", subtitleTrackId = "5"),
                    origin = TrackChangeOrigin.User,
                ),
            ),
        )
        advanceUntilIdle()

        assertTrue(startEntered.isCompleted, "reportStart 应已启动")
        assertFalse(startCancelled, "退出前 reportStart 仍在途")
        assertEquals(
            listOf(15.seconds, 42.seconds, 50.seconds, 50.seconds),
            useCase.progressPositions,
            "reportStart 挂起期间，PositionChanged / SeekCompleted / PauseCheckpoint / Paused 必须继续送达",
        )
        assertEquals(
            listOf(ref to UserTrackSelection(audioTrackId = "2", subtitleTrackId = "5")),
            trackRepo.writes,
            "reportStart 挂起期间，用户选轨必须继续落盘",
        )

        // 退出：cancelPending 立即取消在途 reportStart，close 将最终位置持久化进 stopSink。
        queue.cancelPending()
        assertIs<DomainResult.Success<Unit>>(queue.close())
        advanceUntilIdle()

        assertTrue(startCancelled, "cancelPending / close 必须立即取消在途 reportStart 协程")
        assertEquals(
            listOf(50.seconds),
            useCase.enqueuedStops,
            "退出时必须在 stopSink 中持久化最新播放位置 50s",
        )
    }

    @Test
    fun immediateExitAfterPositionChangedBeforeWorkerDrainsPersistsReportStopWithoutBlockingRelease() = runTest {
        val startGate = CompletableDeferred<Unit>()
        var startCancelled = false
        val useCase = LocalFirstPlaybackUseCase(
            onStart = {
                try {
                    startGate.await()
                    DomainResult.Success(Unit)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    startCancelled = true
                    throw e
                }
            },
        )
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        val queue = PlayerPlaybackEventQueue(bridge = bridge, scope = this)

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        advanceUntilIdle()

        // PositionChanged 刚入队、worker 尚未消费即触发退出路径。
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(77.seconds))))
        val order = mutableListOf<String>()
        queue.cancelPending()
        order += "native-release"
        assertIs<DomainResult.Success<Unit>>(queue.close())
        order += "queue-closed"
        advanceUntilIdle()

        assertEquals(listOf("native-release", "queue-closed"), order)
        assertTrue(startCancelled, "在途 reportStart 必须被立即取消")
        assertEquals(
            listOf(77.seconds),
            useCase.progressPositions,
            "worker 未及消费 PositionChanged 时，close() 必须先记录本地进度",
        )
        assertEquals(
            listOf(77.seconds),
            useCase.enqueuedStops,
            "记录本地进度后必须持久化 ReportStop 到 stopSink",
        )
    }

    @Test
    fun stalledOrFailedReportStartWithoutProgressSkipsStopSinkAndPreservesStartFailure() = runTest {
        // 1. Stalled start + Playing only (no PositionChanged / SeekCompleted / PauseCheckpoint) -> no ReportStop.
        val stalledGate = CompletableDeferred<Unit>()
        val stalledUseCase = LocalFirstPlaybackUseCase(
            onStart = {
                stalledGate.await()
                DomainResult.Success(Unit)
            },
        )
        val q1 = PlayerPlaybackEventQueue(
            bridge = PlayerPlaybackEventBridge(
                playbackUseCase = stalledUseCase,
                session = session,
                ref = ref,
                trackSelectionRepository = NoopTrackSelectionRepository,
                initialPosition = 120.seconds,
            ),
            scope = this,
        )
        assertTrue(q1.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        advanceUntilIdle()
        assertIs<DomainResult.Success<Unit>>(q1.close())
        assertTrue(stalledUseCase.enqueuedStops.isEmpty(), "仅有 Playing 而无实际进度事件时不得写入 ReportStop")
        assertTrue(stalledUseCase.progressPositions.isEmpty())

        // 2. Failed start + Playing only -> preserves startFailure and skips stopSink.
        val failingUseCase = LocalFirstPlaybackUseCase(
            onStart = { DomainResult.Failure(PlaybackError.NetworkFailure("offline")) },
        )
        val q2 = PlayerPlaybackEventQueue(
            bridge = PlayerPlaybackEventBridge(
                playbackUseCase = failingUseCase,
                session = session2,
                ref = nextRef,
                trackSelectionRepository = NoopTrackSelectionRepository,
            ),
            scope = this,
        )
        assertTrue(q2.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        advanceUntilIdle()
        val closeFailure = assertIs<DomainResult.Failure>(q2.close())
        assertIs<PlaybackError.NetworkFailure>(closeFailure.error)
        assertTrue(failingUseCase.enqueuedStops.isEmpty(), "start 失败且无播放进度时必须跳过 stopSink 并保留 startFailure")
        assertTrue(failingUseCase.progressPositions.isEmpty())
    }

    @Test
    fun lateNonCancellableReportStartCompletionAfterCloseDoesNotBlockCloseOrEmitStaleCallback() = runTest {
        val lateStartGate = CompletableDeferred<Unit>()
        val startEntered = CompletableDeferred<Unit>()
        val stoppedPositions = mutableListOf<Duration>()
        val callbackEvents = mutableListOf<PlayerEvent>()
        val useCase = object : PlaybackUseCase {
            override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("unused")
            override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> = error("unused")
            override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
                startEntered.complete(Unit)
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    lateStartGate.await()
                }
                return DomainResult.Success(Unit)
            }
            override suspend fun reportProgress(
                session: PlaybackSessionRef,
                position: Duration,
                reason: PlaybackProgressReason,
                isPaused: Boolean,
            ): DomainResult<Unit> = DomainResult.Success(Unit)
            override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
                DomainResult.Success(Unit)
            override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
                stoppedPositions += position
                return DomainResult.Success(Unit)
            }
            override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> = DomainResult.Success(Unit)
        }
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            onEventResult = { _, event, _ -> callbackEvents += event },
        )

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(30.seconds))))
        advanceUntilIdle()
        assertTrue(startEntered.isCompleted)

        // close() must complete immediately without waiting for the non-cancellable reportStart.
        assertIs<DomainResult.Success<Unit>>(queue.close())
        assertEquals(listOf(30.seconds), stoppedPositions)
        val callbacksBeforeLateStart = callbackEvents.size

        // Release late reportStart completion: must be ignored safely without firing stale callbacks.
        lateStartGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(callbacksBeforeLateStart, callbackEvents.size)
    }

    @Test
    fun concurrentPlaybackCompletedDuringStalledReportStartStillAwaitsServerConfirmation() = runTest {
        val startGate = CompletableDeferred<Unit>()
        val confirmationGate = CompletableDeferred<DomainResult<Unit>>()
        val confirmationEntered = CompletableDeferred<Unit>()
        val useCase = LocalFirstPlaybackUseCase(
            onStart = {
                startGate.await()
                DomainResult.Success(Unit)
            },
            onAwaitConfirmation = {
                confirmationEntered.complete(Unit)
                confirmationGate.await()
            },
        )
        val outcomes = mutableListOf<Pair<PlayerEvent, PlayerPlaybackEventBridge.BridgeEventOutcome>>()
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = this,
            onEventOutcome = { _, event, outcome, _ -> outcomes += event to outcome },
        )

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(120.seconds))))
        assertTrue(queue.enqueue(PlayerEvent.PlaybackCompleted()))
        advanceUntilIdle()

        assertTrue(confirmationEntered.isCompleted, "自然播完必须等待服务端确认")
        assertEquals(listOf(120.seconds), useCase.enqueuedStops)
        assertTrue(
            outcomes.none { it.first is PlayerEvent.PlaybackCompleted },
            "服务端确认完成前不得提前派发 PlaybackCompleted 成功结果",
        )

        // Release late reportStart while completion confirmation is still in flight -> ignored safely.
        startGate.complete(Unit)
        advanceUntilIdle()
        assertTrue(outcomes.none { it.first is PlayerEvent.StateChanged })

        confirmationGate.complete(DomainResult.Success(Unit))
        advanceUntilIdle()
        val completedOutcome = outcomes.single { it.first is PlayerEvent.PlaybackCompleted }.second
        assertIs<DomainResult.Success<Unit>>(completedOutcome.result)
        assertTrue(completedOutcome.completionReported)
        assertIs<DomainResult.Success<Unit>>(queue.close())
    }

    @Test
    fun preparedOnlyReadyWithInitialPositionClosesSessionWithoutProgressOrStop() = runTest {
        // 1. Ready + initial PositionChanged(0s), worker drained before close -> close(session) only.
        run {
            val useCase = GatedPlaybackUseCase()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = NoopTrackSelectionRepository,
                initialPosition = Duration.ZERO,
            )
            val queue = PlayerPlaybackEventQueue(bridge = bridge, scope = this)

            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Ready)))
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(Duration.ZERO))))
            advanceUntilIdle()

            assertIs<DomainResult.Success<Unit>>(queue.close())
            assertEquals(
                listOf("close"),
                useCase.calls,
                "仅 Ready + 0s 初始位置关闭时只能清理会话，不得写入 progress 或 stop",
            )
        }

        // 2. Ready + non-zero resume PositionChanged(120s), worker drained before close -> close(session) only.
        run {
            val useCase = GatedPlaybackUseCase()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = NoopTrackSelectionRepository,
                initialPosition = 120.seconds,
            )
            val queue = PlayerPlaybackEventQueue(bridge = bridge, scope = this)

            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Ready)))
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(120.seconds))))
            advanceUntilIdle()

            assertIs<DomainResult.Success<Unit>>(queue.close())
            assertEquals(
                listOf("close"),
                useCase.calls,
                "仅 Ready + 非零续播初始位置关闭时只能清理会话，不得写入 progress 或 stop",
            )
        }

        // 3. Ready + non-zero resume PositionChanged(120s), closed immediately before worker drains -> close(session) only.
        run {
            val useCase = GatedPlaybackUseCase()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = NoopTrackSelectionRepository,
                initialPosition = 120.seconds,
            )
            val queue = PlayerPlaybackEventQueue(bridge = bridge, scope = this)

            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Ready)))
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(120.seconds))))

            assertIs<DomainResult.Success<Unit>>(queue.close())
            assertEquals(
                listOf("close"),
                useCase.calls,
                "worker 未消费 Ready 初始位置即关闭时也只能清理会话，不得写入 progress 或 stop",
            )
        }

        // 4. Ready + non-zero initial position, then Playing with stalled start and no post-Playing progress ->
        //    must not synthesize Checkpoint progress or enqueue ReportStop.
        run {
            val startGate = CompletableDeferred<Unit>()
            val useCase = LocalFirstPlaybackUseCase(
                onStart = {
                    startGate.await()
                    DomainResult.Success(Unit)
                },
            )
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = NoopTrackSelectionRepository,
                initialPosition = 120.seconds,
            )
            val queue = PlayerPlaybackEventQueue(bridge = bridge, scope = this)

            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Ready)))
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(120.seconds))))
            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
            advanceUntilIdle()

            assertIs<DomainResult.Success<Unit>>(queue.close())
            assertTrue(
                useCase.progressPositions.isEmpty(),
                "起播前初始位置不得被误判为起播后的真实进度",
            )
            assertTrue(
                useCase.enqueuedStops.isEmpty(),
                "仅有起播前初始位置和未确认的 Playing 时不得写入 ReportStop",
            )
        }
    }

    @Test
    fun preparedOnlySnapshotWithPlayingObservedFalseAndLatestPositionClosesSessionWithoutProgressOrStop() = runTest {
        // 1. Matching-epoch snapshot with playingObserved=false and non-zero latestPosition -> close(session) only.
        run {
            val useCase = GatedPlaybackUseCase()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = NoopTrackSelectionRepository,
                initialPosition = 95.seconds,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                expectedSessionEpoch = 1L,
            )

            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Ready)))
            advanceUntilIdle()

            val snapshot = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 1L,
                playingObserved = false,
                latestPosition = 95.seconds,
            )
            assertIs<DomainResult.Success<Unit>>(queue.close(sessionSnapshot = snapshot))
            assertEquals(
                listOf("close"),
                useCase.calls,
                "快照 playingObserved=false 且携带非零 latestPosition 时关闭只能清理会话，不得写入 progress 或 stop",
            )
        }

        // 2. Matching-epoch snapshot with playingObserved=false and 0s latestPosition (no queue events) -> close(session) only.
        run {
            val useCase = GatedPlaybackUseCase()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = NoopTrackSelectionRepository,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                expectedSessionEpoch = 2L,
            )

            val snapshot = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 2L,
                playingObserved = false,
                latestPosition = Duration.ZERO,
            )
            assertIs<DomainResult.Success<Unit>>(queue.close(sessionSnapshot = snapshot))
            assertEquals(
                listOf("close"),
                useCase.calls,
                "快照 playingObserved=false 且携带 0s latestPosition 时关闭只能清理会话，不得写入 progress 或 stop",
            )
        }
    }

    @Test
    fun playingObservedByQueueOrMatchingEpochSnapshotBeforeWorkerConsumesStillHandsOverFinalPosition() = runTest {
        // 1. Queue observed Playing + post-Playing PositionChanged before worker consumed either ->
        //    close() must still record Checkpoint progress and reportStopped at the final position.
        run {
            val useCase = GatedPlaybackUseCase()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = NoopTrackSelectionRepository,
                initialPosition = 10.seconds,
            )
            val queue = PlayerPlaybackEventQueue(bridge = bridge, scope = this)

            assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
            assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(64.seconds))))
            // Close immediately without advanceUntilIdle() so worker has not consumed Playing or PositionChanged.
            assertIs<DomainResult.Success<Unit>>(queue.close())
            assertEquals(
                listOf("progress:64s:Checkpoint:paused=false", "stopped:64s"),
                useCase.calls,
                "队列已观察到 Playing 且 worker 尚未消费时，关闭必须保留最终位置交接",
            )
        }

        // 2. Matching-epoch snapshot observed Playing + latestPosition while queue never consumed Playing ->
        //    close(snapshot) must still record Checkpoint progress and reportStopped at snapshot.latestPosition.
        run {
            val useCase = GatedPlaybackUseCase()
            val bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = session,
                ref = ref,
                trackSelectionRepository = NoopTrackSelectionRepository,
                initialPosition = 10.seconds,
            )
            val queue = PlayerPlaybackEventQueue(
                bridge = bridge,
                scope = this,
                expectedSessionEpoch = 3L,
            )

            val snapshot = me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot(
                sessionEpoch = 3L,
                playingObserved = true,
                latestPosition = 83.seconds,
            )
            assertIs<DomainResult.Success<Unit>>(queue.close(sessionSnapshot = snapshot))
            assertEquals(
                listOf("progress:83s:Checkpoint:paused=false", "stopped:83s"),
                useCase.calls,
                "同代快照已观察到 Playing 但 worker 尚未消费时，关闭必须保留最终位置交接",
            )
        }
    }

    /**
     * Mirrors DefaultPlaybackSessionManager's `shouldReportStop = started || progressed`,
     * `startFailure` preservation, and `reportCompleted` confirmation wait without depending on
     * `:shared:playback:playback-session`.
     */
    private class LocalFirstPlaybackUseCase(
        private val onStart: suspend () -> DomainResult<Unit> = { DomainResult.Success(Unit) },
        private val onAwaitConfirmation: suspend () -> DomainResult<Unit> = { DomainResult.Success(Unit) },
    ) : PlaybackUseCase {
        private var started = false
        private var progressed = false
        private var startFailure: DomainError? = null
        private var active = true
        val progressPositions = mutableListOf<Duration>()
        val enqueuedStops = mutableListOf<Duration>()

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("unused")
        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> = error("unused")

        override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
            val result = onStart()
            if (active) {
                when (result) {
                    is DomainResult.Success -> {
                        started = true
                        startFailure = null
                    }
                    is DomainResult.Failure -> {
                        if (!started) startFailure = result.error
                    }
                }
            }
            return result
        }

        override suspend fun reportProgress(
            session: PlaybackSessionRef,
            position: Duration,
            reason: PlaybackProgressReason,
            isPaused: Boolean,
        ): DomainResult<Unit> {
            if (!active) return DomainResult.Failure(PlaybackError.MissingSession("closed"))
            progressPositions += position
            progressed = true
            return DomainResult.Success(Unit)
        }

        override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
            if (!active) return DomainResult.Success(Unit)
            active = false
            if (!started && !progressed) {
                return startFailure?.let { DomainResult.Failure(it) } ?: DomainResult.Success(Unit)
            }
            enqueuedStops += position
            return onAwaitConfirmation()
        }

        override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
            if (!active) return DomainResult.Success(Unit)
            active = false
            if (!started && !progressed) {
                return startFailure?.let { DomainResult.Failure(it) } ?: DomainResult.Success(Unit)
            }
            enqueuedStops += position
            return DomainResult.Success(Unit)
        }

        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> {
            if (!active) return DomainResult.Success(Unit)
            active = false
            if (started || progressed) {
                enqueuedStops += progressPositions.lastOrNull() ?: Duration.ZERO
            }
            return DomainResult.Success(Unit)
        }
    }

    private class GatedPlaybackUseCase : PlaybackUseCase {
        var startGate: CompletableDeferred<Unit>? = null
        var progressGate: CompletableDeferred<Unit>? = null
        var completedGate: CompletableDeferred<Unit>? = null
        var stopGate: CompletableDeferred<Unit>? = null
        var failCompleted: Boolean = false
        var startFailuresRemaining: Int = 0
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
                if (startFailuresRemaining > 0) {
                    startFailuresRemaining--
                    DomainResult.Failure(PlaybackError.NetworkFailure("start failed"))
                } else {
                    DomainResult.Success(Unit)
                }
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
        var attempts = 0
        var failResult: DomainResult.Failure? = null
        var throwOnSet: Throwable? = null
        var setGate: CompletableDeferred<Unit>? = null
        var onSet: (suspend (MediaRef, UserTrackSelection) -> Unit)? = null
        var getFailResult: DomainResult.Failure? = null
        var throwOnGet: Throwable? = null

        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> {
            throwOnGet?.let { throw it }
            getFailResult?.let { return it }
            return DomainResult.Success(writes.lastOrNull { it.first == ref }?.second)
        }

        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> {
            attempts++
            onSet?.let { hook ->
                hook(ref, selection)
                return DomainResult.Success(Unit)
            }
            setGate?.await()
            throwOnSet?.let { throw it }
            failResult?.let { return it }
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

    private class ThrowingReleaseMediaPlayer(
        private val snapshot: me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot,
        private val releaseException: Throwable,
    ) : me.paxton.yanamix.videoplayer.api.MediaPlayer, me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshotSupport {
        var releaseCalled = false
        override val state: kotlinx.coroutines.flow.StateFlow<PlayerState> =
            kotlinx.coroutines.flow.MutableStateFlow(PlayerState.Playing)
        override val events: Flow<PlayerEvent> = kotlinx.coroutines.flow.emptyFlow()
        override val capabilities: me.paxton.yanamix.videoplayer.api.PlayerCapabilities =
            me.paxton.yanamix.videoplayer.api.PlayerCapabilities()

        override fun currentSessionSnapshot(): me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot = snapshot

        override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?) =
            me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun play() = me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun pause() = me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun stop() = me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun seek(position: PlayerPosition) = me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun selectAudioTrack(trackId: String) = me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun selectSubtitleTrack(trackId: String?) = me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun selectVideoTrack(trackId: String) = me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun selectSource(sourceId: String) = me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun setPlaybackSpeed(speed: me.paxton.yanamix.videoplayer.api.PlaybackSpeed) =
            me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun toggleStatsOverlay() = me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun bindSurface(request: me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest) =
            me.paxton.yanamix.videoplayer.api.PlayerResult.Success(me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle("h"))
        override suspend fun unbindSurface(handle: me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle) =
            me.paxton.yanamix.videoplayer.api.PlayerResult.Success(Unit)
        override suspend fun release(): me.paxton.yanamix.videoplayer.api.PlayerResult<Unit> {
            releaseCalled = true
            throw releaseException
        }
    }
}

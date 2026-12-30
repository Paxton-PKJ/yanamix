package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

/**
 * [DesktopMediampEventBus] 并发与可靠性回归测试：
 *
 * 1. 高频 `PositionChanged` 原地合并，不产生无界积压，且绝不丢弃任何关键事件。
 * 2. 同一播放会话内严格保持位置事件与关键事件的因果顺序。
 * 3. 重放窗口中高频位置更新不会挤出关键事件（如 `FirstFrameRendered`）。
 * 4. 慢收集器与收集器内重入 `emit()` 均不会阻塞发射方或其他收集器。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DesktopMediampEventBusTest {
    @Test
    fun highFrequencyPositionsCoalesceWithoutDroppingCriticalEventsOrUnboundedBacklog() = runTest {
        val bus = DesktopMediampEventBus()
        val firstSeen = CompletableDeferred<Unit>()
        val releaseCollector = CompletableDeferred<Unit>()
        val received = mutableListOf<PlayerEvent>()

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { event ->
                received += event
                if (received.size == 1) {
                    firstSeen.complete(Unit)
                    releaseCollector.await()
                }
            }
        }

        // 第 1 条事件进入收集器并停在 gate 上。
        bus.emit(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing))
        firstSeen.await()

        // 收集器阻塞期间连发 2,000 条高频 PositionChanged 与多条关键事件。
        for (sec in 1..1_000) {
            bus.emit(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds)))
        }
        bus.emit(PlayerEvent.SeekCompleted(PlayerPosition(1_200.seconds)))
        for (sec in 1_201..2_200) {
            bus.emit(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds)))
        }
        bus.emit(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused))
        bus.emit(PlayerEvent.PlaybackCompleted())
        bus.emit(PlayerEvent.ErrorOccurred(PlayerError.PlaybackFailed("boom")))

        // 队列中相邻 PositionChanged 已原地合并，绝不形成 2,000+ 无界积压（2 段合并位置槽 + 4 条关键事件 = 6）。
        assertEquals(
            6,
            bus.maxPendingQueueSizeForTest(),
            "相邻 PositionChanged 应原地合并，队列长度只等于关键事件 + 每段最新位置槽",
        )

        releaseCollector.complete(Unit)
        advanceUntilIdle()
        collector.cancel()

        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing),
                PlayerEvent.PositionChanged(PlayerPosition(1_000.seconds)),
                PlayerEvent.SeekCompleted(PlayerPosition(1_200.seconds)),
                PlayerEvent.PositionChanged(PlayerPosition(2_200.seconds)),
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused),
                PlayerEvent.PlaybackCompleted(),
                PlayerEvent.ErrorOccurred(PlayerError.PlaybackFailed("boom")),
            ),
            received,
        )
    }

    @Test
    fun preservesCausalOrderingAcrossMultipleCriticalTransitionsInSameSession() = runTest {
        val bus = DesktopMediampEventBus()
        val firstSeen = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val received = mutableListOf<PlayerEvent>()

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { event ->
                received += event
                if (received.size == 1) {
                    firstSeen.complete(Unit)
                    gate.await()
                }
            }
        }

        bus.emit(PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading))
        firstSeen.await()
        bus.emit(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
        bus.emit(PlayerEvent.PositionChanged(PlayerPosition(10.seconds)))
        bus.emit(PlayerEvent.PositionChanged(20.seconds.let(::PlayerPosition)))
        bus.emit(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused))
        bus.emit(PlayerEvent.PositionChanged(PlayerPosition(21.seconds)))
        bus.emit(PlayerEvent.PositionChanged(PlayerPosition(30.seconds)))
        bus.emit(PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing))
        bus.emit(PlayerEvent.PositionChanged(PlayerPosition(45.seconds)))
        bus.emit(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped))

        gate.complete(Unit)
        advanceUntilIdle()
        collector.cancel()

        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading),
                PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing),
                PlayerEvent.PositionChanged(PlayerPosition(20.seconds)),
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused),
                PlayerEvent.PositionChanged(PlayerPosition(30.seconds)),
                PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing),
                PlayerEvent.PositionChanged(PlayerPosition(45.seconds)),
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped),
            ),
            received,
        )
    }

    @Test
    fun positionTicksDoNotEvictCriticalEventsFromReplayWindow() = runTest {
        val bus = DesktopMediampEventBus(replayCapacity = 32)
        bus.emit(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
        bus.emit(PlayerEvent.FirstFrameRendered())
        for (sec in 1..1_000) {
            bus.emit(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds)))
        }

        assertEquals(3, bus.replaySizeForTest(), "重放窗口内连续 PositionChanged 应只占 1 槽")

        val lateReceived = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { lateReceived += it }
        }
        advanceUntilIdle()
        collector.cancel()

        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing),
                PlayerEvent.FirstFrameRendered(),
                PlayerEvent.PositionChanged(PlayerPosition(1_000.seconds)),
            ),
            lateReceived,
        )
    }

    @Test
    fun slowCollectorDoesNotBlockFastCollectorOrReentrantEmit() = runTest {
        val bus = DesktopMediampEventBus()
        val slowGate = CompletableDeferred<Unit>()
        val slowFirst = CompletableDeferred<Unit>()
        val slowReceived = mutableListOf<PlayerEvent>()
        val fastReceived = mutableListOf<PlayerEvent>()
        var reentrantEmitted = false

        val slowCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { event ->
                slowReceived += event
                if (slowReceived.size == 1) {
                    slowFirst.complete(Unit)
                    slowGate.await()
                }
            }
        }
        val fastCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { event ->
                fastReceived += event
                if (event is PlayerEvent.StateChanged && event.to == PlayerState.Ready && !reentrantEmitted) {
                    reentrantEmitted = true
                    bus.emit(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing))
                }
            }
        }

        bus.emit(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Ready))
        slowFirst.await()
        advanceUntilIdle()

        assertTrue(reentrantEmitted)
        assertEquals(2, fastReceived.size)
        assertIs<PlayerEvent.StateChanged>(fastReceived[1])
        assertEquals(PlayerState.Playing, (fastReceived[1] as PlayerEvent.StateChanged).to)
        assertEquals(1, slowReceived.size)

        slowGate.complete(Unit)
        advanceUntilIdle()
        slowCollector.cancel()
        fastCollector.cancel()

        assertEquals(fastReceived, slowReceived)
    }

    @Test
    fun alternatingPositionAndBufferingCoalesceWithinEachCausalIntervalAndProtectReplay() = runTest {
        val bus = DesktopMediampEventBus(replayCapacity = 32)
        val firstSeen = CompletableDeferred<Unit>()
        val releaseCollector = CompletableDeferred<Unit>()
        val received = mutableListOf<PlayerEvent>()

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { event ->
                received += event
                if (received.size == 1) {
                    firstSeen.complete(Unit)
                    releaseCollector.await()
                }
            }
        }

        bus.emit(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing))
        firstSeen.await()
        bus.emit(PlayerEvent.FirstFrameRendered())

        // 第一因果区间：PositionChanged 与 BufferingChanged 交替 500 轮（共 1,000 条高频事件）。
        for (sec in 1..500) {
            bus.emit(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds)))
            bus.emit(
                PlayerEvent.BufferingChanged(
                    PlayerBufferingState(isBuffering = sec % 2 == 0, downloadRateBytesPerSec = sec * 1024L),
                ),
            )
        }
        val userTracks = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "2", subtitleTrackId = "5"),
            origin = TrackChangeOrigin.User,
        )
        bus.emit(PlayerEvent.SeekCompleted(PlayerPosition(600.seconds)))
        bus.emit(userTracks)

        // 第二因果区间：再次交替 500 轮 PositionChanged 与 BufferingChanged，再暂停、自然完成。
        for (sec in 601..1_100) {
            bus.emit(PlayerEvent.PositionChanged(PlayerPosition(sec.seconds)))
            bus.emit(
                PlayerEvent.BufferingChanged(
                    PlayerBufferingState(isBuffering = false, downloadRateBytesPerSec = sec * 1024L),
                ),
            )
        }
        bus.emit(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused))
        bus.emit(PlayerEvent.PlaybackCompleted())

        // 订阅队列：FirstFrameRendered(1) + 区间1(Pos+Buf=2) + Seek(1) + Tracks(1) + 区间2(Pos+Buf=2) + Paused(1) + Completed(1) = 9。
        assertEquals(
            9,
            bus.maxPendingQueueSizeForTest(),
            "交替 PositionChanged 与 BufferingChanged 应在同一因果区间内合并，不得随轮次线性增长",
        )
        // 重放窗口同样按因果区间合并，不得因交替高频事件挤出 FirstFrameRendered（1 + 9 = 10 <= 32）。
        assertEquals(
            10,
            bus.replaySizeForTest(),
            "重放窗口内交替高频事件应合并，FirstFrameRendered 不得被挤出",
        )

        releaseCollector.complete(Unit)
        advanceUntilIdle()
        collector.cancel()

        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing),
                PlayerEvent.FirstFrameRendered(),
                PlayerEvent.PositionChanged(PlayerPosition(500.seconds)),
                PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = true, downloadRateBytesPerSec = 500 * 1024L)),
                PlayerEvent.SeekCompleted(PlayerPosition(600.seconds)),
                userTracks,
                PlayerEvent.PositionChanged(PlayerPosition(1_100.seconds)),
                PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = false, downloadRateBytesPerSec = 1_100 * 1024L)),
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused),
                PlayerEvent.PlaybackCompleted(),
            ),
            received,
        )
    }

    @Test
    fun beginSessionClearsPriorSessionReplayWhilePreservingSurfaceChanged() = runTest {
        val bus = DesktopMediampEventBus(replayCapacity = 32)
        val surface = PlayerSurfaceHandle("surface-1")

        bus.emit(PlayerEvent.SurfaceChanged(surface))
        bus.emit(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
        bus.emit(PlayerEvent.FirstFrameRendered())
        bus.emit(PlayerEvent.PositionChanged(PlayerPosition(45.seconds)))
        bus.emit(PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = false)))
        assertEquals(5, bus.replaySizeForTest())

        // 换集开启新会话：旧集的 FirstFrameRendered / Position / Buffering 不得留在 replay 中，
        // 但播放器生命周期级的 SurfaceChanged 必须保留，供晚挂 UI 触发首次起播。
        bus.beginSession()
        assertEquals(1, bus.replaySizeForTest())

        val lateReceived = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { lateReceived += it }
        }
        advanceUntilIdle()
        collector.cancel()

        assertEquals(listOf<PlayerEvent>(PlayerEvent.SurfaceChanged(surface)), lateReceived)
    }

    @Test
    fun beginSessionClearsPausedExistingSubscriberBacklogSoOldEventsDoNotLeakIntoNextEpisode() = runTest {
        val bus = DesktopMediampEventBus(replayCapacity = 32)
        val surface = PlayerSurfaceHandle("surface-1")
        val firstSeen = CompletableDeferred<Unit>()
        val resumeConsumer = CompletableDeferred<Unit>()
        val received = mutableListOf<PlayerEvent>()

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { event ->
                received += event
                if (received.size == 1) {
                    firstSeen.complete(Unit)
                    resumeConsumer.await()
                }
            }
        }

        // 消费者停在 SurfaceChanged 上暂停消费。
        bus.emit(PlayerEvent.SurfaceChanged(surface))
        firstSeen.await()

        // 消费者暂停期间积压上一集的 Loading / Playing / 位置 / seek / 用户选轨 / 终态。
        val ep1Tracks = PlayerEvent.TracksChanged(
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "2", subtitleTrackId = "5"),
            origin = TrackChangeOrigin.User,
        )
        bus.emit(PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading))
        bus.emit(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
        bus.emit(PlayerEvent.PositionChanged(PlayerPosition(42.seconds)))
        bus.emit(PlayerEvent.SeekCompleted(PlayerPosition(60.seconds)))
        bus.emit(ep1Tracks)
        bus.emit(PlayerEvent.PositionChanged(PlayerPosition(88.seconds)))
        bus.emit(PlayerEvent.PlaybackCompleted())

        // 切集前读取/封存旧会话快照：即使消费者一直暂停，旧集终态与最终位置也必须完整可读。
        val outgoing = bus.beginSession()
        assertEquals(1L, outgoing.sessionEpoch)
        assertTrue(outgoing.playingObserved)
        assertEquals(88.seconds, outgoing.latestPosition)
        assertEquals(ep1Tracks, outgoing.latestUserTrackSelection)
        assertEquals(PlayerEvent.PlaybackCompleted(), outgoing.terminalEvent)

        // 新会话发出事件。
        bus.emit(PlayerEvent.StateChanged(PlayerState.Stopped, PlayerState.Loading))
        bus.emit(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
        bus.emit(PlayerEvent.PositionChanged(PlayerPosition(5.seconds)))

        // 恢复消费：只应收到新集事件，不得收到旧集积压的 Loading/Playing/位置/seek/PlaybackCompleted。
        resumeConsumer.complete(Unit)
        advanceUntilIdle()
        collector.cancel()

        assertEquals(
            listOf(
                PlayerEvent.SurfaceChanged(surface),
                PlayerEvent.StateChanged(PlayerState.Stopped, PlayerState.Loading),
                PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing),
                PlayerEvent.PositionChanged(PlayerPosition(5.seconds)),
            ),
            received,
            "beginSession() 后已有暂停订阅者恢复消费时不得交付旧会话积压事件",
        )
    }

    @Test
    fun sustainedInterleavedPositionAndIndependentSeekPausePreservesAllCriticalEventsAndObservesOverload() = runTest {
        val overloadReports = mutableListOf<Int>()
        val bus = DesktopMediampEventBus(
            replayCapacity = 16,
            overloadWatermark = 24,
            onOverload = { overloadReports += it },
        )
        val surface = PlayerSurfaceHandle("surface-1")
        val firstSeen = CompletableDeferred<Unit>()
        val resumeConsumer = CompletableDeferred<Unit>()
        val received = mutableListOf<PlayerEvent>()

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { event ->
                received += event
                if (received.size == 1) {
                    firstSeen.complete(Unit)
                    resumeConsumer.await()
                }
            }
        }

        bus.emit(PlayerEvent.SurfaceChanged(surface))
        firstSeen.await()
        bus.emit(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
        bus.emit(PlayerEvent.FirstFrameRendered())

        // 消费者暂停期间交替产生位置更新与 20 轮独立 seek / 暂停检查点。
        for (round in 1..20) {
            bus.emit(PlayerEvent.PositionChanged(PlayerPosition((round * 10 + 1).seconds)))
            bus.emit(PlayerEvent.PositionChanged(PlayerPosition((round * 10 + 2).seconds)))
            bus.emit(PlayerEvent.SeekCompleted(PlayerPosition((round * 10 + 5).seconds)))
            bus.emit(PlayerEvent.PositionChanged(PlayerPosition((round * 10 + 6).seconds)))
            bus.emit(PlayerEvent.PauseCheckpoint(PlayerPosition((round * 10 + 7).seconds)))
        }

        // 1. 新订阅者状态回放严格受 replayCapacity 约束，且保全 SurfaceChanged 与 FirstFrameRendered 锚点。
        assertEquals(16, bus.replaySizeForTest())
        val lateReplay = mutableListOf<PlayerEvent>()
        val lateCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { lateReplay += it }
        }
        advanceUntilIdle()
        lateCollector.cancel()
        assertTrue(lateReplay.contains(PlayerEvent.SurfaceChanged(surface)), "replay 满容不得淘汰 SurfaceChanged 锚点")
        assertTrue(lateReplay.contains(PlayerEvent.FirstFrameRendered()), "replay 满容不得淘汰 FirstFrameRendered 锚点")

        // 2. 已有暂停订阅者触发可观测过载诊断，但绝不丢弃任何独立 SeekCompleted / PauseCheckpoint。
        assertTrue(bus.overloadCountForTest() >= 1, "独立关键事件积压超过水位时应记录可观测过载")
        assertTrue(overloadReports.isNotEmpty())

        resumeConsumer.complete(Unit)
        advanceUntilIdle()
        collector.cancel()

        val seeks = received.filterIsInstance<PlayerEvent.SeekCompleted>().map { it.position.position }
        val pauses = received.filterIsInstance<PlayerEvent.PauseCheckpoint>().map { it.position.position }
        assertEquals((1..20).map { (it * 10 + 5).seconds }, seeks, "所有独立 SeekCompleted 必须按序无损送达")
        assertEquals((1..20).map { (it * 10 + 7).seconds }, pauses, "所有独立 PauseCheckpoint 必须按序无损送达")
    }

    @Test
    fun unconfinedSynchronousUnsubscribeDuringEmitDoesNotThrowOrDropEventsForOtherSubscribers() = runTest {
        val bus = DesktopMediampEventBus()
        bus.beginSession()

        val otherReceived = mutableListOf<PlayerEvent>()
        val thirdReceived = mutableListOf<PlayerEvent>()

        val firstDeferred = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            bus.events.first()
        }
        val otherCollector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { otherReceived.add(it) }
        }
        val thirdCollector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { thirdReceived.add(it) }
        }

        val event1 = PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)
        val event2 = PlayerEvent.PositionChanged(PlayerPosition(12.seconds))
        bus.emit(event1)
        bus.emit(event2)

        assertEquals(event1, firstDeferred.await(), "first() 应收到首条事件并正常完成")
        assertEquals(
            listOf(event1, event2),
            otherReceived,
            "同步退订不得抛 ConcurrentModificationException，其余订阅者必须按序恰好收到一次",
        )
        assertEquals(
            listOf(event1, event2),
            thirdReceived,
            "所有剩余订阅者都必须按序恰好收到一次",
        )

        otherCollector.cancel()
        thirdCollector.cancel()
    }

    @Test
    fun unconfinedReentrantEmitAndSelfUnsubscribePreservesExactOnceCausalOrderForRemainingSubscribers() = runTest {
        val bus = DesktopMediampEventBus()
        bus.beginSession()

        val event1 = PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)
        val reentrantEvent = PlayerEvent.PositionChanged(PlayerPosition(5.seconds))
        val event3 = PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)

        val remainingReceived = mutableListOf<PlayerEvent>()
        var reentered = false

        val firstReentering = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            bus.events.first { event ->
                if (!reentered) {
                    reentered = true
                    bus.emit(reentrantEvent)
                }
                true
            }
        }
        val remainingCollector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { remainingReceived.add(it) }
        }

        bus.emit(event1)
        bus.emit(event3)

        assertEquals(event1, firstReentering.await())
        assertTrue(reentered)
        assertEquals(
            listOf(event1, reentrantEvent, event3),
            remainingReceived,
            "回调内重入 emit 且自退订时，其他订阅者必须按因果序恰好各收到一次",
        )

        remainingCollector.cancel()
    }

    @Test
    fun unconfinedSynchronousUnsubscribeDuringBeginSessionWakeupDoesNotDropSurfaceForOtherSubscribers() = runTest {
        val bus = DesktopMediampEventBus()
        val surface = PlayerSurfaceHandle("surface-wakeup")
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val otherReceived = mutableListOf<PlayerEvent>()

        // 先让两位订阅者停在各自的首条事件后，通过 beginSession() 触发保留 SurfaceChanged 的重置唤醒。
        val firstCollector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { event ->
                if (event is PlayerEvent.StateChanged && event.to == PlayerState.Loading) {
                    firstGate.await()
                }
            }
        }
        val secondCollector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { event ->
                otherReceived.add(event)
                if (event is PlayerEvent.StateChanged && event.to == PlayerState.Loading) {
                    secondGate.await()
                }
            }
        }

        bus.emit(PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading))
        bus.emit(PlayerEvent.SurfaceChanged(surface))

        // 让第一位订阅者先放行并在收到 SurfaceChanged 时自退订，测试 beginSession 锁外唤醒安全。
        firstCollector.cancel()
        val firstOnce = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            bus.events.first { it is PlayerEvent.SurfaceChanged }
        }
        // 新订阅者已立即从 replay 消费完 SurfaceChanged 并退订；现在在两订阅者都挂起于 awaitSignal 时触发 beginSession 唤醒。
        assertEquals(PlayerEvent.SurfaceChanged(surface), firstOnce.await())

        secondGate.complete(Unit)
        otherReceived.clear()

        val waitingFirst = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            bus.events.first { it is PlayerEvent.StateChanged && it.to == PlayerState.Playing }
        }
        // 挂起一个滞后队列：含 SurfaceChanged，同时挂载另一个等待 beginSession 的 Unconfined 订阅者。
        val pauseGate = CompletableDeferred<Unit>()
        val pausingSub = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { event ->
                if (event is PlayerEvent.PositionChanged) {
                    pauseGate.await()
                }
            }
        }
        bus.emit(PlayerEvent.PositionChanged(PlayerPosition(1.seconds)))
        bus.emit(PlayerEvent.SurfaceChanged(surface))

        // 触发 beginSession()：含 SurfaceChanged 的订阅队列会重置并安排唤醒，绝不在持有锁且遍历 subscribers 时唤醒。
        bus.beginSession()
        val nextPlaying = PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)
        bus.emit(nextPlaying)

        assertEquals(nextPlaying, waitingFirst.await())
        assertTrue(otherReceived.contains(nextPlaying))

        pauseGate.complete(Unit)
        pausingSub.cancel()
        secondCollector.cancel()
    }
}

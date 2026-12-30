package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState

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
        bus.emit(PlayerEvent.PlaybackCompleted)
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
                PlayerEvent.PlaybackCompleted,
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
        bus.emit(PlayerEvent.FirstFrameRendered)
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
                PlayerEvent.FirstFrameRendered,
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
}

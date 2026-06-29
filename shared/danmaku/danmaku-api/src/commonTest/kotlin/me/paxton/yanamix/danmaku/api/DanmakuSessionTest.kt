@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package me.paxton.yanamix.danmaku.api

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DanmakuSessionTest {

    private class TestSession : DanmakuSession {
        private val _state = MutableStateFlow(DanmakuSessionState.Idle)
        override val state: StateFlow<DanmakuSessionState> get() = _state

        private val _events = MutableSharedFlow<DanmakuSessionEvent>(extraBufferCapacity = 64)
        override val events: Flow<DanmakuSessionEvent> get() = _events

        val repopulateCalls = mutableListOf<Pair<List<Danmaku>, Long>>()

        override fun requestRepopulate(danmakuList: List<Danmaku>, currentPositionMs: Long) {
            repopulateCalls += danmakuList to currentPositionMs
            _events.tryEmit(DanmakuSessionEvent.Repopulated(currentPositionMs))
        }

        fun emitEvent(event: DanmakuSessionEvent) {
            _events.tryEmit(event)
        }

        fun setState(newState: DanmakuSessionState) {
            _state.value = newState
        }
    }

    @Test
    fun repopulate_emitsEvent() = runTest {
        val session = TestSession()
        val events = mutableListOf<DanmakuSessionEvent>()

        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            session.events.toList(events)
        }

        val danmakuList = listOf(
            Danmaku(
                id = "d1",
                providerId = "test",
                playTimeMs = 1000,
                color = 0xFFFFFF,
                text = "test",
                location = DanmakuLocation.ROLLING,
            ),
        )
        session.requestRepopulate(danmakuList, currentPositionMs = 5000)

        assertEquals(1, events.size)
        val event = events[0] as DanmakuSessionEvent.Repopulated
        assertEquals(5000, event.positionMs)

        job.cancel()
    }

    @Test
    fun repopulate_recordsCallParams() = runTest {
        val session = TestSession()

        val d1 = Danmaku("d1", "p1", 1000, 0xFF0000, "hello", DanmakuLocation.TOP)
        val d2 = Danmaku("d2", "p1", 2000, 0x00FF00, "world", DanmakuLocation.BOTTOM)

        session.requestRepopulate(listOf(d1, d2), 3000)

        assertEquals(1, session.repopulateCalls.size)
        val (list, pos) = session.repopulateCalls[0]
        assertEquals(2, list.size)
        assertEquals(3000L, pos)
    }

    @Test
    fun state_initiallyIdle() = runTest {
        val session = TestSession()
        assertEquals(DanmakuSessionState.Idle, session.state.value)
    }

    @Test
    fun state_canBeUpdated() = runTest {
        val session = TestSession()
        session.setState(DanmakuSessionState.Active)
        assertEquals(DanmakuSessionState.Active, session.state.value)
    }

    @Test
    fun pauseResume_emitsEvents() = runTest {
        val session = TestSession()
        val events = mutableListOf<DanmakuSessionEvent>()

        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            session.events.toList(events)
        }

        session.emitEvent(DanmakuSessionEvent.Paused)
        session.emitEvent(DanmakuSessionEvent.Resumed)

        assertEquals(2, events.size)
        assertEquals(DanmakuSessionEvent.Paused, events[0])
        assertEquals(DanmakuSessionEvent.Resumed, events[1])

        job.cancel()
    }
}

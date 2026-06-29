package me.paxton.yanamix.danmaku.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuSession
import me.paxton.yanamix.danmaku.api.DanmakuSessionEvent
import me.paxton.yanamix.danmaku.api.DanmakuSessionState

class FakeDanmakuSession : DanmakuSession {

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

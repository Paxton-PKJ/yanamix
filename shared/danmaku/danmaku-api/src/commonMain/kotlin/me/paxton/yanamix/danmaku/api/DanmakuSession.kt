package me.paxton.yanamix.danmaku.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface DanmakuSession {
    val state: StateFlow<DanmakuSessionState>
    val events: Flow<DanmakuSessionEvent>
    fun requestRepopulate(danmakuList: List<Danmaku>, currentPositionMs: Long)
}

enum class DanmakuSessionState {
    Idle,
    Loading,
    Active,
    Paused,
}

sealed interface DanmakuSessionEvent {
    data class Repopulated(val positionMs: Long) : DanmakuSessionEvent
    data object Paused : DanmakuSessionEvent
    data object Resumed : DanmakuSessionEvent
}

package me.paxton.yanamix.videoplayer.backend.mpv

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import me.paxton.yanamix.videoplayer.api.PlayerEvent

internal class MpvEventAdapter(
    engine: MpvEngine,
    eventDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val events: Flow<PlayerEvent> = engine.events.mapNotNull { event ->
        when (event) {
            is MpvEngineEvent.Player -> event.event
        }
    }.flowOn(eventDispatcher)
}

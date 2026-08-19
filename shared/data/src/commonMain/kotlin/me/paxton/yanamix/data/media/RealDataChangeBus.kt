package me.paxton.yanamix.data.media

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.channels.BufferOverflow
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent

/**
 * In-memory [DataChangeBus] backed by a single hot [MutableSharedFlow].
 *
 * `replay = 0` (off-screen pages re-read on next visible, never need past events) with a bounded
 * buffer and DROP_OLDEST overflow so [emit] never suspends and never fails the write path that
 * calls it. The buffer only matters when many mutations land between a subscriber's collections;
 * dropping the oldest queued event is safe because each event is a "re-read" hint, not a value the
 * subscriber must accumulate — a later event for the same ref subsumes an earlier dropped one.
 *
 * A single app-scoped instance is shared by every writer and reader (see DataModule); there is no
 * per-server keying because every [DataChangeEvent] carries its [DataChangeEvent.serverId].
 */
class RealDataChangeBus : DataChangeBus {
    private val _events = MutableSharedFlow<DataChangeEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override val events: SharedFlow<DataChangeEvent> = _events.asSharedFlow()

    override fun emit(event: DataChangeEvent) {
        _events.tryEmit(event)
    }
}

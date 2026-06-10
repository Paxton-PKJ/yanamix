package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerEvent

class MpvEventAdapterTest {
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun engineEventsAreBridgedThroughInjectedDispatcher() = runTest {
        val upstream = MutableSharedFlow<MpvEngineEvent>()
        val adapter = MpvEventAdapter(
            engine = EventOnlyEngine(upstream),
            eventDispatcher = StandardTestDispatcher(testScheduler),
        )

        val event = async { adapter.events.first() }
        advanceUntilIdle()
        upstream.emit(MpvEngineEvent.Player(PlayerEvent.PlaybackCompleted))
        advanceUntilIdle()

        assertEquals(PlayerEvent.PlaybackCompleted, event.await())
    }

    private class EventOnlyEngine(
        override val events: Flow<MpvEngineEvent>,
    ) : MpvEngine by noOpMpvEngine()
}

private fun noOpMpvEngine(): MpvEngine = object : MpvEngine {
    override val events: Flow<MpvEngineEvent> = MutableSharedFlow()
    override suspend fun initialize(): MpvEngineResult<Unit> = success()
    override suspend fun load(media: me.paxton.yanamix.videoplayer.api.PlayerMedia): MpvEngineResult<Unit> = success()
    override suspend fun play(): MpvEngineResult<Unit> = success()
    override suspend fun pause(): MpvEngineResult<Unit> = success()
    override suspend fun stop(): MpvEngineResult<Unit> = success()
    override suspend fun seek(position: me.paxton.yanamix.videoplayer.api.PlayerPosition): MpvEngineResult<Unit> = success()
    override suspend fun selectAudioTrack(trackId: String): MpvEngineResult<Unit> = success()
    override suspend fun selectSubtitleTrack(trackId: String?): MpvEngineResult<Unit> = success()
    override suspend fun selectVideoTrack(trackId: String): MpvEngineResult<Unit> = success()
    override suspend fun selectSource(sourceId: String): MpvEngineResult<Unit> = success()
    override suspend fun setPlaybackSpeed(speed: me.paxton.yanamix.videoplayer.api.PlaybackSpeed): MpvEngineResult<Unit> =
        success()
    override suspend fun bindSurface(request: me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest): MpvEngineResult<me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle> =
        MpvEngineResult.Success(me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle("noop"))
    override suspend fun unbindSurface(handle: me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle): MpvEngineResult<Unit> =
        success()
    override suspend fun release(): MpvEngineResult<Unit> = success()

    private fun success(): MpvEngineResult.Success<Unit> = MpvEngineResult.Success(Unit)
}

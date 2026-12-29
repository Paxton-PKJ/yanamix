package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

class MpvEventAdapterTest {
    /** 引擎事件的解释在注入的 dispatcher 上执行（不在 native 回调线程），经播放器唯一收集点发出。 */
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun engineEventsAreBridgedThroughInjectedDispatcher() = runTest {
        val upstream = MutableSharedFlow<MpvEngineEvent>()
        val player = MpvMediaPlayer(
            engine = EventOnlyEngine(upstream),
            capabilities = mpvPlayerCapabilities(windowsMpvRuntimeProfile()),
            eventDispatcher = StandardTestDispatcher(testScheduler),
        )

        val event = async { player.events.first() }
        advanceUntilIdle()
        upstream.emit(MpvEngineEvent.Player(PlayerEvent.PlaybackCompleted))
        advanceUntilIdle()

        assertEquals(PlayerEvent.PlaybackCompleted, event.await())
        assertEquals(PlayerState.Completed, player.state.value)
    }

    @Test
    fun rawMpvEventsMapToPlayerEventsWithoutInferringPlayPauseFromBuffering() {
        val adapter = MpvEventAdapter()
        val tracks = PlayerTracks()
        val selected = SelectedTrackState(sourceId = "direct")
        val seekPosition = PlayerPosition(42.seconds, duration = 600.seconds)
        val completedPosition = PlayerPosition(600.seconds, duration = 600.seconds)

        // 按播放器的用法逐条映射：每条的输入状态是前一条映射后发布的状态。
        var state = PlayerState.Idle
        val mapped = listOf(
            MpvEngineEvent.State(PlayerState.Playing),
            MpvEngineEvent.Position(PlayerPosition(10.seconds, duration = 600.seconds)),
            MpvEngineEvent.State(PlayerState.Paused),
            MpvEngineEvent.Buffering(PlayerBufferingState(isBuffering = true, cachedRanges = listOf(CachedRange(Duration.ZERO, 30.seconds)))),
            MpvEngineEvent.Tracks(tracks, selected),
            MpvEngineEvent.SeekCompleted(seekPosition),
            MpvEngineEvent.EndFile(MpvEndFileReason.Completed, completedPosition),
        ).flatMap { engineEvent ->
            adapter.map(engineEvent, state).onEach { event ->
                if (event is PlayerEvent.StateChanged) state = event.to
            }
        }

        assertEquals(PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Playing), mapped[0])
        assertIs<PlayerEvent.PositionChanged>(mapped[1])
        assertEquals(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused), mapped[2])
        assertEquals(PlayerEvent.BufferingChanged(PlayerBufferingState(true, listOf(CachedRange(Duration.ZERO, 30.seconds)))), mapped[3])
        assertEquals(PlayerEvent.TracksChanged(tracks, selected), mapped[4])
        assertEquals(PlayerEvent.PositionChanged(seekPosition), mapped[5])
        assertEquals(PlayerEvent.SeekCompleted(seekPosition), mapped[6])
        assertEquals(PlayerEvent.PositionChanged(completedPosition), mapped[7])
        assertEquals(PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Completed), mapped[8])
        assertEquals(PlayerEvent.PlaybackCompleted, mapped[9])
        assertTrue(mapped.none { it == PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Buffering) })
    }

    @Test
    fun rawMpvErrorMapsToPlayerErrorAndErrorState() {
        val mapped = MpvEventAdapter().map(
            MpvEngineEvent.Error(
                MpvEngineFailure(
                    operation = MpvEngineOperation.Load,
                    message = "mpv failed to load media",
                    cause = "file not found",
                ),
            ),
            currentState = PlayerState.Playing,
        )

        assertEquals(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Error), mapped[0])
        val error = assertIs<PlayerEvent.ErrorOccurred>(mapped[1]).error
        assertIs<PlayerError.MediaLoadFailed>(error)
        assertEquals("file not found", error.cause)
    }

    /** 动作级引擎错误（file-loaded 时的外挂字幕 / 待执行 seek / 初始选轨）只发 ActionFailed，不切状态。 */
    @Test
    fun actionLevelEngineErrorsMapToActionFailedWithoutStateChange() {
        val actionOperations = listOf(
            MpvEngineOperation.Seek,
            MpvEngineOperation.SelectAudioTrack,
            MpvEngineOperation.SelectSubtitleTrack,
            MpvEngineOperation.SelectVideoTrack,
            MpvEngineOperation.SetPlaybackSpeed,
            MpvEngineOperation.ToggleStatsOverlay,
        )
        actionOperations.forEach { operation ->
            val mapped = MpvEventAdapter().map(
                MpvEngineEvent.Error(MpvEngineFailure(operation, "rejected")),
                currentState = PlayerState.Playing,
            )
            assertIs<PlayerEvent.ActionFailed>(mapped.single(), "$operation 应为动作级失败")
        }
        MpvEngineOperation.entries.filterNot { it in actionOperations }.forEach { operation ->
            val mapped = MpvEventAdapter().map(
                MpvEngineEvent.Error(MpvEngineFailure(operation, "fatal")),
                currentState = PlayerState.Playing,
            )
            assertEquals(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Error), mapped.first(), "$operation 仍为致命失败")
            assertIs<PlayerEvent.ErrorOccurred>(mapped.last())
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun mediaPlayerStateFollowsRawEngineStateEventsWhenCollected() = runTest {
        val upstream = MutableSharedFlow<MpvEngineEvent>(replay = 1)
        val player = MpvMediaPlayer(
            engine = EventOnlyEngine(upstream),
            capabilities = mpvPlayerCapabilities(windowsMpvRuntimeProfile()),
        )

        upstream.emit(MpvEngineEvent.State(PlayerState.Buffering))
        val event = player.events.first()
        advanceUntilIdle()

        assertEquals(PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Buffering), event)
        assertEquals(PlayerState.Buffering, player.state.value)
    }

    private class EventOnlyEngine(
        override val events: Flow<MpvEngineEvent>,
    ) : MpvEngine by noOpMpvEngine()
}

private fun noOpMpvEngine(): MpvEngine = object : MpvEngine {
    override val events: Flow<MpvEngineEvent> = MutableSharedFlow()
    override suspend fun initialize(): MpvEngineResult<Unit> = success()
    override suspend fun load(request: MpvLoadRequest): MpvEngineResult<Unit> = success()
    override suspend fun play(): MpvEngineResult<Unit> = success()
    override suspend fun pause(): MpvEngineResult<Unit> = success()
    override suspend fun stop(): MpvEngineResult<Unit> = success()
    override suspend fun seek(request: MpvSeekRequest): MpvEngineResult<Unit> = success()
    override suspend fun selectAudioTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> = success()
    override suspend fun selectSubtitleTrack(selection: MpvSubtitleSelection): MpvEngineResult<Unit> = success()
    override suspend fun selectVideoTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> = success()
    override suspend fun selectSource(selection: MpvSourceSelection): MpvEngineResult<Unit> = success()
    override suspend fun setPlaybackSpeed(speed: me.paxton.yanamix.videoplayer.api.PlaybackSpeed): MpvEngineResult<Unit> =
        success()
    override suspend fun toggleStatsOverlay(): MpvEngineResult<Unit> = success()
    override suspend fun bindSurface(request: me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest): MpvEngineResult<me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle> =
        MpvEngineResult.Success(me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle("noop"))
    override suspend fun unbindSurface(handle: me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle): MpvEngineResult<Unit> =
        success()
    override suspend fun release(): MpvEngineResult<Unit> = success()

    private fun success(): MpvEngineResult.Success<Unit> = MpvEngineResult.Success(Unit)
}

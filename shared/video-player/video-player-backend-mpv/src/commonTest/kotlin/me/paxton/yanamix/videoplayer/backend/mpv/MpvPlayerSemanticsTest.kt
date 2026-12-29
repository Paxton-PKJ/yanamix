package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed

/**
 * 动作失败语义与事件模型（work 2676d3de 第 2、3、8 项）。
 *
 * 动作失败：选轨、外挂字幕、统计层、倍速、seek 及其前置校验失败只返回 [PlayerResult.Failure]，不把公共状态
 * 切到 [PlayerState.Error]，也不发 [PlayerEvent.ErrorOccurred]（后者会让 UI 用错误页替换视频，并让 route
 * 作废自动续播资格）。引擎在 file-loaded 等异步路径上报的同类失败改为 [PlayerEvent.ActionFailed]。
 */
class MpvPlayerSemanticsTest {
    @Test
    fun unavailableAudioTrackFailsLocallyWithoutEnteringError() = runTest {
        val player = player(ScriptedEngine())
        assertIs<PlayerResult.Success<Unit>>(player.load(media()))
        val before = player.state.value

        val result = player.selectAudioTrack("missing")

        assertIs<PlayerError.InvalidState>(assertIs<PlayerResult.Failure>(result).error)
        assertNotEquals(PlayerState.Error, player.state.value, "选轨失败不得把公共状态切到 Error")
        assertEquals(before, player.state.value)
    }

    @Test
    fun engineRejectedTrackSelectionFailsLocallyWithoutEnteringError() = runTest {
        val engine = ScriptedEngine(
            audioResult = MpvEngineResult.Failure(
                MpvEngineFailure(MpvEngineOperation.SelectAudioTrack, "mpv rejected aid"),
            ),
        )
        val player = player(engine)
        assertIs<PlayerResult.Success<Unit>>(player.load(media()))

        val result = player.selectAudioTrack("a-jpn")

        assertIs<PlayerResult.Failure>(result)
        assertNotEquals(PlayerState.Error, player.state.value, "引擎拒绝选轨也是动作级失败")
    }

    @Test
    fun seekBeforeLoadFailsLocallyWithoutEnteringError() = runTest {
        val player = player(ScriptedEngine())

        val result = player.seek(PlayerPosition(5.seconds))

        assertIs<PlayerError.InvalidState>(assertIs<PlayerResult.Failure>(result).error)
        assertEquals(PlayerState.Idle, player.state.value, "seek 前置校验失败不得切 Error")
    }

    @Test
    fun rejectedSpeedChangeFailsLocallyWithoutEnteringError() = runTest {
        val engine = ScriptedEngine(
            speedResult = MpvEngineResult.Failure(
                MpvEngineFailure(MpvEngineOperation.SetPlaybackSpeed, "mpv rejected speed"),
            ),
        )
        val player = player(engine)
        assertIs<PlayerResult.Success<Unit>>(player.load(media()))
        val before = player.state.value

        assertIs<PlayerResult.Failure>(player.setPlaybackSpeed(PlaybackSpeed(1.5f)))

        assertEquals(before, player.state.value)
    }

    /**
     * file-loaded 时外挂字幕注入失败（Android 引擎以 `MpvEngineEvent.Error(SelectSubtitleTrack)` 上报）：视频仍在
     * 播放，公共状态必须保持 Playing，事件改为 ActionFailed。修复前 adapter 一律切 Error 并发 ErrorOccurred。
     */
    @Test
    fun asyncSubtitleFailureFromEngineDoesNotEnterError() = runTest {
        val upstream = MutableSharedFlow<MpvEngineEvent>(replay = 8)
        val player = player(ScriptedEngine(events = upstream))
        assertIs<PlayerResult.Success<Unit>>(player.load(media()))

        upstream.emit(MpvEngineEvent.State(PlayerState.Playing))
        upstream.emit(
            MpvEngineEvent.Error(
                MpvEngineFailure(MpvEngineOperation.SelectSubtitleTrack, "sub-add failed", cause = "404"),
            ),
        )
        upstream.emit(MpvEngineEvent.Position(PlayerPosition(3.seconds)))

        // 收集到位置标记为止：标记在失败事件之后发出，到达即说明失败事件已被处理。
        val observed = mutableListOf<PlayerEvent>()
        player.events.first { event ->
            observed += event
            event == PlayerEvent.PositionChanged(PlayerPosition(3.seconds))
        }

        assertEquals(PlayerState.Playing, player.state.value, "字幕注入失败不得把播放中的状态切到 Error")
        assertFalse(observed.any { it is PlayerEvent.ErrorOccurred }, "动作级失败不得发 ErrorOccurred")
        assertFalse(observed.any { it is PlayerEvent.StateChanged && it.to == PlayerState.Error })
    }

    /** 加载类引擎错误仍是致命失败：保持 Error + ErrorOccurred（契约不变的反向守护）。 */
    @Test
    fun asyncLoadFailureFromEngineStillEntersError() = runTest {
        val upstream = MutableSharedFlow<MpvEngineEvent>(replay = 8)
        val player = player(ScriptedEngine(events = upstream))
        assertIs<PlayerResult.Success<Unit>>(player.load(media()))

        upstream.emit(
            MpvEngineEvent.Error(MpvEngineFailure(MpvEngineOperation.Load, "load failed", cause = "eof")),
        )

        player.events.first { it is PlayerEvent.ErrorOccurred }
        assertEquals(PlayerState.Error, player.state.value)
    }

    /**
     * 晚订阅者不得改写状态：replay 里的旧 StateChanged 只是历史通知。修复前每个收集者各自 `onEach` 一遍
     * `applyObservedEvent`，后挂的收集者会把 replay 中的 Loading/Ready 重新写回 `_state`。
     */
    @Test
    fun lateSubscriberReplayDoesNotRewindState() = runTest {
        val player = player(ScriptedEngine())
        assertIs<PlayerResult.Success<Unit>>(player.load(media()))
        assertIs<PlayerResult.Success<Unit>>(player.play())
        assertEquals(PlayerState.Playing, player.state.value, "precondition")

        // 晚订阅者只取 replay 最前面的两条历史（load 的 Idle→Loading、Loading→Ready），然后停止。
        player.events.take(2).toList()

        assertEquals(PlayerState.Playing, player.state.value, "replay 不得把状态倒回 Ready/Loading")
    }

    /**
     * 多个收集者时引擎事件只映射一次：订阅上游的次数与收集者数量无关。修复前 `events` 是冷流，生产中
     * 3 个收集者（route 桥、VideoPlayerUi、弹幕）各自订阅一次引擎流、各写一次 `_state`。
     */
    @Test
    fun engineEventsAreMappedOnceRegardlessOfCollectorCount() = runTest {
        val upstream = CountingEngineEvents()
        val player = player(ScriptedEngine(events = upstream.flow))
        val marker = PlayerEvent.PositionChanged(PlayerPosition(9.seconds))
        upstream.publish(MpvEngineEvent.Position(PlayerPosition(9.seconds)))

        // 三个收集者都收到上游标记事件后，已存在的订阅就是最终数量（旧实现里每个收集者的收到都意味着它自己的
        // 一次上游订阅；上游 replay=1，晚订阅也拿得到标记）。
        val received = List(3) { CompletableDeferred<Unit>() }
        received.forEach { signal ->
            backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                player.events.collect { if (it == marker) signal.complete(Unit) }
            }
        }
        received.forEach { it.await() }

        assertEquals(1, upstream.subscriptions, "引擎事件流只能被订阅一次，与收集者个数无关")
    }

    /**
     * 命令串行化：load 挂起期间到达的 seek 必须等 load 结束后执行。修复前 load 先清空 currentLoadRequest、
     * 挂起后才赋值，窗口内的 seek 直接以「media 未加载」失败（且旧语义还会切 Error）。
     */
    @Test
    fun seekIssuedWhileLoadIsSuspendedWaitsForLoadInsteadOfFailing() = runTest {
        val gate = CompletableDeferred<Unit>()
        val engine = ScriptedEngine(loadGate = gate)
        val player = player(engine)

        val load = async { player.load(media()) }
        testScheduler.advanceUntilIdle()
        assertTrue(engine.loadEntered, "precondition: load 已进入引擎并挂起")
        val seek = async { player.seek(PlayerPosition(7.seconds)) }
        testScheduler.advanceUntilIdle()
        gate.complete(Unit)

        assertIs<PlayerResult.Success<Unit>>(load.await())
        assertIs<PlayerResult.Success<Unit>>(seek.await(), "load 期间的 seek 应排在 load 之后成功执行")
        assertEquals(listOf(7.seconds), engine.seeks.map { it.position.position })
    }

    @Test
    fun capabilitiesDoNotClaimPauseCheckpointThatIsNeverEmitted() {
        assertFalse(mpvPlayerCapabilities(androidMpvRuntimeProfile()).eventCapabilities.supportsPauseCheckpoint)
        assertFalse(mpvPlayerCapabilities(windowsMpvRuntimeProfile()).eventCapabilities.supportsPauseCheckpoint)
    }

    private fun player(engine: ScriptedEngine): MpvMediaPlayer = MpvMediaPlayer(
        engine = engine,
        capabilities = mpvPlayerCapabilities(androidMpvRuntimeProfile()),
    )

    private fun media(): PlayerMedia = PlayerMedia(
        id = "media-1",
        duration = 600.seconds,
        sources = listOf(
            PlayerMediaSource(
                id = "direct",
                uri = "https://media.example.invalid/movie.mkv",
                tracks = tracks(),
            ),
        ),
        tracks = tracks(),
    )

    private fun tracks(): PlayerTracks = PlayerTracks(
        audio = listOf(
            PlayerAudioTrack(id = "a-eng", codec = "aac", language = "eng"),
            PlayerAudioTrack(id = "a-jpn", codec = "aac", language = "jpn"),
        ),
    )

    /** 记录上游订阅次数的引擎事件源。 */
    private class CountingEngineEvents {
        private val upstream = MutableSharedFlow<MpvEngineEvent>(replay = 1)
        // 旧实现的订阅发生在多个后台线程上，计数用锁保护，避免并发自增丢失把 3 次误计成 1 次。
        private val countLock = Mutex()
        var subscriptions = 0
            private set
        val flow: Flow<MpvEngineEvent> = kotlinx.coroutines.flow.flow {
            countLock.withLock { subscriptions += 1 }
            upstream.collect { emit(it) }
        }

        fun publish(event: MpvEngineEvent) {
            check(upstream.tryEmit(event))
        }
    }

    private class ScriptedEngine(
        override val events: Flow<MpvEngineEvent> = MutableSharedFlow(),
        private val audioResult: MpvEngineResult<Unit> = MpvEngineResult.Success(Unit),
        private val speedResult: MpvEngineResult<Unit> = MpvEngineResult.Success(Unit),
        private val loadGate: CompletableDeferred<Unit>? = null,
    ) : MpvEngine {
        var loadEntered = false
            private set
        val seeks = mutableListOf<MpvSeekRequest>()

        override suspend fun initialize(): MpvEngineResult<Unit> = ok()
        override suspend fun load(request: MpvLoadRequest): MpvEngineResult<Unit> {
            loadEntered = true
            loadGate?.await()
            return ok()
        }
        override suspend fun play(): MpvEngineResult<Unit> = ok()
        override suspend fun pause(): MpvEngineResult<Unit> = ok()
        override suspend fun stop(): MpvEngineResult<Unit> = ok()
        override suspend fun seek(request: MpvSeekRequest): MpvEngineResult<Unit> {
            seeks += request
            return ok()
        }
        override suspend fun selectAudioTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> = audioResult
        override suspend fun selectSubtitleTrack(selection: MpvSubtitleSelection): MpvEngineResult<Unit> = ok()
        override suspend fun selectVideoTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> = ok()
        override suspend fun selectSource(selection: MpvSourceSelection): MpvEngineResult<Unit> = ok()
        override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): MpvEngineResult<Unit> = speedResult
        override suspend fun toggleStatsOverlay(): MpvEngineResult<Unit> = ok()
        override suspend fun bindSurface(request: PlayerSurfaceRequest): MpvEngineResult<PlayerSurfaceHandle> =
            MpvEngineResult.Success(PlayerSurfaceHandle("scripted"))
        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): MpvEngineResult<Unit> = ok()
        override suspend fun release(): MpvEngineResult<Unit> = ok()

        private fun ok(): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
    }
}

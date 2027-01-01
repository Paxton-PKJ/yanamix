package me.paxton.yanamix.videoplayer.backend.mediamp

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogLevels
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import org.junit.Test
import org.openani.mediamp.InternalForInheritanceMediampApi
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.MediampPlayer
import org.openani.mediamp.PlaybackErrorCode
import org.openani.mediamp.PlaybackEvent
import org.openani.mediamp.PlaybackException
import org.openani.mediamp.PlaybackState
import org.openani.mediamp.PlayerState as MediampState
import org.openani.mediamp.features.PlayerFeatures
import org.openani.mediamp.features.buildPlayerFeatures
import org.openani.mediamp.metadata.MediaProperties
import org.openani.mediamp.source.MediaData
import org.openani.mediamp.source.UriMediaData

/**
 * 桌面端 MediaMP 适配器装载并发、取消清理与非可取消释放的确定性验证。
 *
 * 使用可控 [FakeMediampPlayer] 与 [FakeDesktopMpvHandle] 直接驱动真实 [DesktopMediampMediaPlayer]，
 * 在无需 Windows native `libmpv` 的环境下确定性复现慢网 `setMediaData(...)` 挂起、并发命令介入、
 * 代际取代、调用方取消与 `release()` 取消等全部边界，并强制校验 MediaMP v2 的状态机线程约束。
 */
class DesktopMediampLoadCancellationAndReleaseTest {

    @Test(timeout = 30_000)
    fun concurrentPauseStopAndReleaseAcquireCommandMutexWhileSetMediaDataIsSuspended() {
        runBlocking {
        val fake = FakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        try {
            val open1Entered = CompletableDeferred<Unit>()
            val open1Gate = CompletableDeferred<Unit>()
            fake.onSetMediaData = { _, _, _ ->
                open1Entered.complete(Unit)
                open1Gate.await()
            }

            val load1 = launch { player.load(sampleMedia("ep1", "s1"), null) }
            withTimeout(5_000) { open1Entered.await() }
            assertTrue(player.isLoadInProgressForTest(), "load must mark epoch loading while setMediaData is suspended")

            // pause() 必须在不等待 setMediaData 返回的情况下立即拿到 commandMutex。
            assertIs<PlayerResult.Success<Unit>>(withTimeout(2_000) { player.pause() })
            assertEquals(1, fake.pauseCalls.get())
            assertEquals(PlayerState.Paused, player.state.value)

            // stop() 必须立即拿到 commandMutex、作废旧代际并在状态机线程上 stopPlayback()。
            assertIs<PlayerResult.Success<Unit>>(withTimeout(2_000) { player.stop() })
            assertEquals(1, fake.stopCalls.get())
            assertFalse(player.isLoadInProgressForTest(), "stop() must invalidate the active load epoch")
            assertEquals(PlayerState.Stopped, player.state.value)

            // 放行旧 open1：它已被 stop() 取代，只能返回失败，不能覆盖 Stopped。
            open1Gate.complete(Unit)
            load1.join()
            assertEquals(PlayerState.Stopped, player.state.value)

            // 再次发起挂起中的 load，并发调用 release() 必须立即介入并完成释放。
            val open2Entered = CompletableDeferred<Unit>()
            val open2Gate = CompletableDeferred<Unit>()
            fake.onSetMediaData = { _, _, _ ->
                open2Entered.complete(Unit)
                open2Gate.await()
            }
            val load2 = launch { player.load(sampleMedia("ep2", "s2"), null) }
            withTimeout(5_000) { open2Entered.await() }

            assertIs<PlayerResult.Success<Unit>>(withTimeout(2_000) { player.release() })
            assertEquals(PlayerState.Released, player.state.value)
            assertTrue(fake.closeCalls.get() == 1, "release() must close mediamp even while an earlier open is suspended")
            assertTrue(player.backgroundWorkStoppedForTest())

            open2Gate.complete(Unit)
            load2.join()
            assertEquals(PlayerState.Released, player.state.value)
        } finally {
            fake.shutdown()
        }
        }
    }

    @Test(timeout = 30_000)
    fun concurrentReplacementLoadSucceedsAndSupersededOlderLoadsDoNotCorruptNewerEpoch() {
        runBlocking {
        // 覆盖三种旧装载退场方式：正常返回、MediaMP 侧 CancellationException、PlaybackException。
        val staleOutcomes: List<Pair<String, () -> Unit>> = listOf(
            "normal-return" to { Unit },
            "mediamp-abort" to { throw CancellationException("MediaLoadCancellationException") },
            "playback-exception" to { throw PlaybackException(PlaybackErrorCode.IO, "stale io failure") },
        )

        for ((label, finishStale) in staleOutcomes) {
            val fake = FakeMediampPlayer()
            val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
            try {
                val ep1Entered = CompletableDeferred<Unit>()
                val ep1Gate = CompletableDeferred<Unit>()
                val calls = AtomicInteger(0)
                fake.onSetMediaData = { _, _, _ ->
                    if (calls.incrementAndGet() == 1) {
                        ep1Entered.complete(Unit)
                        ep1Gate.await()
                        finishStale()
                    }
                }

                val staleLoad = async { player.load(sampleMedia("ep1-$label", "s1"), null) }
                withTimeout(5_000) { ep1Entered.await() }

                // 替代 load 必须立即获取 commandMutex 并完成，不等待旧的 setMediaData。
                val newerResult = withTimeout(2_000) { player.load(sampleMedia("ep2-$label", "s2"), null) }
                assertIs<PlayerResult.Success<Unit>>(newerResult, "replacement load should succeed ($label)")
                assertFalse(player.isLoadInProgressForTest(), "newer load must clear loading ($label)")
                assertEquals(PlayerState.Ready, player.state.value, "newer load must publish Ready ($label)")

                // 放行旧装载：它必须返回 Failure，且绝不调用 stopPlayback()、不修改新会话、不改状态。
                ep1Gate.complete(Unit)
                val staleResult = withTimeout(5_000) { staleLoad.await() }
                assertIs<PlayerResult.Failure>(staleResult, "superseded load must return Failure ($label)")
                assertIs<PlayerError.MediaLoadFailed>(staleResult.error)
                assertEquals(0, fake.stopCalls.get(), "superseded load must not stop playback for newer epoch ($label)")
                assertFalse(player.isLoadInProgressForTest(), "superseded load must not alter loading flag ($label)")
                assertEquals(PlayerState.Ready, player.state.value, "superseded load must not overwrite newer state ($label)")

                // 验证新会话依然完好（seek 依赖有效 session）。
                assertIs<PlayerResult.Success<Unit>>(
                    player.seek(PlayerPosition(5.seconds)),
                    "newer session must remain intact after superseded load finishes ($label)",
                )
            } finally {
                player.release()
                fake.shutdown()
            }
        }
        }
    }

    @Test(timeout = 30_000)
    fun cancellingLoadClearsLoadingStopsPlaybackOnMachineThreadAndAllowsSubsequentEvents() {
        runBlocking {
        val fake = FakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        val recorder = MediampPlayerEventRecorder(player, this)
        try {
            val openEntered = CompletableDeferred<Unit>()
            val neverCompletes = CompletableDeferred<Unit>()
            fake.onSetMediaData = { _, _, _ ->
                openEntered.complete(Unit)
                neverCompletes.await()
            }

            val loadJob = launch { player.load(sampleMedia("ep1", "s1"), null) }
            withTimeout(5_000) { openEntered.await() }
            assertTrue(player.isLoadInProgressForTest())

            withTimeout(5_000) { loadJob.cancelAndJoin() }
            assertTrue(loadJob.isCancelled, "cancelled load must rethrow CancellationException")
            assertFalse(player.isLoadInProgressForTest(), "cancelled load must clear loading flag")
            assertEquals(1, fake.stopCalls.get(), "cancelled load owning current epoch must call stopPlayback()")
            assertEquals(PlayerState.Stopped, player.state.value)

            // 后续新装载成功后，PositionChanged 与 FirstFrameRendered 必须正常发出。
            fake.onSetMediaData = { _, _, _ -> Unit }
            val phaseStart = recorder.size
            assertIs<PlayerResult.Success<Unit>>(player.load(sampleMedia("ep2", "s2"), null))
            assertFalse(player.isLoadInProgressForTest())

            fake.positionFlow.value = 1_250L
            val events = recorder.awaitRecorded(5_000, "PositionChanged and FirstFrameRendered after recovery") { list ->
                val slice = list.drop(phaseStart)
                slice.any { it is PlayerEvent.PositionChanged && it.position.position == 1_250.milliseconds } &&
                    slice.any { it is PlayerEvent.FirstFrameRendered }
            }
            val slice = events.drop(phaseStart)
            assertTrue(slice.any { it is PlayerEvent.PositionChanged && it.position.position == 1_250.milliseconds })
            assertTrue(slice.any { it is PlayerEvent.FirstFrameRendered })
        } finally {
            recorder.close()
            player.release()
            fake.shutdown()
        }
        }
    }

    @Test(timeout = 30_000)
    fun cancellingSelectSourceReleasesMutexAndCleansUpCurrentEpoch() {
        runBlocking {
        val fake = FakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        try {
            val multiSource = PlayerMedia(
                id = "multi",
                title = "multi",
                sources = listOf(
                    PlayerMediaSource(id = "hd", uri = "https://example.test/hd.mp4"),
                    PlayerMediaSource(id = "sd", uri = "https://example.test/sd.mp4"),
                ),
            )
            assertIs<PlayerResult.Success<Unit>>(player.load(multiSource, null))

            val switchEntered = CompletableDeferred<Unit>()
            val neverCompletes = CompletableDeferred<Unit>()
            fake.onSetMediaData = { _, _, _ ->
                switchEntered.complete(Unit)
                neverCompletes.await()
            }

            val switchJob = launch { player.selectSource("sd") }
            withTimeout(5_000) { switchEntered.await() }
            assertTrue(player.isLoadInProgressForTest())

            // selectSource 挂起期间 pause() 也必须能立即获取 commandMutex。
            assertIs<PlayerResult.Success<Unit>>(withTimeout(2_000) { player.pause() })
            assertEquals(1, fake.pauseCalls.get())

            withTimeout(5_000) { switchJob.cancelAndJoin() }
            assertTrue(switchJob.isCancelled)
            assertFalse(player.isLoadInProgressForTest())
            assertEquals(1, fake.stopCalls.get())
            assertEquals(PlayerState.Stopped, player.state.value)
        } finally {
            player.release()
            fake.shutdown()
        }
        }
    }

    @Test(timeout = 30_000)
    fun cancellingReleaseCallerStillClosesOverlayStopsScopesAndClosesMediamp() {
        runBlocking {
        val fake = FakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        val closeEntered = CompletableDeferred<Unit>()
        val allowCloseToFinish = CompletableDeferred<Unit>()
        fake.onClose = {
            closeEntered.complete(Unit)
            runBlocking { allowCloseToFinish.await() }
        }
        try {
            val releaseStarted = CompletableDeferred<Unit>()
            val releaseJob = launch(Dispatchers.Default) {
                releaseStarted.complete(Unit)
                player.release()
            }
            withTimeout(5_000) { releaseStarted.await() }
            withTimeout(5_000) { closeEntered.await() }

            // 在 release() 挂起于 mediamp.close() 期间取消调用方协程：release 必须继续跑完所有清理步骤。
            releaseJob.cancel()
            allowCloseToFinish.complete(Unit)
            withTimeout(5_000) { releaseJob.join() }

            assertEquals(1, fake.closeCalls.get(), "mediamp.close() must still complete under caller cancellation")
            assertTrue(
                player.backgroundWorkStoppedForTest(),
                "scope and enhancementCommandScope must be cancelled and joined even under caller cancellation",
            )
            assertEquals(PlayerState.Released, player.state.value)

            // statsOverlayClosed 已置位：后续抑制写入被拒绝且不触碰已关闭 handle。
            val writesBefore = fake.fakeHandle.setPropertyCalls.size
            assertIs<PlayerResult.Failure>(player.setStatsOverlaySuppressed(true))
            assertEquals(writesBefore, fake.fakeHandle.setPropertyCalls.size)
        } finally {
            allowCloseToFinish.complete(Unit)
            fake.shutdown()
        }
        }
    }

    @Test(timeout = 30_000)
    fun releaseRunsToCompletionEvenWhenCallerCoroutineIsAlreadyCancelled() {
        runBlocking {
        val fake = FakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        try {
            val releaseFinished = CompletableDeferred<PlayerResult<Unit>>()
            // 在已取消的协程上下文里直接调 release()（模拟 finally 中未包 NonCancellable 的调用方）。
            val cancelledCaller = launch(Dispatchers.Default) {
                try {
                    delay(Long.MAX_VALUE)
                } finally {
                    val result = player.release()
                    releaseFinished.complete(result)
                }
            }
            delay(50)
            withTimeout(5_000) { cancelledCaller.cancelAndJoin() }

            assertIs<PlayerResult.Success<Unit>>(withTimeout(5_000) { releaseFinished.await() })
            assertEquals(1, fake.closeCalls.get())
            assertTrue(player.backgroundWorkStoppedForTest())
            assertEquals(PlayerState.Released, player.state.value)
            assertIs<PlayerResult.Failure>(player.setStatsOverlaySuppressed(true))
        } finally {
            fake.shutdown()
        }
        }
    }

    @Test(timeout = 30_000)
    fun observersGateIdleOpeningAndPositionUpdatesOnEpochLoadingFlag() {
        runBlocking {
        val fake = FakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        val recorder = MediampPlayerEventRecorder(player, this)
        try {
            val openEntered = CompletableDeferred<Unit>()
            val openGate = CompletableDeferred<Unit>()
            fake.onSetMediaData = { _, _, _ ->
                openEntered.complete(Unit)
                openGate.await()
            }

            val phaseStart = recorder.size
            val loadJob = async { player.load(sampleMedia("ep1", "s1"), null) }
            withTimeout(5_000) { openEntered.await() }
            assertEquals(PlayerState.Loading, player.state.value)

            // 装载窗口期间的 Idle/Opening 与位置复位事件必须被 epoch loading 门控屏蔽。
            fake.stateFlow.value = MediampState(MediaStatus.Idle, playWhenReady = false, isBuffering = false)
            fake.stateFlow.value = MediampState(MediaStatus.Opening, playWhenReady = false, isBuffering = false)
            fake.positionFlow.value = 500L
            delay(100)

            assertEquals(PlayerState.Loading, player.state.value)
            val duringLoad = recorder.snapshot().drop(phaseStart)
            assertTrue(duringLoad.none { it is PlayerEvent.PositionChanged }, "position must be suppressed while loading")
            assertTrue(duringLoad.none { it is PlayerEvent.FirstFrameRendered }, "first frame must be suppressed while loading")

            // 提交完成后，位置与首帧事件恢复正常发射。
            openGate.complete(Unit)
            assertIs<PlayerResult.Success<Unit>>(withTimeout(5_000) { loadJob.await() })
            assertFalse(player.isLoadInProgressForTest())

            fake.positionFlow.value = 1_500L
            recorder.awaitRecorded(5_000, "PositionChanged and FirstFrameRendered after load commit") { list ->
                val slice = list.drop(phaseStart)
                slice.any { it is PlayerEvent.PositionChanged && it.position.position == 1_500.milliseconds } &&
                    slice.any { it is PlayerEvent.FirstFrameRendered }
            }
        } finally {
            recorder.close()
            player.release()
            fake.shutdown()
        }
        }
    }

    @Test(timeout = 30_000)
    fun rapidEpisodeSwitchPreventsDelayedStaleLoadFromCallingSetMediaData() {
        runBlocking {
            val fake = FakeMediampPlayer()
            val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
            try {
                val ep1PausedBeforeOpen = CompletableDeferred<Unit>()
                val releaseEp1BeforeOpen = CompletableDeferred<Unit>()
                player.beforeOpenForTest = { _, uri ->
                    if (uri.contains("/ep1/")) {
                        ep1PausedBeforeOpen.complete(Unit)
                        releaseEp1BeforeOpen.await()
                    }
                }

                val ep1Load = async { player.load(sampleMedia("ep1", "s1"), null) }
                withTimeout(5_000) { ep1PausedBeforeOpen.await() }

                // 在 ep1 释放 commandMutex 后、尚未进入 setMediaData 前发起快速换集 ep2。
                val ep2Result = withTimeout(2_000) { player.load(sampleMedia("ep2", "s2"), null) }
                assertIs<PlayerResult.Success<Unit>>(ep2Result)
                assertEquals(PlayerState.Ready, player.state.value)

                // 放行延迟的 ep1：代际门已失效，绝不能再调用底层 mediamp.setMediaData(ep1) 覆盖 ep2。
                releaseEp1BeforeOpen.complete(Unit)
                val ep1Result = withTimeout(5_000) { ep1Load.await() }
                assertIs<PlayerResult.Failure>(ep1Result)
                assertIs<PlayerError.MediaLoadFailed>(ep1Result.error)

                assertEquals(
                    listOf("https://example.test/ep2/s2.mp4"),
                    fake.setMediaDataUris.toList(),
                    "superseded delayed load must never invoke underlying mediamp.setMediaData",
                )
                assertEquals(PlayerState.Ready, player.state.value)
                assertIs<PlayerResult.Success<Unit>>(player.seek(PlayerPosition(10.seconds)))
            } finally {
                player.release()
                fake.shutdown()
            }
        }
    }

    @Test(timeout = 30_000)
    fun stopInterleavedBeforeAndDuringLoadPreventsStalePlaybackLeak() {
        runBlocking {
            // 场景 1：ep1 准备完成后被 stop() 抢占，尚未进入 setMediaData。
            run {
                val fake = FakeMediampPlayer()
                val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
                try {
                    val ep1PausedBeforeOpen = CompletableDeferred<Unit>()
                    val releaseEp1 = CompletableDeferred<Unit>()
                    player.beforeOpenForTest = { _, _ ->
                        ep1PausedBeforeOpen.complete(Unit)
                        releaseEp1.await()
                    }

                    val ep1Load = async { player.load(sampleMedia("ep1", "s1"), null) }
                    withTimeout(5_000) { ep1PausedBeforeOpen.await() }

                    assertIs<PlayerResult.Success<Unit>>(withTimeout(2_000) { player.stop() })
                    assertEquals(PlayerState.Stopped, player.state.value)

                    releaseEp1.complete(Unit)
                    val ep1Result = withTimeout(5_000) { ep1Load.await() }
                    assertIs<PlayerResult.Failure>(ep1Result)
                    assertEquals(
                        emptyList(),
                        fake.setMediaDataUris.toList(),
                        "load superseded by stop() before open must never invoke mediamp.setMediaData",
                    )
                    assertEquals(PlayerState.Stopped, player.state.value)
                } finally {
                    player.release()
                    fake.shutdown()
                }
            }

            // 场景 2：底层 setMediaData 忽略取消并在 stop() 后正常返回——提交阶段须补停播，避免后台泄漏播放。
            run {
                val fake = FakeMediampPlayer()
                val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
                try {
                    val openEntered = CompletableDeferred<Unit>()
                    val openGate = CompletableDeferred<Unit>()
                    fake.onSetMediaData = { _, _, _ ->
                        withContext(NonCancellable) {
                            openEntered.complete(Unit)
                            openGate.await()
                        }
                    }

                    val ep1Load = async { player.load(sampleMedia("ep1", "s1"), null) }
                    withTimeout(5_000) { openEntered.await() }

                    assertIs<PlayerResult.Success<Unit>>(withTimeout(2_000) { player.stop() })
                    assertEquals(1, fake.stopCalls.get())
                    assertEquals(PlayerState.Stopped, player.state.value)

                    openGate.complete(Unit)
                    val ep1Result = withTimeout(5_000) { ep1Load.await() }
                    assertIs<PlayerResult.Failure>(ep1Result)
                    assertEquals(
                        2,
                        fake.stopCalls.get(),
                        "non-cancellable stale setMediaData returning after stop() must trigger stopPlayback()",
                    )
                    assertEquals(PlayerState.Stopped, player.state.value)
                } finally {
                    player.release()
                    fake.shutdown()
                }
            }
        }
    }

    @Test(timeout = 30_000)
    fun switchingEpisodesCannotAttributeAnInProgressPlayingEventToTheNextEpisode() = runBlocking {
        val fake = FakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        val publishing = CompletableDeferred<Unit>()
        val resumePublication = CountDownLatch(1)
        try {
            assertIs<PlayerResult.Success<Unit>>(player.load(sampleMedia("ep1", "s1"), null))
            val firstEpoch = player.currentSessionSnapshot().sessionEpoch
            // 同步订阅者让旧观察协程停在状态已写入、StateChanged 尚未入总线的位置。
            val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                player.state.first { state ->
                    if (state != PlayerState.Playing) return@first false
                    publishing.complete(Unit)
                    resumePublication.await()
                    true
                }
            }
            fake.stateFlow.value = MediampState(MediaStatus.Ready, playWhenReady = true, isBuffering = false)
            publishing.await()
            val replacement = async(start = CoroutineStart.UNDISPATCHED) {
                player.load(sampleMedia("ep2", "s2"), null)
            }
            assertTrue(player.isLoadInProgressForTest())
            resumePublication.countDown()
            observer.join()
            assertIs<PlayerResult.Success<Unit>>(replacement.await())
            val next = player.currentSessionSnapshot()
            assertEquals(firstEpoch + 1, next.sessionEpoch)
            assertEquals(PlayerState.Ready, player.state.value)
            assertFalse(next.playingObserved, "第二集尚未起播，不能继承上一集的 Playing")
        } finally {
            resumePublication.countDown()
            player.release()
            fake.shutdown()
        }
    }

    @Test(timeout = 30_000)
    fun rapidEpisodeSwitchIsolatesStateAndEventObserversFromSupersededSession() {
        runBlocking {
            val fake = FakeMediampPlayer()
            val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
            val recorder = MediampPlayerEventRecorder(player, this)
            try {
                assertIs<PlayerResult.Success<Unit>>(player.load(sampleMedia("ep1", "s1"), null))
                val ep1Data = requireNotNull(fake.mediaDataFlow.value)

                val ep2Entered = CompletableDeferred<Unit>()
                val ep2Gate = CompletableDeferred<Unit>()
                fake.onSetMediaData = { _, _, _ ->
                    ep2Entered.complete(Unit)
                    ep2Gate.await()
                }

                val phaseLoadingStart = recorder.size
                val ep2Load = async { player.load(sampleMedia("ep2", "s2"), null) }
                withTimeout(5_000) { ep2Entered.await() }
                assertEquals(PlayerState.Loading, player.state.value)

                // ep2 装载期间，旧会话的 Ready/Buffering/Ended/Error 状态与边沿事件一律不得泄漏到新会话。
                fake.stateFlow.value = MediampState(MediaStatus.Ready, playWhenReady = true, isBuffering = false)
                fake.stateFlow.value = MediampState(MediaStatus.Ready, playWhenReady = true, isBuffering = true)
                fake.stateFlow.value = MediampState(MediaStatus.Ended, playWhenReady = false, isBuffering = false)
                fake.stateFlow.value = MediampState(
                    MediaStatus.Error(PlaybackException(PlaybackErrorCode.IO, "stale ep1 state error")),
                    playWhenReady = false,
                    isBuffering = false,
                )
                fake.eventsFlow.emit(PlaybackEvent.ErrorOccurred(PlaybackException(PlaybackErrorCode.IO, "stale ep1 error")))
                fake.eventsFlow.emit(PlaybackEvent.MediaEnded(ep1Data, finalPositionMillis = 60_000L, durationMillis = 60_000L))
                fake.eventsFlow.emit(PlaybackEvent.SeekCompleted(9_000L))
                fake.positionFlow.value = 9_000L
                delay(100)

                assertEquals(PlayerState.Loading, player.state.value, "stale state snapshots must not overwrite Loading")
                val duringEp2Load = recorder.snapshot().drop(phaseLoadingStart)
                assertTrue(duringEp2Load.none { it is PlayerEvent.ErrorOccurred }, "stale ErrorOccurred must not leak into loading")
                assertTrue(duringEp2Load.none { it is PlayerEvent.PlaybackCompleted }, "stale MediaEnded must not leak into loading")
                assertTrue(duringEp2Load.none { it is PlayerEvent.SeekCompleted }, "stale SeekCompleted must not leak into loading")
                assertTrue(duringEp2Load.none { it is PlayerEvent.PositionChanged }, "stale position must not leak into loading")
                assertTrue(duringEp2Load.none { it is PlayerEvent.BufferingChanged }, "stale buffering must not leak into loading")

                // 放行 ep2 完成装载：旧 ep1Data 的 MediaEnded 仍须被隔离，新 ep2Data 的事件正常送达。
                ep2Gate.complete(Unit)
                assertIs<PlayerResult.Success<Unit>>(withTimeout(5_000) { ep2Load.await() })
                val ep2Data = requireNotNull(fake.mediaDataFlow.value)
                assertEquals(PlayerState.Ready, player.state.value)

                val phaseEp2Committed = recorder.size
                fake.eventsFlow.emit(PlaybackEvent.MediaEnded(ep1Data, finalPositionMillis = 60_000L, durationMillis = 60_000L))
                delay(100)
                assertTrue(
                    recorder.snapshot().drop(phaseEp2Committed).none { it is PlayerEvent.PlaybackCompleted },
                    "MediaEnded carrying superseded ep1 MediaData must not complete ep2",
                )

                fake.eventsFlow.emit(PlaybackEvent.MediaEnded(ep2Data, finalPositionMillis = 60_000L, durationMillis = 60_000L))
                recorder.awaitRecorded(5_000, "PlaybackCompleted for current ep2") { list ->
                    list.drop(phaseEp2Committed).any { it is PlayerEvent.PlaybackCompleted }
                }

                // 当前有效会话的真实 ErrorOccurred 仍须正常送达（与 PR #24 的 PlayerRoute 错误边界衔接）。
                fake.eventsFlow.emit(PlaybackEvent.ErrorOccurred(PlaybackException(PlaybackErrorCode.IO, "ep2 runtime io error")))
                recorder.awaitRecorded(5_000, "ErrorOccurred for current ep2") { list ->
                    list.drop(phaseEp2Committed).any { it is PlayerEvent.ErrorOccurred }
                }
            } finally {
                recorder.close()
                player.release()
                fake.shutdown()
            }
        }
    }

    @Test(timeout = 30_000)
    fun staleObserversCannotEmitStateOrEventsAfterStopOrRelease() {
        runBlocking {
            val fake = FakeMediampPlayer()
            val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
            val recorder = MediampPlayerEventRecorder(player, this)
            try {
                assertIs<PlayerResult.Success<Unit>>(player.load(sampleMedia("ep1", "s1"), null))
                val ep1Data = requireNotNull(fake.mediaDataFlow.value)

                assertIs<PlayerResult.Success<Unit>>(player.stop())
                assertEquals(PlayerState.Stopped, player.state.value)
                recorder.awaitRecorded(5_000, "Stopped state event") { list ->
                    list.any { it is PlayerEvent.StateChanged && it.to == PlayerState.Stopped }
                }

                val afterStopIndex = recorder.size
                val propertyReadsBeforeStopNoise = fake.fakeHandle.getPropertyCalls.size
                fake.stateFlow.value = MediampState(MediaStatus.Ready, playWhenReady = true, isBuffering = true)
                fake.stateFlow.value = MediampState(MediaStatus.Ended, playWhenReady = false, isBuffering = false)
                fake.stateFlow.value = MediampState(
                    MediaStatus.Error(PlaybackException(PlaybackErrorCode.IO, "post-stop error")),
                    playWhenReady = false,
                    isBuffering = false,
                )
                fake.eventsFlow.emit(PlaybackEvent.ErrorOccurred(PlaybackException(PlaybackErrorCode.IO, "post-stop event error")))
                fake.eventsFlow.emit(PlaybackEvent.MediaEnded(ep1Data, finalPositionMillis = 60_000L, durationMillis = 60_000L))
                fake.eventsFlow.emit(PlaybackEvent.SeekCompleted(3_000L))
                fake.positionFlow.value = 3_000L
                delay(100)

                assertEquals(PlayerState.Stopped, player.state.value, "stale observer must not mutate Stopped state")
                val afterStopEvents = recorder.snapshot().drop(afterStopIndex)
                assertTrue(afterStopEvents.isEmpty(), "no state/playback events may emit after stop(); got=$afterStopEvents")
                assertEquals(
                    propertyReadsBeforeStopNoise,
                    fake.fakeHandle.getPropertyCalls.size,
                    "stopped session must not poll handle properties",
                )

                // 重新装载后释放，释放后的任何底层回调同样不得发出事件或改写 Released 状态。
                assertIs<PlayerResult.Success<Unit>>(player.load(sampleMedia("ep2", "s2"), null))
                val ep2Data = requireNotNull(fake.mediaDataFlow.value)
                assertIs<PlayerResult.Success<Unit>>(player.release())
                assertEquals(PlayerState.Released, player.state.value)
                recorder.awaitRecorded(5_000, "Released state event") { list ->
                    list.any { it is PlayerEvent.StateChanged && it.to == PlayerState.Released }
                }

                val afterReleaseIndex = recorder.size
                fake.stateFlow.value = MediampState(MediaStatus.Ready, playWhenReady = true, isBuffering = false)
                fake.eventsFlow.emit(PlaybackEvent.ErrorOccurred(PlaybackException(PlaybackErrorCode.IO, "post-release error")))
                fake.eventsFlow.emit(PlaybackEvent.MediaEnded(ep2Data, finalPositionMillis = 60_000L, durationMillis = 60_000L))
                fake.positionFlow.value = 4_000L
                delay(100)

                assertEquals(PlayerState.Released, player.state.value)
                assertTrue(
                    recorder.snapshot().drop(afterReleaseIndex).isEmpty(),
                    "no events may emit after release()",
                )
            } finally {
                recorder.close()
                fake.shutdown()
            }
        }
    }

    @Test(timeout = 30_000)
    fun rapidStopLoadInterleavingCancelsSupersededOpensWithoutSpuriousErrors() {
        runBlocking {
            val fake = FakeMediampPlayer()
            val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
            val recorder = MediampPlayerEventRecorder(player, this)
            try {
                val ep1Entered = CompletableDeferred<Unit>()
                val ep1Cancelled = CompletableDeferred<Unit>()
                val ep2Entered = CompletableDeferred<Unit>()
                val ep2Cancelled = CompletableDeferred<Unit>()

                fake.onSetMediaData = { data, _, _ ->
                    val uri = (data as? UriMediaData)?.uri.orEmpty()
                    when {
                        uri.contains("/ep1/") -> try {
                            ep1Entered.complete(Unit)
                            CompletableDeferred<Unit>().await()
                        } catch (error: CancellationException) {
                            ep1Cancelled.complete(Unit)
                            throw error
                        }
                        uri.contains("/ep2/") -> try {
                            ep2Entered.complete(Unit)
                            CompletableDeferred<Unit>().await()
                        } catch (error: CancellationException) {
                            ep2Cancelled.complete(Unit)
                            throw error
                        }
                        else -> Unit
                    }
                }

                val ep1Job = async { player.load(sampleMedia("ep1", "s1"), null) }
                withTimeout(5_000) { ep1Entered.await() }

                // ep1 挂起期间连续执行 stop() → load(ep2) → load(ep3)。
                assertIs<PlayerResult.Success<Unit>>(withTimeout(2_000) { player.stop() })
                withTimeout(5_000) { ep1Cancelled.await() }

                val ep2Job = async { player.load(sampleMedia("ep2", "s2"), null) }
                withTimeout(5_000) { ep2Entered.await() }

                val ep3Result = withTimeout(2_000) { player.load(sampleMedia("ep3", "s3"), null) }
                withTimeout(5_000) { ep2Cancelled.await() }

                assertIs<PlayerResult.Success<Unit>>(ep3Result)
                assertIs<PlayerResult.Failure>(withTimeout(5_000) { ep1Job.await() })
                assertIs<PlayerResult.Failure>(withTimeout(5_000) { ep2Job.await() })

                assertEquals(PlayerState.Ready, player.state.value)
                assertTrue(
                    recorder.snapshot().none { it is PlayerEvent.ErrorOccurred },
                    "superseded loads during rapid stop/load interleaving must not emit ErrorOccurred into PlayerRoute",
                )
                assertIs<PlayerResult.Success<Unit>>(player.seek(PlayerPosition(12.seconds)))

                val afterEp3 = recorder.size
                fake.positionFlow.value = 2_500L
                recorder.awaitRecorded(5_000, "PositionChanged and FirstFrameRendered for ep3") { list ->
                    val slice = list.drop(afterEp3)
                    slice.any { it is PlayerEvent.PositionChanged && it.position.position == 2_500.milliseconds } &&
                        slice.any { it is PlayerEvent.FirstFrameRendered }
                }
            } finally {
                recorder.close()
                player.release()
                fake.shutdown()
            }
        }
    }

    @Test(timeout = 30_000)
    fun initWithoutLoadEmitsInitialUnknownVideoSizeAndAllowsSubsequentEnhancementChanges() {
        runBlocking {
            val fake = FakeMediampPlayer()
            val enhancementProperties = listOf(
                "correct-downscaling",
                "linear-downscaling",
                "sigmoid-upscaling",
                "scale",
                "dscale",
                "cscale",
                "scale-antiring",
                "dscale-antiring",
                "deband",
                "deband-iterations",
                "deband-threshold",
                "deband-range",
                "deband-grain",
            )
            enhancementProperties.forEach { name -> fake.fakeHandle.properties[name] = "no" }

            val recordedLogs = CopyOnWriteArrayList<Pair<String, String>>()
            val initialUnknownProcessed = CompletableDeferred<Unit>()
            val shaderAppended = CompletableDeferred<Unit>()
            val shaderRemoved = CompletableDeferred<Unit>()
            val logSink = object : MpvLogSink {
                override fun beginSession(label: String?) = Unit

                override fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long) {
                    recordedLogs.add(prefix to line)
                    if (prefix != "yanamix/anime4k") return
                    when {
                        line == "trigger=video requested=Off effective=Off video=nullxnull viewport=0x0" ->
                            initialUnknownProcessed.complete(Unit)
                        line.startsWith("shader-append accepted=true path=") &&
                            line.endsWith("Anime4K_Restore_CNN_S.glsl") ->
                            shaderAppended.complete(Unit)
                        line.startsWith("shader-remove accepted=true path=") &&
                            line.endsWith("Anime4K_Restore_CNN_S.glsl") ->
                            shaderRemoved.complete(Unit)
                    }
                }
            }

            val player = DesktopMediampMediaPlayer(
                mediamp = fake,
                capabilities = mediampWindowsCapabilities(),
                logSink = logSink,
            )
            try {
                withTimeout(5_000) { initialUnknownProcessed.await() }
                assertTrue(
                    fake.fakeHandle.getPropertyCalls.isEmpty(),
                    "init without load() must not read handle properties",
                )
                assertTrue(
                    recordedLogs.any { (prefix, line) ->
                        prefix == "yanamix/anime4k" &&
                            line == "trigger=video requested=Off effective=Off video=nullxnull viewport=0x0"
                    },
                )

                player.setVideoEnhancementVideoSize(640, 360)
                player.setVideoEnhancementViewport(1920, 1080)
                player.setVideoEnhancementMode(VideoEnhancementMode.Performance)
                withTimeout(5_000) { shaderAppended.await() }
                assertEquals(VideoEnhancementMode.Performance, player.videoEnhancementMode)
                assertTrue(
                    fake.fakeHandle.commandCalls.any { args ->
                        args.size == 4 &&
                            args[0] == "change-list" &&
                            args[1] == "glsl-shaders" &&
                            args[2] == "append" &&
                            args[3].endsWith("Anime4K_Restore_CNN_S.glsl")
                    },
                )

                player.setVideoEnhancementMode(VideoEnhancementMode.Off)
                withTimeout(5_000) { shaderRemoved.await() }
                assertEquals(VideoEnhancementMode.Off, player.videoEnhancementMode)
                assertTrue(
                    fake.fakeHandle.commandCalls.any { args ->
                        args.size == 4 &&
                            args[0] == "change-list" &&
                            args[1] == "glsl-shaders" &&
                            args[2] == "remove" &&
                            args[3].endsWith("Anime4K_Restore_CNN_S.glsl")
                    },
                )
            } finally {
                player.release()
                fake.shutdown()
            }
        }
    }

    @Test(timeout = 30_000)
    fun uncaughtBackgroundScopeExceptionLogsAndEmitsNonBlockingErrorWithoutBlockingRelease() {
        runBlocking {
            val fake = FakeMediampPlayer()
            val errorLogged = CompletableDeferred<Unit>()
            val recordedLogs = CopyOnWriteArrayList<Triple<Int, String, String>>()
            val logSink = object : MpvLogSink {
                override fun beginSession(label: String?) = Unit
                override fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long) {
                    recordedLogs.add(Triple(rawLevel, prefix, line))
                    if (rawLevel == MpvLogLevels.ERROR && prefix == "yanamix/mediamp" && line.contains("settings-scope-boom")) {
                        errorLogged.complete(Unit)
                    }
                }
            }
            val boomGate = CompletableDeferred<Unit>()
            val throwingSettings = flow<PlayerEngineSettings> {
                boomGate.await()
                throw IllegalStateException("settings-scope-boom")
            }

            val player = DesktopMediampMediaPlayer(
                mediamp = fake,
                capabilities = mediampWindowsCapabilities(),
                enhancementSettings = throwingSettings,
                logSink = logSink,
            )
            val recorder = MediampPlayerEventRecorder(player, this)
            try {
                boomGate.complete(Unit)
                withTimeout(5_000) { errorLogged.await() }
                val events = recorder.awaitRecorded(5_000, "ErrorOccurred from uncaught background scope exception") { list ->
                    list.any { event ->
                        event is PlayerEvent.ErrorOccurred &&
                            event.error is PlayerError.BackendFailure &&
                            (event.error as PlayerError.BackendFailure).cause == "settings-scope-boom"
                    }
                }
                assertTrue(
                    events.any { it is PlayerEvent.ErrorOccurred && it.error is PlayerError.BackendFailure },
                )
                assertTrue(
                    recordedLogs.any { (level, prefix, line) ->
                        level == MpvLogLevels.ERROR && prefix == "yanamix/mediamp" && line.contains("settings-scope-boom")
                    },
                )
                assertIs<PlayerResult.Success<Unit>>(withTimeout(2_000) { player.release() })
                assertEquals(PlayerState.Released, player.state.value)
                assertTrue(player.backgroundWorkStoppedForTest())
            } finally {
                recorder.close()
                player.release()
                fake.shutdown()
            }
        }
    }

    @Test(timeout = 30_000)
    fun enhancementControllerFailuresEmitActionFailedLogDiagnosticsAndKeepPlaybackRunning() {
        runBlocking {
            val fake = FakeMediampPlayer()
            val enhancementProperties = listOf(
                "correct-downscaling",
                "linear-downscaling",
                "sigmoid-upscaling",
                "scale",
                "dscale",
                "cscale",
                "scale-antiring",
                "dscale-antiring",
                "deband",
                "deband-iterations",
                "deband-threshold",
                "deband-range",
                "deband-grain",
            )
            val recordedLogs = CopyOnWriteArrayList<Triple<Int, String, String>>()
            val shaderAppended = CompletableDeferred<Unit>()
            val logSink = object : MpvLogSink {
                override fun beginSession(label: String?) = Unit
                override fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long) {
                    recordedLogs.add(Triple(rawLevel, prefix, line))
                    if (prefix == "yanamix/anime4k" && line.startsWith("shader-append accepted=true path=")) {
                        shaderAppended.complete(Unit)
                    }
                }
            }

            val player = DesktopMediampMediaPlayer(
                mediamp = fake,
                capabilities = mediampWindowsCapabilities(),
                logSink = logSink,
            )
            val recorder = MediampPlayerEventRecorder(player, this)
            try {
                assertIs<PlayerResult.Success<Unit>>(player.load(sampleMedia("ep1", "s1"), null))
                assertIs<PlayerResult.Success<Unit>>(player.play())
                assertEquals(PlayerState.Playing, player.state.value)

                // 1. IllegalArgumentException (missing mpv property) via setMode
                player.setVideoEnhancementVideoSize(640, 360)
                player.setVideoEnhancementViewport(1920, 1080)
                val beforeMissingProp = recorder.size
                player.setVideoEnhancementMode(VideoEnhancementMode.Performance)
                recorder.awaitRecorded(5_000, "ActionFailed for missing mpv property") { list ->
                    list.drop(beforeMissingProp).any { event ->
                        event is PlayerEvent.ActionFailed &&
                            event.error is PlayerError.BackendFailure &&
                            (event.error as PlayerError.BackendFailure).cause?.contains("mpv property is unavailable") == true
                    }
                }
                assertEquals(PlayerState.Playing, player.state.value)

                // 2. IllegalStateException (rejected shader) via setViewport
                enhancementProperties.forEach { name -> fake.fakeHandle.properties[name] = "no" }
                fake.fakeHandle.onCommand = { false }
                val beforeRejectedShader = recorder.size
                player.setVideoEnhancementViewport(2560, 1440)
                recorder.awaitRecorded(5_000, "ActionFailed for rejected Anime4K shader") { list ->
                    list.drop(beforeRejectedShader).any { event ->
                        event is PlayerEvent.ActionFailed &&
                            event.error is PlayerError.BackendFailure &&
                            (event.error as PlayerError.BackendFailure).cause?.contains("mpv rejected Anime4K shader") == true
                    }
                }
                assertEquals(PlayerState.Playing, player.state.value)

                // 3. IOException via setVideoSize
                fake.fakeHandle.onCommand = { throw IOException("shader-io-boom") }
                val beforeIoFailure = recorder.size
                player.setVideoEnhancementVideoSize(640, 360)
                recorder.awaitRecorded(5_000, "ActionFailed for IOException") { list ->
                    list.drop(beforeIoFailure).any { event ->
                        event is PlayerEvent.ActionFailed &&
                            event.error is PlayerError.BackendFailure &&
                            (event.error as PlayerError.BackendFailure).cause == "shader-io-boom"
                    }
                }
                assertEquals(PlayerState.Playing, player.state.value)

                // 4. Unexpected RuntimeException caught by enhancementCommandScope's CoroutineExceptionHandler
                fake.fakeHandle.onCommand = { throw UnsupportedOperationException("enhancement-scope-boom") }
                val beforeScopeFallback = recorder.size
                player.setVideoEnhancementViewport(1920, 1080)
                recorder.awaitRecorded(5_000, "ActionFailed from enhancementCommandScope handler") { list ->
                    list.drop(beforeScopeFallback).any { event ->
                        event is PlayerEvent.ActionFailed &&
                            event.error is PlayerError.BackendFailure &&
                            (event.error as PlayerError.BackendFailure).cause == "enhancement-scope-boom"
                    }
                }
                assertEquals(PlayerState.Playing, player.state.value)
                assertTrue(
                    recorder.snapshot().none { it is PlayerEvent.ErrorOccurred },
                    "Enhancement failures must not emit ErrorOccurred",
                )

                // 5. Subsequent enhancement command still succeeds because enhancementCommandScope stayed alive.
                fake.fakeHandle.onCommand = null
                player.setVideoEnhancementViewport(1920, 1080)
                withTimeout(5_000) { shaderAppended.await() }
                assertTrue(
                    recordedLogs.any { (level, prefix, line) ->
                        level == MpvLogLevels.ERROR && prefix == "yanamix/anime4k" && line.contains("setMode failed")
                    },
                )
                assertTrue(
                    recordedLogs.any { (level, prefix, line) ->
                        level == MpvLogLevels.ERROR && prefix == "yanamix/anime4k" && line.contains("setViewport failed")
                    },
                )
                assertTrue(
                    recordedLogs.any { (level, prefix, line) ->
                        level == MpvLogLevels.ERROR && prefix == "yanamix/anime4k" && line.contains("setVideoSize failed")
                    },
                )
                assertTrue(
                    recordedLogs.any { (level, prefix, line) ->
                        level == MpvLogLevels.ERROR && prefix == "yanamix/anime4k" && line.contains("background failed")
                    },
                )
            } finally {
                recorder.close()
                player.release()
                fake.shutdown()
            }
        }
    }

    @Test(timeout = 30_000)
    fun cancellingLoadDuringSupersededStopCleanupCompletesStopUnderNonCancellableAndRethrowsCancellation() {
        runBlocking {
            val fake = FakeMediampPlayer()
            val recordedLogs = CopyOnWriteArrayList<Triple<Int, String, String>>()
            val logSink = object : MpvLogSink {
                override fun beginSession(label: String?) = Unit
                override fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long) {
                    recordedLogs.add(Triple(rawLevel, prefix, line))
                }
            }
            val player = DesktopMediampMediaPlayer(
                mediamp = fake,
                capabilities = mediampWindowsCapabilities(),
                logSink = logSink,
            )
            try {
                val openEntered = CompletableDeferred<Unit>()
                val openGate = CompletableDeferred<Unit>()
                fake.onSetMediaData = { _, _, _ ->
                    withContext(NonCancellable) {
                        openEntered.complete(Unit)
                        openGate.await()
                    }
                }

                val supersededStopEntered = CompletableDeferred<Unit>()
                val supersededStopGate = CountDownLatch(1)
                fake.onStopPlayback = {
                    if (fake.stopCalls.get() == 2) {
                        supersededStopEntered.complete(Unit)
                        supersededStopGate.await()
                        throw IllegalStateException("superseded-stop-boom")
                    }
                }

                val loadJob = launch(Dispatchers.Default) {
                    player.load(sampleMedia("ep1", "s1"), null)
                }
                withTimeout(5_000) { openEntered.await() }

                // stop() invalidates the active epoch (stopCalls -> 1) while setMediaData ignores cancellation.
                assertIs<PlayerResult.Success<Unit>>(withTimeout(2_000) { player.stop() })
                assertEquals(1, fake.stopCalls.get())

                // Release setMediaData so loadJob enters the superseded stopPlayback() cleanup (stopCalls -> 2).
                openGate.complete(Unit)
                withTimeout(5_000) { supersededStopEntered.await() }

                // Cancel the caller while superseded stopPlayback() is running; NonCancellable must let it finish,
                // log the non-cancellation stop failure, and then propagate CancellationException to the caller.
                loadJob.cancel()
                supersededStopGate.countDown()
                withTimeout(5_000) { loadJob.join() }

                assertTrue(loadJob.isCancelled, "Cancelled load must propagate CancellationException after cleanup")
                assertEquals(2, fake.stopCalls.get(), "Superseded stop cleanup must run exactly once under NonCancellable")
                assertTrue(
                    recordedLogs.any { (level, prefix, line) ->
                        level == MpvLogLevels.WARN &&
                            prefix == "yanamix/mediamp" &&
                            line.contains("superseded-stop-boom")
                    },
                    "Non-cancellation stop failure during superseded cleanup must be logged",
                )
            } finally {
                player.release()
                fake.shutdown()
            }
        }
    }

    @Test(timeout = 30_000)
    fun loadAndSelectSourceRejectInvalidHttpHeadersBeforeSetMediaData() {
        runBlocking {
            val fake = FakeMediampPlayer()
            val setMediaDataCalls = AtomicInteger(0)
            fake.onSetMediaData = { _, _, _ ->
                setMediaDataCalls.incrementAndGet()
            }
            val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
            try {
                val secret = "desktop-player-secret-token"
                val invalidMedia = PlayerMedia(
                    id = "ep-bad",
                    title = "ep-bad",
                    duration = 60.seconds,
                    sources = listOf(
                        PlayerMediaSource(
                            id = "s-bad",
                            uri = "https://example.test/bad.mkv",
                            requiredHttpHeaders = mapOf("X-Comma" to "$secret,X-Injected: 1"),
                        ),
                    ),
                )
                val loadResult = player.load(invalidMedia, null)
                val loadError = assertIs<PlayerError.MediaLoadFailed>(
                    assertIs<PlayerResult.Failure>(loadResult).error,
                )
                assertEquals(0, setMediaDataCalls.get(), "setMediaData must never be called for invalid headers")
                assertFalse(loadError.message.contains(secret))
                assertFalse(loadError.cause.orEmpty().contains(secret))

                val validThenBadSourceMedia = PlayerMedia(
                    id = "ep-mixed",
                    title = "ep-mixed",
                    duration = 60.seconds,
                    sources = listOf(
                        PlayerMediaSource(
                            id = "s-good",
                            uri = "https://example.test/good.mkv",
                            requiredHttpHeaders = mapOf(
                                "User-Agent" to "Yanamix/1.0, Desktop",
                                "X-Emby-Token" to "clean-token",
                            ),
                        ),
                        PlayerMediaSource(
                            id = "s-crlf",
                            uri = "https://example.test/crlf.mkv",
                            requiredHttpHeaders = mapOf("X-Test" to "$secret\r\nX-Injected: 1"),
                        ),
                    ),
                )
                assertIs<PlayerResult.Success<Unit>>(player.load(validThenBadSourceMedia, null))
                assertEquals(1, setMediaDataCalls.get())

                val switchResult = player.selectSource("s-crlf")
                val switchError = assertIs<PlayerError.MediaLoadFailed>(
                    assertIs<PlayerResult.Failure>(switchResult).error,
                )
                assertEquals(1, setMediaDataCalls.get(), "selectSource must not call setMediaData for invalid headers")
                assertFalse(switchError.message.contains(secret))
                assertFalse(switchError.cause.orEmpty().contains(secret))
            } finally {
                player.release()
                fake.shutdown()
            }
        }
    }

    private fun sampleMedia(id: String, sourceId: String): PlayerMedia = PlayerMedia(
        id = id,
        title = id,
        duration = 60.seconds,
        sources = listOf(PlayerMediaSource(id = sourceId, uri = "https://example.test/$id/$sourceId.mp4")),
    )
}

internal class FakeDesktopMpvHandle : DesktopMpvHandle {
    val properties = ConcurrentHashMap<String, String>()
    val getPropertyCalls = CopyOnWriteArrayList<String>()
    val setPropertyCalls = CopyOnWriteArrayList<Pair<String, String>>()
    val commandCalls = CopyOnWriteArrayList<List<String>>()

    @Volatile
    var onGetProperty: ((String) -> String?)? = null

    @Volatile
    var onSetProperty: ((String, String) -> Boolean)? = null

    @Volatile
    var onCommand: ((List<String>) -> Boolean)? = null

    override fun getPropertyString(name: String): String? {
        getPropertyCalls.add(name)
        return onGetProperty?.invoke(name) ?: properties[name]
    }

    override fun setPropertyString(name: String, value: String): Boolean {
        setPropertyCalls.add(name to value)
        return onSetProperty?.invoke(name, value) ?: true
    }

    override fun command(vararg args: String): Boolean {
        val argList = args.toList()
        commandCalls.add(argList)
        return onCommand?.invoke(argList) ?: true
    }
}

@OptIn(InternalForInheritanceMediampApi::class)
internal class FakeMediampPlayer : MediampPlayer {
    private val machineThreadName = "fake-mediamp-machine-${System.nanoTime()}"
    @Volatile
    private var machineThread: Thread? = null
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, machineThreadName).apply {
            isDaemon = true
            machineThread = this
        }
    }
    override val mainDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    val fakeHandle = FakeDesktopMpvHandle()
    override val impl: Any get() = fakeHandle

    val stateFlow = MutableStateFlow(MediampState(MediaStatus.Idle, playWhenReady = false, isBuffering = false))
    override val state: StateFlow<MediampState> = stateFlow.asStateFlow()

    val eventsFlow = MutableSharedFlow<PlaybackEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<PlaybackEvent> = eventsFlow.asSharedFlow()

    val mediaDataFlow = MutableStateFlow<MediaData?>(null)
    override val mediaData: StateFlow<MediaData?> = mediaDataFlow.asStateFlow()

    val mediaPropertiesFlow = MutableStateFlow<MediaProperties?>(null)
    override val mediaProperties: StateFlow<MediaProperties?> = mediaPropertiesFlow.asStateFlow()

    val positionFlow = MutableStateFlow(0L)
    override val currentPositionMillis: StateFlow<Long> = positionFlow.asStateFlow()

    override val playbackProgress: Flow<Float> = emptyFlow()

    override val features: PlayerFeatures = buildPlayerFeatures {}

    @Suppress("DEPRECATION")
    @Deprecated("Legacy state")
    override val playbackState: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.CREATED)

    val playCalls = AtomicInteger(0)
    val pauseCalls = AtomicInteger(0)
    val stopCalls = AtomicInteger(0)
    val seekCalls = AtomicInteger(0)
    val closeCalls = AtomicInteger(0)
    val setMediaDataUris = CopyOnWriteArrayList<String>()

    @Volatile
    var onSetMediaData: suspend (MediaData, Boolean, Long) -> Unit = { _, _, _ -> Unit }

    @Volatile
    var onClose: () -> Unit = {}

    @Volatile
    var onStopPlayback: () -> Unit = {}

    private fun checkMachineThread(command: String) {
        check(Thread.currentThread() === machineThread) {
            "$command must run on mediamp.mainDispatcher ($machineThreadName), was ${Thread.currentThread().name}"
        }
    }

    override suspend fun setMediaData(
        data: MediaData,
        playWhenReady: Boolean,
        startPositionMillis: Long,
    ) {
        (data as? UriMediaData)?.uri?.let(setMediaDataUris::add)
        mediaDataFlow.value = data
        onSetMediaData(data, playWhenReady, startPositionMillis)
    }

    override fun play() {
        checkMachineThread("play")
        playCalls.incrementAndGet()
    }

    override fun pause() {
        checkMachineThread("pause")
        pauseCalls.incrementAndGet()
    }

    override fun stopPlayback() {
        checkMachineThread("stopPlayback")
        stopCalls.incrementAndGet()
        stateFlow.value = MediampState(MediaStatus.Idle, playWhenReady = false, isBuffering = false)
        onStopPlayback()
    }

    override fun seekTo(positionMillis: Long) {
        checkMachineThread("seekTo")
        seekCalls.incrementAndGet()
    }

    override fun close() {
        closeCalls.incrementAndGet()
        onClose()
    }

    fun shutdown() {
        executor.shutdownNow()
    }
}

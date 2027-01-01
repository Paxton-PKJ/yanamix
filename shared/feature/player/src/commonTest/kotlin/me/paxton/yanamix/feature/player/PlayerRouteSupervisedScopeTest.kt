package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerScreenshot
import me.paxton.yanamix.videoplayer.api.PlayerScreenshotSupport
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshotSupport
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerStatsOverlayVisibilitySupport
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerRouteSupervisedScopeTest {

    private class RecordingLogger : AppLogger {
        data class Entry(
            val level: LogLevel,
            val tag: String,
            val message: String,
            val cause: Throwable?,
            val context: LogContext?,
        )

        val entries = mutableListOf<Entry>()

        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += Entry(level, tag, message, cause, context)
        }
    }

    private val sensitiveMessage =
        "ECONNRESET at C:\\Users\\alice\\AppData\\Local\\yanamix\\playback.db " +
            "for https://emby.example.invalid/Sessions/Playing?api_key=secret_key_42"

    private val sensitiveFragments = listOf(
        "C:\\Users\\alice",
        "playback.db",
        "emby.example.invalid",
        "secret_key_42",
        "ECONNRESET",
    )

    private fun assertNoSensitiveLeak(logger: RecordingLogger) {
        logger.entries.forEach { entry ->
            assertNull(entry.cause, "Sanitized log must not pass raw Throwable cause: ${entry.message}")
            val serialized = listOfNotNull(entry.tag, entry.message, entry.context?.toString()).joinToString(" | ")
            sensitiveFragments.forEach { fragment ->
                assertFalse(serialized.contains(fragment), "Log leaked $fragment: $serialized")
            }
        }
    }

    @Test
    fun playerRouteScopeIsolatesUnhandledExceptionsAndCancelsOnRememberObserverDisposal() = runTest {
        val parentScope = CoroutineScope(Job() + StandardTestDispatcher(testScheduler))
        val logger = RecordingLogger()
        val scope = PlayerRouteScope(parentScope, logger)

        var observedPageScope: String? = null
        scope.launch { observedPageScope = currentPageScope() }
        advanceUntilIdle()
        assertEquals(PlayerPageScope, observedPageScope)

        val siblingDone = CompletableDeferred<Unit>()
        scope.launch {
            throw IllegalStateException(sensitiveMessage, RuntimeException("inner-secret"))
        }
        scope.launch {
            siblingDone.complete(Unit)
        }
        advanceUntilIdle()

        assertTrue(siblingDone.isCompleted, "Sibling coroutine must not be cancelled by an unhandled exception")
        assertTrue(scope.isActive)
        assertTrue(parentScope.isActive)
        assertEquals(1, logger.entries.size)
        val entry = logger.entries.single()
        assertEquals(LogLevel.Error, entry.level)
        assertEquals(LogDomain.Playback, entry.context?.domain)
        assertTrue(entry.message.contains("IllegalStateException"))
        assertTrue(entry.message.contains("RuntimeException"))
        assertNoSensitiveLeak(logger)

        val inFlight = scope.launch {
            CompletableDeferred<Unit>().await()
        }
        advanceUntilIdle()
        assertTrue(inFlight.isActive)

        scope.onForgotten()
        advanceUntilIdle()
        assertTrue(inFlight.isCancelled)
        assertFalse(scope.isActive)
        assertTrue(parentScope.isActive)
        assertEquals(1, logger.entries.size, "Disposal cancellation must not log an error")

        val abandonedScope = PlayerRouteScope(parentScope, logger)
        val abandonedJob = abandonedScope.launch {
            CompletableDeferred<Unit>().await()
        }
        advanceUntilIdle()
        abandonedScope.onAbandoned()
        advanceUntilIdle()
        assertTrue(abandonedJob.isCancelled)
        assertFalse(abandonedScope.isActive)
        assertEquals(1, logger.entries.size)

        parentScope.cancel()
    }

    @Test
    fun playbackEventQueueRuntimeExceptionIsolatesFaultAndKeepsSiblingControllersActive() = runTest {
        val parentScope = CoroutineScope(Job() + StandardTestDispatcher(testScheduler))
        val logger = RecordingLogger()
        val routeScope = PlayerRouteScope(parentScope, logger)

        var throwOnProgress = true
        val useCase = FaultyPlaybackUseCase(
            onProgress = { _, _ ->
                if (throwOnProgress) {
                    throwOnProgress = false
                    throw IllegalStateException(sensitiveMessage, RuntimeException("inner-secret"))
                }
                DomainResult.Success(Unit)
            },
        )
        val session = PlaybackSessionRef(PlaybackSessionId("session-1"))
        val ref = MediaRef(ServerId("server-1"), MediaId("ep-1"))
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = session,
            ref = ref,
            trackSelectionRepository = NoopTrackSelectionRepository,
        )

        var throwOnFirstOutcome = true
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = routeScope,
            onEventOutcome = { _, event, _, _ ->
                if (throwOnFirstOutcome && event is PlayerEvent.StateChanged && event.to == PlayerState.Playing) {
                    throwOnFirstOutcome = false
                    throw IllegalArgumentException(sensitiveMessage)
                }
            },
            onWorkerFailure = { event, error ->
                logSanitizedPlaybackQueueWorkerFailure(logger, event, error)
            },
        )

        val screenshotController = PlayerScreenshotActionController(scope = routeScope, logger = logger)
        val lockState = PlayerPageLockState()
        val lockController = PlayerPageLockController(
            lockState = lockState,
            scope = routeScope,
            screenshotController = screenshotController,
            logger = logger,
        )
        val engineRepo = FakePlayerEngineSettingsRepository()

        // 1. Trigger a runtime exception inside onEventOutcome (Playing) and inside bridge.onEventWithOutcome (PositionChanged).
        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(12.seconds))))
        // 2. Subsequent event must still be dispatched by the surviving worker loop.
        assertTrue(queue.enqueue(PlayerEvent.PositionChanged(PlayerPosition(24.seconds))))
        advanceUntilIdle()

        assertTrue(routeScope.isActive, "Route scope must remain active after playback queue runtime exceptions")
        assertTrue(
            useCase.calls.contains("progress:24s"),
            "Worker loop must continue processing subsequent playback events: ${useCase.calls}",
        )
        assertEquals(2, logger.entries.size)
        assertTrue(logger.entries.all { it.level == LogLevel.Error && it.context?.domain == LogDomain.Playback })
        assertTrue(logger.entries[0].message.contains("IllegalArgumentException"))
        assertTrue(logger.entries[1].message.contains("IllegalStateException"))
        assertTrue(logger.entries[1].message.contains("RuntimeException"))
        assertNoSensitiveLeak(logger)

        // 3. Sibling controllers on the same routeScope continue to work without restarting the player.
        val screenshotSaved = CompletableDeferred<Unit>()
        val screenshotPlayer = CapabilityMediaPlayer()
        screenshotController.start(
            player = screenshotPlayer,
            saver = PlayerScreenshotSaver { _, _ ->
                screenshotSaved.complete(Unit)
                PlayerScreenshotSaveResult.Saved
            },
            suggestedFileName = "Yanamix-test.png",
        )
        advanceUntilIdle()
        assertTrue(screenshotSaved.isCompleted, "PlayerScreenshotActionController must still run on routeScope")

        lockController.requestLock(screenshotPlayer)
        advanceUntilIdle()
        assertTrue(lockState.isLocked, "PlayerPageLockController must still lock on routeScope")
        assertEquals(listOf(true), screenshotPlayer.suppressedCalls)

        routeScope.launch {
            updateVideoEnhancementMode(
                repository = engineRepo,
                mode = VideoEnhancementMode.Quality,
                appLogger = null,
            )
        }
        advanceUntilIdle()
        assertEquals(
            VideoEnhancementMode.Quality,
            engineRepo.current.videoEnhancementMode,
            "updateVideoEnhancementMode must still persist on routeScope",
        )

        assertIs<DomainResult.Success<Unit>>(queue.close())
        routeScope.close()
        parentScope.cancel()
    }

    @Test
    fun playbackEventQueueCancellationPropagatesWithoutFailureCallbackOrLogs() = runTest {
        val parentScope = CoroutineScope(Job() + StandardTestDispatcher(testScheduler))
        val logger = RecordingLogger()
        val routeScope = PlayerRouteScope(parentScope, logger)

        val useCase = FaultyPlaybackUseCase(
            onStart = { throw CancellationException("worker cancelled") },
        )
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = PlaybackSessionRef(PlaybackSessionId("session-cancel")),
            ref = MediaRef(ServerId("server-1"), MediaId("ep-1")),
            trackSelectionRepository = NoopTrackSelectionRepository,
        )
        val failures = mutableListOf<Throwable>()
        val queue = PlayerPlaybackEventQueue(
            bridge = bridge,
            scope = routeScope,
            onWorkerFailure = { _, error -> failures += error },
        )

        assertTrue(queue.enqueue(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        advanceUntilIdle()

        assertTrue(failures.isEmpty(), "CancellationException must not trigger onWorkerFailure")
        assertTrue(logger.entries.isEmpty(), "CancellationException must not log errors")
        assertTrue(routeScope.isActive, "Cancelling the worker must not cancel routeScope")

        routeScope.close()
        parentScope.cancel()
    }

    @Test
    fun exitCleanupParentedToHostScopeCompletesHandoverAndCancelsWhenHostScopeCloses() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)

        // Scenario A: Healthy exit after route disposal finishes final position handover under hostScope.
        val hostScopeA = CoroutineScope(SupervisorJob() + dispatcher)
        val stopGateA = CompletableDeferred<Unit>()
        val useCaseA = FaultyPlaybackUseCase(onStop = {
            stopGateA.await()
            DomainResult.Success(Unit)
        })
        val queueA = PlayerPlaybackEventQueue(
            bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCaseA,
                session = PlaybackSessionRef(PlaybackSessionId("session-a")),
                ref = MediaRef(ServerId("server-1"), MediaId("ep-1")),
                trackSelectionRepository = NoopTrackSelectionRepository,
            ),
            scope = hostScopeA,
            expectedSessionEpoch = 1L,
        )
        val playerA = SnapshotReleaseMediaPlayer(
            snapshot = PlayerSessionSnapshot(
                sessionEpoch = 1L,
                playingObserved = true,
                latestPosition = 90.seconds,
            ),
        )

        var closeJobA: Job? = null
        val routeEffectA = launch(dispatcher) {
            try {
                CompletableDeferred<Unit>().await()
            } finally {
                closeJobA = cleanupPlayerRouteOnExit(
                    activePlayer = playerA,
                    closingQueue = queueA,
                    appLogger = null,
                    diagnosticScenario = null,
                    exitCleanupScope = hostScopeA,
                )
            }
        }
        advanceUntilIdle()
        routeEffectA.cancel()
        advanceUntilIdle()

        assertTrue(playerA.releaseCalled, "Native player release must finish immediately without waiting for network")
        val jobA = requireNotNull(closeJobA)
        assertFalse(jobA.isCompleted, "Close job should be suspended on stopGateA")
        assertEquals(listOf("progress:90s", "stopped:90s"), useCaseA.calls)

        stopGateA.complete(Unit)
        advanceUntilIdle()
        assertTrue(jobA.isCompleted)
        assertFalse(jobA.isCancelled, "Normal exit cleanup completion must not be marked cancelled")
        assertTrue(hostScopeA.isActive)
        hostScopeA.cancel()

        // Scenario B: Stalled closingQueue.close() is cancelled cleanly when hostScope closes.
        val hostScopeB = CoroutineScope(SupervisorJob() + dispatcher)
        val stopGateB = CompletableDeferred<Unit>()
        val useCaseB = FaultyPlaybackUseCase(onStop = {
            stopGateB.await()
            DomainResult.Success(Unit)
        })
        val queueB = PlayerPlaybackEventQueue(
            bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCaseB,
                session = PlaybackSessionRef(PlaybackSessionId("session-b")),
                ref = MediaRef(ServerId("server-1"), MediaId("ep-2")),
                trackSelectionRepository = NoopTrackSelectionRepository,
            ),
            scope = hostScopeB,
            expectedSessionEpoch = 2L,
        )
        val playerB = SnapshotReleaseMediaPlayer(
            snapshot = PlayerSessionSnapshot(
                sessionEpoch = 2L,
                playingObserved = true,
                latestPosition = 45.seconds,
            ),
        )

        val closeJobB = requireNotNull(
            cleanupPlayerRouteOnExit(
                activePlayer = playerB,
                closingQueue = queueB,
                appLogger = null,
                diagnosticScenario = null,
                exitCleanupScope = hostScopeB,
            ),
        )
        advanceUntilIdle()
        assertTrue(closeJobB.isActive, "Stalled close job should be active under hostScopeB")

        hostScopeB.cancel()
        advanceUntilIdle()
        assertTrue(closeJobB.isCancelled, "Cancelling exitCleanupScope must cancel stalled closingQueue.close()")

        // Verify queueB did not falsely mark itself closed after cancellation.
        stopGateB.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(queueB.close())
        assertEquals(2, useCaseB.calls.count { it == "stopped:45s" })

        // Scenario C: Unexpected runtime exception inside closingQueue.close() logs sanitized warning without cancelling hostScope.
        val hostScopeC = CoroutineScope(SupervisorJob() + dispatcher)
        val loggerC = RecordingLogger()
        val useCaseC = FaultyPlaybackUseCase(onStop = {
            throw IllegalStateException(sensitiveMessage)
        })
        val queueC = PlayerPlaybackEventQueue(
            bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCaseC,
                session = PlaybackSessionRef(PlaybackSessionId("session-c")),
                ref = MediaRef(ServerId("server-1"), MediaId("ep-3")),
                trackSelectionRepository = NoopTrackSelectionRepository,
            ),
            scope = hostScopeC,
            expectedSessionEpoch = 3L,
        )
        val playerC = SnapshotReleaseMediaPlayer(
            snapshot = PlayerSessionSnapshot(
                sessionEpoch = 3L,
                playingObserved = true,
                latestPosition = 15.seconds,
            ),
        )

        val closeJobC = requireNotNull(
            cleanupPlayerRouteOnExit(
                activePlayer = playerC,
                closingQueue = queueC,
                appLogger = loggerC,
                diagnosticScenario = null,
                exitCleanupScope = hostScopeC,
            ),
        )
        advanceUntilIdle()
        assertTrue(closeJobC.isCompleted)
        assertTrue(hostScopeC.isActive, "Exit cleanup failure must not cancel hostScope")
        val warning = loggerC.entries.single()
        assertEquals(LogLevel.Warning, warning.level)
        assertEquals(LogDomain.Playback, warning.context?.domain)
        assertTrue(warning.message.contains("IllegalStateException"))
        assertNoSensitiveLeak(loggerC)
        hostScopeC.cancel()
    }

    @Test
    fun standaloneExitCleanupWithoutHostScopeTimesOutStalledClose() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val stopGate = CompletableDeferred<Unit>()
        val useCase = FaultyPlaybackUseCase(onStop = {
            stopGate.await()
            DomainResult.Success(Unit)
        })
        val queue = PlayerPlaybackEventQueue(
            bridge = PlayerPlaybackEventBridge(
                playbackUseCase = useCase,
                session = PlaybackSessionRef(PlaybackSessionId("session-standalone")),
                ref = MediaRef(ServerId("server-1"), MediaId("ep-standalone")),
                trackSelectionRepository = NoopTrackSelectionRepository,
            ),
            scope = this,
            expectedSessionEpoch = 1L,
        )
        val player = SnapshotReleaseMediaPlayer(
            snapshot = PlayerSessionSnapshot(
                sessionEpoch = 1L,
                playingObserved = true,
                latestPosition = 30.seconds,
            ),
        )

        val closeJob = requireNotNull(
            cleanupPlayerRouteOnExit(
                activePlayer = player,
                closingQueue = queue,
                appLogger = null,
                diagnosticScenario = null,
                exitCleanupScope = null,
                standaloneCloseTimeout = 5.seconds,
                standaloneTimeoutContext = dispatcher,
            ),
        )

        runCurrent()
        assertTrue(closeJob.isActive, "Standalone close job should start active while waiting on stopGate")

        advanceTimeBy(4.seconds)
        runCurrent()
        assertTrue(closeJob.isActive, "Standalone close job should remain active before timeout")

        advanceTimeBy(2.seconds)
        runCurrent()
        assertTrue(closeJob.isCancelled, "Stalled standalone exit cleanup must cancel after timeout bound")
    }

    private object NoopTrackSelectionRepository : TrackSelectionRepository {
        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = DomainResult.Success(null)
        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> =
            DomainResult.Success(Unit)
        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = emptyFlow()
    }

    private class FaultyPlaybackUseCase(
        private val onStart: suspend () -> DomainResult<Unit> = { DomainResult.Success(Unit) },
        private val onProgress: suspend (Duration, Boolean) -> DomainResult<Unit> = { _, _ -> DomainResult.Success(Unit) },
        private val onStop: suspend () -> DomainResult<Unit> = { DomainResult.Success(Unit) },
    ) : PlaybackUseCase {
        val calls = mutableListOf<String>()

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> =
            DomainResult.Failure(DomainError.ExternalFailure("unused"))

        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> =
            DomainResult.Failure(DomainError.ExternalFailure("unused"))

        override suspend fun reportStarted(
            session: PlaybackSessionRef,
            position: Duration,
        ): DomainResult<Unit> {
            calls += "start:${position.inWholeSeconds}s"
            return onStart()
        }

        override suspend fun reportProgress(
            session: PlaybackSessionRef,
            position: Duration,
            reason: PlaybackProgressReason,
            isPaused: Boolean,
        ): DomainResult<Unit> {
            calls += "progress:${position.inWholeSeconds}s"
            return onProgress(position, isPaused)
        }

        override suspend fun reportStopped(
            session: PlaybackSessionRef,
            position: Duration,
        ): DomainResult<Unit> {
            calls += "stopped:${position.inWholeSeconds}s"
            return onStop()
        }

        override suspend fun reportCompleted(
            session: PlaybackSessionRef,
            position: Duration,
        ): DomainResult<Unit> {
            calls += "completed:${position.inWholeSeconds}s"
            return DomainResult.Success(Unit)
        }

        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> {
            calls += "close"
            return DomainResult.Success(Unit)
        }
    }

    private class CapabilityMediaPlayer :
        MediaPlayer by FakeMediaPlayer(),
        PlayerScreenshotSupport,
        PlayerStatsOverlayVisibilitySupport {
        val suppressedCalls = mutableListOf<Boolean>()

        override suspend fun captureScreenshot(): PlayerResult<PlayerScreenshot> =
            PlayerResult.Success(
                PlayerScreenshot(
                    width = 2,
                    height = 2,
                    pngBytes = byteArrayOf(1, 2, 3, 4),
                ),
            )

        override suspend fun setStatsOverlaySuppressed(suppressed: Boolean): PlayerResult<Unit> {
            suppressedCalls += suppressed
            return PlayerResult.Success(Unit)
        }
    }

    private class SnapshotReleaseMediaPlayer(
        private val snapshot: PlayerSessionSnapshot,
    ) : MediaPlayer by FakeMediaPlayer(), PlayerSessionSnapshotSupport {
        var releaseCalled = false

        override fun currentSessionSnapshot(): PlayerSessionSnapshot = snapshot

        override suspend fun release(): PlayerResult<Unit> {
            releaseCalled = true
            return PlayerResult.Success(Unit)
        }
    }

    private class FakePlayerEngineSettingsRepository : PlayerEngineSettingsRepository {
        var current = PlayerEngineSettings()
        private val flow = MutableStateFlow(current)

        override suspend fun getSettings(): PlayerEngineSettings = current

        override suspend fun setSettings(settings: PlayerEngineSettings) {
            current = settings
            flow.value = settings
        }

        override suspend fun updateSettings(
            transform: (PlayerEngineSettings) -> PlayerEngineSettings,
        ): PlayerEngineSettings {
            val next = transform(current)
            setSettings(next)
            return next
        }

        override fun observeSettings(): StateFlow<PlayerEngineSettings> = flow.asStateFlow()
    }
}

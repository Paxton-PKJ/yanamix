package me.paxton.yanamix.playback.session

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStartReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import me.paxton.yanamix.playback.testing.FakePlaybackReporter
import me.paxton.yanamix.playback.testing.FakePlaybackSessionIdFactory
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource

class PlaybackSessionManagerTest {
    @Test
    fun prepareCreatesLocalSessionWithoutStartReport() {
        val reporter = FakePlaybackReporter()
        val manager = manager()

        val prepared = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) })

        assertEquals(PlaybackSessionId("session-1"), prepared.ref.id)
        assertEquals(media(), prepared.media)
        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.progresses.size)
        assertEquals(0, reporter.stops.size)
        assertEquals(0, reporter.watchStates.size)
    }

    @Test
    fun startedEventReportsStartWithCurrentPosition() {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 42.seconds) })

        val start = reporter.starts.single()
        assertEquals(ServerId("server-1"), start.serverId)
        assertEquals(UserId("user-1"), start.userId)
        assertEquals(MediaId("media-1"), start.mediaId)
        assertEquals(42.seconds, start.position)
        assertEquals("play-session-1", start.playSessionId)
        assertEquals("media-source-1", start.mediaSourceId)
    }

    @Test
    fun repeatedStartedEventsReportStartOnce() {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 42.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 43.seconds) })

        assertEquals(listOf(42.seconds), reporter.starts.map { it.position })
    }

    @Test
    fun startedReportUsesResumePositionWhenCallerProvidesIt() {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(
            runSuspend {
                manager.prepare(
                    request(
                        reporter = reporter,
                        resumePosition = PlaybackPosition(position = 75.seconds, duration = 10.minutes),
                    )
                )
            }
        ).ref

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 75.seconds) })

        assertEquals(75.seconds, reporter.starts.single().position)
    }

    @Test
    fun progressReportsProgressAndUpdatesLastKnownPosition() {
        val reporter = FakePlaybackReporter()
        val clock = FakePlaybackReportClock()
        val manager = manager(clock = clock)
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 10.seconds) })

        clock.advance(10.seconds)
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(session, 30.seconds) })

        val progress = reporter.progresses.single()
        assertEquals(30.seconds, progress.position)
        assertEquals(10.minutes, progress.duration)
        assertEquals("play-session-1", progress.playSessionId)
        assertEquals("media-source-1", progress.mediaSourceId)
    }

    @Test
    fun periodicProgressBeforeMinimumIntervalUpdatesLastKnownPositionWithoutReporterCall() {
        val reporter = FakePlaybackReporter()
        val clock = FakePlaybackReportClock()
        val manager = manager(clock = clock)
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 5.seconds) })

        clock.advance(1.seconds)
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(session, 25.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.close(session) })

        assertEquals(0, reporter.progresses.size)
        assertEquals(25.seconds, reporter.stops.single().position)
    }

    @Test
    fun periodicProgressAfterMinimumIntervalReportsOnce() {
        val reporter = FakePlaybackReporter()
        val clock = FakePlaybackReportClock()
        val manager = manager(clock = clock)
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 0.seconds) })

        clock.advance(9.seconds)
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(session, 9.seconds) })
        clock.advance(1.seconds)
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(session, 10.seconds) })
        clock.advance(1.seconds)
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(session, 11.seconds) })

        assertEquals(listOf(10.seconds), reporter.progresses.map { it.position })
    }

    @Test
    fun checkpointProgressReportsImmediately() {
        val reporter = FakePlaybackReporter()
        val clock = FakePlaybackReportClock()
        val manager = manager(clock = clock)
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 0.seconds) })

        clock.advance(1.seconds)
        assertIs<DomainResult.Success<Unit>>(
            runSuspend {
                manager.reportProgress(
                    session,
                    1.seconds,
                    PlaybackProgressReportReason.Checkpoint,
                    isPaused = true,
                )
            }
        )

        val progress = reporter.progresses.single()
        assertEquals(1.seconds, progress.position)
        assertEquals(true, progress.isPaused)
    }

    @Test
    fun repeatedCheckpointProgressAtSamePositionReportsOnce() {
        val reporter = FakePlaybackReporter()
        val clock = FakePlaybackReportClock()
        val manager = manager(clock = clock)
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 0.seconds) })

        assertIs<DomainResult.Success<Unit>>(
            runSuspend {
                manager.reportProgress(
                    session,
                    1.seconds,
                    PlaybackProgressReportReason.Checkpoint,
                    isPaused = true,
                )
            }
        )
        assertIs<DomainResult.Success<Unit>>(
            runSuspend {
                manager.reportProgress(
                    session,
                    1.seconds,
                    PlaybackProgressReportReason.Checkpoint,
                    isPaused = true,
                )
            }
        )

        assertEquals(listOf(1.seconds), reporter.progresses.map { it.position })
    }

    @Test
    fun completedStopsStartedSessionWithoutWatchStateWrite() {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 10.seconds) })

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportCompleted(session, 10.minutes) })

        val stop = reporter.stops.single()
        assertEquals(10.minutes, stop.position)
        assertEquals(10.minutes, stop.duration)
        assertEquals("play-session-1", stop.playSessionId)
        assertEquals("media-source-1", stop.mediaSourceId)
        assertEquals(0, reporter.watchStates.size)
    }

    @Test
    fun stoppedStopsStartedSession() {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 5.seconds) })

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStopped(session, 45.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStopped(session, 45.seconds) })

        assertEquals(45.seconds, reporter.stops.single().position)
    }

    @Test
    fun closingUnstartedSessionDoesNotReportStartOrStop() {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.close(session) })

        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun closeStartedSessionReportsStopWithLastKnownPosition() {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 5.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(session, 50.seconds) })

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.close(session) })

        assertEquals(50.seconds, reporter.stops.single().position)
    }

    @Test
    fun unstartedPreparedSessionCanBeClearedAfterPlayerFailsBeforeStarted() {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStopped(session, 0.seconds) })

        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun newPrepareStopsPreviousStartedSession() {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val first = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(first, 10.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(first, 64.seconds) })

        val second = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-2"), reporter = reporter)) }).ref

        assertEquals(PlaybackSessionId("session-2"), second.id)
        assertEquals(64.seconds, reporter.stops.single().position)
        assertEquals(MediaId("media-1"), reporter.stops.single().mediaId)
    }

    /**
     * 替换会话时旧会话 stop 一直失败（如 token 已撤销）：新 prepare 不得被它阻断。修复前 manager 只在 stop
     * 成功时清空旧会话，失败直接返回，于是此后每次 prepare 都重试同一个必败的 stop，单例进程内永远无法再播放。
     */
    @Test
    fun stopFailureWhileReplacingDoesNotBlockLaterSessions() {
        val reporter = FakePlaybackReporter(
            stopResult = DatasourceResult.Failure(DatasourceError.InvalidSession("token revoked")),
        )
        val manager = manager()
        val first = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(first, 10.seconds) })

        val second = runSuspend { manager.prepare(request(ref = mediaRef("media-2"), reporter = reporter)) }
        val third = runSuspend { manager.prepare(request(ref = mediaRef("media-3"), reporter = reporter)) }

        val secondSession = assertIs<DomainResult.Success<PreparedPlaybackSession>>(
            second,
            "stop 失败不得阻断替换后的 prepare",
        ).value
        val thirdSession = assertIs<DomainResult.Success<PreparedPlaybackSession>>(
            third,
            "之后的 prepare 也不得被旧会话卡住",
        ).value
        assertEquals(listOf(MediaId("media-1")), reporter.stops.map { it.mediaId }, "旧会话只尝试 stop 一次")
        // 失败不静默：替换时的 stop 失败随新会话交回调用方；第三次替换的是未 started 的第二个会话，无失败。
        assertIs<PlaybackError.AuthenticationExpired>(secondSession.replacedSessionStopFailure)
        assertEquals(null, thirdSession.replacedSessionStopFailure)
    }

    /** 显式 close 失败仍保留会话：下一次替换会再尝试一次 stop（失败后才丢弃），不在 close 处静默丢上报。 */
    @Test
    fun failedCloseKeepsSessionSoTheNextReplacementRetriesStopOnce() {
        val reporter = FakePlaybackReporter(
            stopResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("offline", cause = "offline")),
        )
        val manager = manager()
        val first = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(first, 10.seconds) })

        assertIs<DomainResult.Failure>(runSuspend { manager.close(first) })
        reporter.stopResult = DatasourceResult.Success(Unit)
        val next = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-2"), reporter = reporter)) })

        assertEquals(2, reporter.stops.size, "close 失败后下一次替换再 stop 一次")
        assertEquals(null, next.replacedSessionStopFailure)
    }

    @Test
    fun newPrepareClosesPreviousUnstartedSessionWithoutStop() {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) })

        assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-2"), reporter = reporter)) })

        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun missingSessionReturnsTypedError() {
        val result = runSuspend { manager().reportProgress(PlaybackSessionRef(PlaybackSessionId("missing")), 1.seconds) }

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.MissingSession>(failure.error)
    }

    @Test
    fun missingReporterReturnsTypedError() {
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = null)) }).ref

        val result = runSuspend { manager.reportStarted(session, 1.seconds) }

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ReporterUnsupported>(failure.error)
    }

    @Test
    fun reporterNetworkFailureIsExposed() {
        val reporter = FakePlaybackReporter(
            progressResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("network failed", cause = "offline")),
        )
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 1.seconds) })

        val result = runSuspend { manager.reportProgress(session, 2.seconds, PlaybackProgressReportReason.Checkpoint) }

        val failure = assertIs<DomainResult.Failure>(result)
        val error = assertIs<PlaybackError.NetworkFailure>(failure.error)
        assertEquals("offline", error.cause)
    }

    @Test
    fun reporterResponseFailureIsExposed() {
        val reporter = FakePlaybackReporter(
            stopResult = DatasourceResult.Failure(DatasourceError.ResponseFailure("server error", statusCode = 500)),
        )
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 1.seconds) })

        val result = runSuspend { manager.reportCompleted(session, 2.seconds) }

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ResponseFailure>(failure.error)
    }

    @Test
    fun reporterAuthenticationFailureIsExposed() {
        val reporter = FakePlaybackReporter(
            startResult = DatasourceResult.Failure(DatasourceError.InvalidSession("expired")),
        )
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref

        val result = runSuspend { manager.reportStarted(session, 1.seconds) }

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.AuthenticationExpired>(failure.error)
    }

    @Test
    fun failedStartThenStopExposesTheStartFailureInsteadOfReportingSuccess() {
        val reporter = FakePlaybackReporter(
            startResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("offline", cause = "offline")),
        )
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref

        assertIs<DomainResult.Failure>(runSuspend { manager.reportStarted(session, 1.seconds) })
        val result = runSuspend { manager.reportStopped(session, 2.seconds) }

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.NetworkFailure>(failure.error)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun localProgressSinkAcceptsProgressWithoutASecondNetworkRequest() {
        val reporter = FakePlaybackReporter()
        val reports = mutableListOf<PlaybackProgressReport>()
        val clock = FakePlaybackReportClock()
        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            reportClock = clock,
            progressSink = PlaybackProgressSink { report ->
                reports += report
                DomainResult.Success(Unit)
            },
        )
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 1.seconds) })
        clock.advance(10.seconds)

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(session, 2.seconds) })

        assertEquals(listOf(2.seconds), reports.map { it.position })
        assertEquals(0, reporter.progresses.size)
    }

    @Test
    fun stopSinkQueuesCompletedStoppedCloseAndReplacementWithoutDirectReportStop() {
        val reporter = FakePlaybackReporter()
        val stops = mutableListOf<PlaybackStopReport>()
        val bus = RecordingDataChangeBus()
        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            stopSink = PlaybackStopSink { report ->
                stops += report
                DomainResult.Success(Unit)
            },
            dataChangeBus = bus,
        )

        val completedSession = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-completed"), reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(completedSession, 5.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportCompleted(completedSession, 10.minutes) })
        // Already closed: repeating stop is a no-op and does not enqueue a second stop.
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportCompleted(completedSession, 10.minutes) })

        val stoppedSession = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-stopped"), reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(stoppedSession, 10.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStopped(stoppedSession, 95.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.close(stoppedSession) })

        val closedSession = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-closed"), reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(closedSession, 15.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(closedSession, 45.seconds, PlaybackProgressReportReason.Checkpoint) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.close(closedSession) })

        val replacedSession = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-replaced"), reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(replacedSession, 20.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(replacedSession, 120.seconds, PlaybackProgressReportReason.Checkpoint) })
        val next = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-next"), reporter = reporter)) })
        assertEquals(null, next.replacedSessionStopFailure)

        assertEquals(0, reporter.stops.size)
        assertEquals(
            listOf(
                MediaId("media-completed") to 10.minutes,
                MediaId("media-stopped") to 95.seconds,
                MediaId("media-closed") to 45.seconds,
                MediaId("media-replaced") to 120.seconds,
            ),
            stops.map { it.mediaId to it.position },
        )
        assertEquals(
            listOf<DataChangeEvent>(
                DataChangeEvent.PlaybackProgressChanged(mediaRef("media-completed")),
                DataChangeEvent.PlaybackProgressChanged(mediaRef("media-stopped")),
                DataChangeEvent.PlaybackProgressChanged(mediaRef("media-closed")),
                DataChangeEvent.PlaybackProgressChanged(mediaRef("media-replaced")),
            ),
            bus.emitted,
        )
    }

    @Test
    fun prepareRevalidatesAfterCloseForReplacementSuspension() {
        var resumeStop: (() -> Unit)? = null
        val stops = mutableListOf<PlaybackStopReport>()
        val reporter = object : DatasourcePlaybackReporter {
            override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> {
                if (report.mediaId == MediaId("media-1")) {
                    suspendCoroutine<Unit> { continuation ->
                        resumeStop = { continuation.resume(Unit) }
                    }
                }
                stops += report
                return DatasourceResult.Success(Unit)
            }
            override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        }
        val manager = manager()
        val first = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-1"), reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(first, 10.seconds) })

        var sessionValid = true
        var secondOutcome: Result<DomainResult<PreparedPlaybackSession>>? = null
        val secondBlock: suspend () -> DomainResult<PreparedPlaybackSession> = {
            manager.prepare(
                request(ref = mediaRef("media-2"), reporter = reporter).copy(
                    validateBeforeInstall = {
                        if (sessionValid) null else PlaybackError.AuthenticationExpired("switched")
                    },
                ),
            )
        }
        secondBlock.startCoroutine(
            object : Continuation<DomainResult<PreparedPlaybackSession>> {
                override val context = EmptyCoroutineContext
                override fun resumeWith(result: Result<DomainResult<PreparedPlaybackSession>>) {
                    secondOutcome = result
                }
            },
        )
        assertNotNull(resumeStop, "prepare must suspend inside closeForReplacement(first)")
        assertNull(secondOutcome)

        // Account becomes invalid while closeForReplacement(first) is suspended.
        sessionValid = false
        resumeStop.invoke()

        val secondFailure = assertIs<DomainResult.Failure>(assertNotNull(secondOutcome).getOrThrow())
        assertIs<PlaybackError.AuthenticationExpired>(secondFailure.error)
        assertEquals(listOf(MediaId("media-1")), stops.map { it.mediaId })
    }

    @Test
    fun newerPrepareDuringCloseForReplacementDoesNotWaitAndPreventsStaleInstall() {
        var resumeStop: (() -> Unit)? = null
        val stops = mutableListOf<PlaybackStopReport>()
        val reporter = object : DatasourcePlaybackReporter {
            override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> {
                if (report.mediaId == MediaId("media-1")) {
                    suspendCoroutine<Unit> { continuation ->
                        resumeStop = { continuation.resume(Unit) }
                    }
                }
                stops += report
                return DatasourceResult.Success(Unit)
            }
            override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        }
        val manager = manager()
        val first = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-1"), reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(first, 10.seconds) })

        var staleOutcome: Result<DomainResult<PreparedPlaybackSession>>? = null
        val staleBlock: suspend () -> DomainResult<PreparedPlaybackSession> = {
            manager.prepare(request(ref = mediaRef("media-2"), reporter = reporter))
        }
        staleBlock.startCoroutine(
            object : Continuation<DomainResult<PreparedPlaybackSession>> {
                override val context = EmptyCoroutineContext
                override fun resumeWith(result: Result<DomainResult<PreparedPlaybackSession>>) {
                    staleOutcome = result
                }
            },
        )
        assertNotNull(resumeStop, "stale prepare must suspend inside closeForReplacement(first)")
        assertNull(staleOutcome)

        // Newer prepare arrives while stale prepare is suspended in closeForReplacement(first):
        // it must complete synchronously without blocking on stale's remote stop.
        val newer = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-3"), reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(newer, 20.seconds) })

        resumeStop.invoke()
        val staleFailure = assertIs<DomainResult.Failure>(assertNotNull(staleOutcome).getOrThrow())
        assertIs<PlaybackError.MissingSession>(staleFailure.error)
        assertEquals(listOf(MediaId("media-1")), stops.map { it.mediaId })

        // Newer session must still be active and able to complete.
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportCompleted(newer, 9.minutes) })
        assertEquals(listOf(MediaId("media-1"), MediaId("media-3")), stops.map { it.mediaId })
    }

    @Test
    fun prepareDuringInFlightExplicitStopDoesNotDoubleStopOrStallNewSession() {
        var resumeFirstStop: (() -> Unit)? = null
        val stops = mutableListOf<PlaybackStopReport>()
        var stopCalls = 0
        val reporter = object : DatasourcePlaybackReporter {
            override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> {
                stopCalls += 1
                if (stopCalls == 1) {
                    suspendCoroutine<Unit> { continuation ->
                        resumeFirstStop = { continuation.resume(Unit) }
                    }
                }
                stops += report
                return DatasourceResult.Success(Unit)
            }
            override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        }
        val manager = manager()
        val first = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-1"), reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(first, 10.seconds) })

        var explicitStopOutcome: Result<DomainResult<Unit>>? = null
        val stopBlock: suspend () -> DomainResult<Unit> = {
            manager.reportStopped(first, 90.seconds)
        }
        stopBlock.startCoroutine(
            object : Continuation<DomainResult<Unit>> {
                override val context = EmptyCoroutineContext
                override fun resumeWith(result: Result<DomainResult<Unit>>) {
                    explicitStopOutcome = result
                }
            },
        )
        assertNotNull(resumeFirstStop, "explicit reportStopped must suspend in reporter.reportStop")
        assertNull(explicitStopOutcome)

        // New prepare arrives while explicit stop is in flight: must complete without waiting and
        // without calling closeForReplacement on first.
        val second = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-2"), reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(second, 5.seconds) })

        resumeFirstStop.invoke()
        assertIs<DomainResult.Success<Unit>>(assertNotNull(explicitStopOutcome).getOrThrow())

        val firstStops = stops.filter { it.mediaId == MediaId("media-1") }.map { it.position }
        assertEquals(listOf(90.seconds), firstStops)
    }

    private fun manager(clock: FakePlaybackReportClock = FakePlaybackReportClock()): DefaultPlaybackSessionManager {
        val sessionIds = FakePlaybackSessionIdFactory()
        return DefaultPlaybackSessionManager(
            sessionIdFactory = sessionIds::nextId,
            reportClock = clock,
        )
    }

    private fun request(
        ref: MediaRef = mediaRef("media-1"),
        reporter: DatasourcePlaybackReporter?,
        resumePosition: PlaybackPosition? = null,
    ): PlaybackSessionPrepareRequest = PlaybackSessionPrepareRequest(
        ref = ref,
        userId = UserId("user-1"),
        media = media(ref.mediaId.value),
        reporter = reporter,
        playSessionId = "play-session-1",
        mediaSourceId = "media-source-1",
        resumePosition = resumePosition,
    )

    private fun media(id: String = "media-1"): PlayerMedia = PlayerMedia(
        id = id,
        duration = 10.minutes,
        sources = listOf(
            PlayerMediaSource(
                id = "source-1",
                uri = "https://media.example.invalid/$id.mp4",
            )
        ),
    )

    private fun mediaRef(mediaId: String): MediaRef = MediaRef(ServerId("server-1"), MediaId(mediaId))

    private fun <T> assertSuccess(result: DomainResult<T>): T = assertIs<DomainResult.Success<T>>(result).value

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(
            object : Continuation<T> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(result: Result<T>) {
                    outcome = result
                }
            },
        )
        return outcome!!.getOrThrow()
    }

    private class FakePlaybackReportClock : PlaybackReportClock {
        private var current: Duration = Duration.ZERO

        override fun now(): Duration = current

        fun advance(duration: Duration) {
            current += duration
        }
    }

    private class RecordingDataChangeBus : DataChangeBus {
        private val flow = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 16)
        override val events: SharedFlow<DataChangeEvent> = flow.asSharedFlow()
        val emitted = mutableListOf<DataChangeEvent>()

        override fun emit(event: DataChangeEvent) {
            emitted += event
            flow.tryEmit(event)
        }
    }

}

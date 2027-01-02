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
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
import me.paxton.yanamix.playback.testing.FakePlaybackReporter
import me.paxton.yanamix.playback.testing.FakePlaybackSessionIdFactory
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource

class PlaybackSessionManagerTest {
    @Test
    fun prepareCreatesLocalSessionWithoutStartReport() = runTest {
        val reporter = FakePlaybackReporter()
        val manager = manager()

        val prepared = assertSuccess(manager.prepare(request(reporter = reporter)))

        assertEquals(PlaybackSessionId("session-1"), prepared.ref.id)
        assertEquals(media(), prepared.media)
        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.progresses.size)
        assertEquals(0, reporter.stops.size)
        assertEquals(0, reporter.watchStates.size)
    }

    @Test
    fun startedEventReportsStartWithCurrentPosition() = runTest {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref

        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 42.seconds))

        val start = reporter.starts.single()
        assertEquals(ServerId("server-1"), start.serverId)
        assertEquals(UserId("user-1"), start.userId)
        assertEquals(MediaId("media-1"), start.mediaId)
        assertEquals(42.seconds, start.position)
        assertEquals("play-session-1", start.playSessionId)
        assertEquals("media-source-1", start.mediaSourceId)
    }

    @Test
    fun repeatedStartedEventsReportStartOnce() = runTest {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref

        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 42.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 43.seconds))

        assertEquals(listOf(42.seconds), reporter.starts.map { it.position })
    }

    @Test
    fun startedReportUsesResumePositionWhenCallerProvidesIt() = runTest {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(
            manager.prepare(
                request(
                    reporter = reporter,
                    resumePosition = PlaybackPosition(position = 75.seconds, duration = 10.minutes),
                )
            )
        ).ref

        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 75.seconds))

        assertEquals(75.seconds, reporter.starts.single().position)
    }

    @Test
    fun progressReportsProgressAndUpdatesLastKnownPosition() = runTest {
        val reporter = FakePlaybackReporter()
        val clock = FakePlaybackReportClock()
        val manager = manager(clock = clock)
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 10.seconds))

        clock.advance(10.seconds)
        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(session, 30.seconds))

        val progress = reporter.progresses.single()
        assertEquals(30.seconds, progress.position)
        assertEquals(10.minutes, progress.duration)
        assertEquals("play-session-1", progress.playSessionId)
        assertEquals("media-source-1", progress.mediaSourceId)
    }

    @Test
    fun periodicProgressBeforeMinimumIntervalUpdatesLastKnownPositionWithoutReporterCall() = runTest {
        val reporter = FakePlaybackReporter()
        val clock = FakePlaybackReportClock()
        val manager = manager(clock = clock)
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 5.seconds))

        clock.advance(1.seconds)
        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(session, 25.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.close(session))

        assertEquals(0, reporter.progresses.size)
        assertEquals(25.seconds, reporter.stops.single().position)
    }

    @Test
    fun periodicProgressAfterMinimumIntervalReportsOnce() = runTest {
        val reporter = FakePlaybackReporter()
        val clock = FakePlaybackReportClock()
        val manager = manager(clock = clock)
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 0.seconds))

        clock.advance(9.seconds)
        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(session, 9.seconds))
        clock.advance(1.seconds)
        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(session, 10.seconds))
        clock.advance(1.seconds)
        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(session, 11.seconds))

        assertEquals(listOf(10.seconds), reporter.progresses.map { it.position })
    }

    @Test
    fun checkpointProgressReportsImmediately() = runTest {
        val reporter = FakePlaybackReporter()
        val clock = FakePlaybackReportClock()
        val manager = manager(clock = clock)
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 0.seconds))

        clock.advance(1.seconds)
        assertIs<DomainResult.Success<Unit>>(
            manager.reportProgress(
                session,
                1.seconds,
                PlaybackProgressReportReason.Checkpoint,
                isPaused = true,
            )
        )

        val progress = reporter.progresses.single()
        assertEquals(1.seconds, progress.position)
        assertEquals(true, progress.isPaused)
    }

    @Test
    fun repeatedCheckpointProgressAtSamePositionReportsOnce() = runTest {
        val reporter = FakePlaybackReporter()
        val clock = FakePlaybackReportClock()
        val manager = manager(clock = clock)
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 0.seconds))

        assertIs<DomainResult.Success<Unit>>(
            manager.reportProgress(
                session,
                1.seconds,
                PlaybackProgressReportReason.Checkpoint,
                isPaused = true,
            )
        )
        assertIs<DomainResult.Success<Unit>>(
            manager.reportProgress(
                session,
                1.seconds,
                PlaybackProgressReportReason.Checkpoint,
                isPaused = true,
            )
        )

        assertEquals(listOf(1.seconds), reporter.progresses.map { it.position })
    }

    @Test
    fun completedStopsStartedSessionWithoutWatchStateWrite() = runTest {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 10.seconds))

        assertIs<DomainResult.Success<Unit>>(manager.reportCompleted(session, 10.minutes))

        val stop = reporter.stops.single()
        assertEquals(10.minutes, stop.position)
        assertEquals(10.minutes, stop.duration)
        assertEquals("play-session-1", stop.playSessionId)
        assertEquals("media-source-1", stop.mediaSourceId)
        assertEquals(0, reporter.watchStates.size)
    }

    @Test
    fun stoppedStopsStartedSession() = runTest {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 5.seconds))

        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(session, 45.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(session, 45.seconds))

        assertEquals(45.seconds, reporter.stops.single().position)
    }

    @Test
    fun closingUnstartedSessionDoesNotReportStartOrStop() = runTest {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref

        assertIs<DomainResult.Success<Unit>>(manager.close(session))

        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun closeStartedSessionReportsStopWithLastKnownPosition() = runTest {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 5.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(session, 50.seconds))

        assertIs<DomainResult.Success<Unit>>(manager.close(session))

        assertEquals(50.seconds, reporter.stops.single().position)
    }

    @Test
    fun unstartedPreparedSessionCanBeClearedAfterPlayerFailsBeforeStarted() = runTest {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref

        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(session, 0.seconds))

        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun newPrepareStopsPreviousStartedSession() = runTest {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        val first = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(first, 10.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(first, 64.seconds))

        val second = assertSuccess(manager.prepare(request(ref = mediaRef("media-2"), reporter = reporter))).ref

        assertEquals(PlaybackSessionId("session-2"), second.id)
        assertEquals(64.seconds, reporter.stops.single().position)
        assertEquals(MediaId("media-1"), reporter.stops.single().mediaId)
    }

    /**
     * 替换会话时旧会话 stop 一直失败（如 token 已撤销）：新 prepare 不得被它阻断。修复前 manager 只在 stop
     * 成功时清空旧会话，失败直接返回，于是此后每次 prepare 都重试同一个必败的 stop，单例进程内永远无法再播放。
     */
    @Test
    fun stopFailureWhileReplacingDoesNotBlockLaterSessions() = runTest {
        val reporter = FakePlaybackReporter(
            stopResult = DatasourceResult.Failure(DatasourceError.InvalidSession("token revoked")),
        )
        val manager = manager()
        val first = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(first, 10.seconds))

        val second = manager.prepare(request(ref = mediaRef("media-2"), reporter = reporter))
        val third = manager.prepare(request(ref = mediaRef("media-3"), reporter = reporter))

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
    fun failedCloseKeepsSessionSoTheNextReplacementRetriesStopOnce() = runTest {
        val reporter = FakePlaybackReporter(
            stopResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("offline", cause = "offline")),
        )
        val manager = manager()
        val first = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(first, 10.seconds))

        assertIs<DomainResult.Failure>(manager.close(first))
        reporter.stopResult = DatasourceResult.Success(Unit)
        val next = assertSuccess(manager.prepare(request(ref = mediaRef("media-2"), reporter = reporter)))

        assertEquals(2, reporter.stops.size, "close 失败后下一次替换再 stop 一次")
        assertEquals(null, next.replacedSessionStopFailure)
    }

    @Test
    fun newPrepareClosesPreviousUnstartedSessionWithoutStop() = runTest {
        val reporter = FakePlaybackReporter()
        val manager = manager()
        assertSuccess(manager.prepare(request(reporter = reporter)))

        assertSuccess(manager.prepare(request(ref = mediaRef("media-2"), reporter = reporter)))

        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun missingSessionReturnsTypedError() = runTest {
        val result = manager().reportProgress(PlaybackSessionRef(PlaybackSessionId("missing")), 1.seconds)

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.MissingSession>(failure.error)
    }

    @Test
    fun missingReporterReturnsTypedError() = runTest {
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = null))).ref

        val result = manager.reportStarted(session, 1.seconds)

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ReporterUnsupported>(failure.error)
    }

    @Test
    fun reporterNetworkFailureIsExposed() = runTest {
        val reporter = FakePlaybackReporter(
            progressResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("network failed", cause = "offline")),
        )
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 1.seconds))

        val result = manager.reportProgress(session, 2.seconds, PlaybackProgressReportReason.Checkpoint)

        val failure = assertIs<DomainResult.Failure>(result)
        val error = assertIs<PlaybackError.NetworkFailure>(failure.error)
        assertEquals("offline", error.cause)
    }

    @Test
    fun reporterResponseFailureIsExposed() = runTest {
        val reporter = FakePlaybackReporter(
            stopResult = DatasourceResult.Failure(DatasourceError.ResponseFailure("server error", statusCode = 500)),
        )
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 1.seconds))

        val result = manager.reportCompleted(session, 2.seconds)

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ResponseFailure>(failure.error)
    }

    @Test
    fun reporterAuthenticationFailureIsExposed() = runTest {
        val reporter = FakePlaybackReporter(
            startResult = DatasourceResult.Failure(DatasourceError.InvalidSession("expired")),
        )
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref

        val result = manager.reportStarted(session, 1.seconds)

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.AuthenticationExpired>(failure.error)
    }

    @Test
    fun failedStartThenStopExposesTheStartFailureInsteadOfReportingSuccess() = runTest {
        val reporter = FakePlaybackReporter(
            startResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("offline", cause = "offline")),
        )
        val manager = manager()
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref

        assertIs<DomainResult.Failure>(manager.reportStarted(session, 1.seconds))
        val result = manager.reportStopped(session, 2.seconds)

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.NetworkFailure>(failure.error)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun localProgressSinkAcceptsProgressWithoutASecondNetworkRequest() = runTest {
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
        val session = assertSuccess(manager.prepare(request(reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 1.seconds))
        clock.advance(10.seconds)

        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(session, 2.seconds))

        assertEquals(listOf(2.seconds), reports.map { it.position })
        assertEquals(0, reporter.progresses.size)
    }

    @Test
    fun localStopSinkEnqueuesStopForStoppedCompletedCloseAndReplacementAndAwaitsConfirmationOnlyOnCompleted() = runTest {
        val reporter = FakePlaybackReporter()
        val stops = mutableListOf<Pair<PlaybackStopReport, String?>>()
        val awaitedReceipts = mutableListOf<PlaybackStopReceipt>()
        val recordedEvents = mutableListOf<DataChangeEvent>()
        val bus = object : DataChangeBus {
            override val events = kotlinx.coroutines.flow.MutableSharedFlow<DataChangeEvent>()
            override fun emit(event: DataChangeEvent) {
                recordedEvents += event
            }
        }
        var nextOpId = 1L
        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    stops += report to clientPlaybackSessionId
                    return DomainResult.Success(
                        PlaybackStopReceipt(
                            operationId = nextOpId++,
                            serverId = report.serverId,
                            userId = report.userId,
                            clientPlaybackSessionId = clientPlaybackSessionId,
                        ),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> {
                    awaitedReceipts += receipt
                    return DomainResult.Success(Unit)
                }
            },
            dataChangeBus = bus,
        )

        // reportStopped: persist = Yes, wait = No
        val s1 = assertSuccess(manager.prepare(request(ref = mediaRef("m1"), reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s1, 5.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(s1, 45.seconds))
        // Duplicate stop after close succeeds without enqueuing a second time (lastClosedSessionRef recorded).
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(s1, 45.seconds))

        // reportCompleted: persist = Yes, wait = Yes
        val s2 = assertSuccess(manager.prepare(request(ref = mediaRef("m2"), reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s2, 10.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportCompleted(s2, 10.minutes))

        // close: persist = Yes, wait = No
        val s3 = assertSuccess(manager.prepare(request(ref = mediaRef("m3"), reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s3, 10.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(s3, 55.seconds, PlaybackProgressReportReason.Checkpoint))
        assertIs<DomainResult.Success<Unit>>(manager.close(s3))

        // session replacement: persist = Yes, wait = No
        val s4 = assertSuccess(manager.prepare(request(ref = mediaRef("m4"), reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s4, 10.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(s4, 70.seconds, PlaybackProgressReportReason.Checkpoint))
        val s5 = assertSuccess(manager.prepare(request(ref = mediaRef("m5"), reporter = reporter)))

        assertEquals(null, s5.replacedSessionStopFailure)
        assertEquals(0, reporter.stops.size)
        assertEquals(
            listOf(
                MediaId("m1") to 45.seconds,
                MediaId("m2") to 10.minutes,
                MediaId("m3") to 55.seconds,
                MediaId("m4") to 70.seconds,
            ),
            stops.map { (report, _) -> report.mediaId to report.position },
        )
        // Only natural completion (m2, opId = 2) awaits server confirmation.
        assertEquals(listOf(2L), awaitedReceipts.map { it.operationId })
        assertEquals(stops[1].second, awaitedReceipts.single().clientPlaybackSessionId)
        // Client playback session IDs are non-blank, unique per session, and never replace Emby playSessionId.
        assertEquals(4, stops.mapNotNull { it.second }.toSet().size)
        assertEquals(listOf("play-session-1", "play-session-1", "play-session-1", "play-session-1"), stops.map { it.first.playSessionId })
        // Queue mode: local enqueue drives local effective projection only; remote reconciliation
        // event is emitted by PendingOperationSynchronizer after completeStop commits.
        assertEquals(emptyList(), recordedEvents)
    }

    @Test
    fun directReporterPathStillEmitsPlaybackProgressChangedWithoutStopSink() = runTest {
        val reporter = FakePlaybackReporter()
        val recordedEvents = mutableListOf<DataChangeEvent>()
        val bus = object : DataChangeBus {
            override val events = kotlinx.coroutines.flow.MutableSharedFlow<DataChangeEvent>()
            override fun emit(event: DataChangeEvent) {
                recordedEvents += event
            }
        }
        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            dataChangeBus = bus,
        )

        val s1 = assertSuccess(manager.prepare(request(ref = mediaRef("d1"), reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s1, 5.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(s1, 45.seconds))

        val s2 = assertSuccess(manager.prepare(request(ref = mediaRef("d2"), reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s2, 5.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportCompleted(s2, 10.minutes))

        assertEquals<List<DataChangeEvent>>(
            listOf(
                DataChangeEvent.PlaybackProgressChanged(mediaRef("d1")),
                DataChangeEvent.PlaybackProgressChanged(mediaRef("d2")),
            ),
            recordedEvents,
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun episodeSwitchAndCloseWhileAwaitingStopConfirmationEndWaitPreserveProgressAndKeepNewSessionIntact() = runTest {
        val reporter = FakePlaybackReporter()
        val stops = mutableListOf<PlaybackStopReport>()
        val awaitEntered = CompletableDeferred<Unit>()
        val awaitGate = CompletableDeferred<DomainResult<Unit>>()
        var nextOpId = 1L
        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    stops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(nextOpId++, report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> {
                    awaitEntered.complete(Unit)
                    return awaitGate.await()
                }
            },
        )

        val s1 = assertSuccess(manager.prepare(request(ref = mediaRef("ep1"), reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s1, 5.seconds))

        val completedJob = async { manager.reportCompleted(s1, 10.minutes) }
        awaitEntered.await()

        // Final progress was already durably persisted before confirmation wait began.
        assertEquals(listOf(MediaId("ep1") to 10.minutes), stops.map { it.mediaId to it.position })

        // User manually switches to ep2 while ep1 is still awaiting server confirmation.
        val s2 = assertSuccess(manager.prepare(request(ref = mediaRef("ep2"), reporter = reporter))).ref
        runCurrent()

        // Old session wait must end immediately (not hang waiting for awaitGate) and return Failure.
        assertTrue(completedJob.isCompleted, "Old session confirmation wait should end when replaced by ep2")
        assertIs<DomainResult.Failure>(completedJob.await())

        // New session ep2 must remain active and unaffected by ep1's completion/cancellation.
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s2, 0.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(s2, 30.seconds))
        assertEquals(
            listOf(MediaId("ep1") to 10.minutes, MediaId("ep2") to 30.seconds),
            stops.map { it.mediaId to it.position },
        )

        // Exit case: close(s3) while reportCompleted(s3) is awaiting confirmation ends wait without duplicating stop.
        val exitAwaitEntered = CompletableDeferred<Unit>()
        val exitAwaitGate = CompletableDeferred<DomainResult<Unit>>()
        val exitStops = mutableListOf<PlaybackStopReport>()
        val exitManager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    exitStops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(99L, report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> {
                    exitAwaitEntered.complete(Unit)
                    return exitAwaitGate.await()
                }
            },
        )
        val s3 = assertSuccess(exitManager.prepare(request(ref = mediaRef("ep3"), reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(exitManager.reportStarted(s3, 1.seconds))
        val exitCompletedJob = async { exitManager.reportCompleted(s3, 10.minutes) }
        exitAwaitEntered.await()

        assertIs<DomainResult.Success<Unit>>(exitManager.close(s3))
        runCurrent()
        assertTrue(exitCompletedJob.isCompleted, "close() during wait must end confirmation wait immediately")
        assertIs<DomainResult.Failure>(exitCompletedJob.await())
        assertEquals(listOf(MediaId("ep3") to 10.minutes), exitStops.map { it.mediaId to it.position })
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun closeAndEpisodeSwitchWhileReportCompletedEnqueueIsInFlightCommitSingleFinalStopWithoutEnteringWait() = runTest {
        val reporter = FakePlaybackReporter()

        // Case 1: close() arrives while reportCompleted's local stopSink.enqueue is still in flight.
        val closeEnqueueEntered = CompletableDeferred<Unit>()
        val closeEnqueueGate = CompletableDeferred<Unit>()
        val closeStops = mutableListOf<PlaybackStopReport>()
        var closeAwaitCalls = 0
        val closeManager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    closeStops += report
                    if (closeStops.size == 1) {
                        closeEnqueueEntered.complete(Unit)
                        closeEnqueueGate.await()
                    }
                    return DomainResult.Success(
                        PlaybackStopReceipt(10L, report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> {
                    closeAwaitCalls++
                    return CompletableDeferred<DomainResult<Unit>>().await()
                }
            },
        )
        val s1 = assertSuccess(closeManager.prepare(request(ref = mediaRef("ep-close"), reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(closeManager.reportStarted(s1, 2.minutes))

        val completedBeforeClose = async { closeManager.reportCompleted(s1, 10.minutes) }
        closeEnqueueEntered.await()

        val closeJob = async { closeManager.close(s1) }
        runCurrent()

        // Release the local enqueue gate; close() must NOT enqueue a duplicate stop with old position 2m,
        // and reportCompleted must NOT enter awaitConfirmation after close().
        closeEnqueueGate.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(closeJob.await())
        assertIs<DomainResult.Failure>(completedBeforeClose.await())
        assertEquals(listOf(MediaId("ep-close") to 10.minutes), closeStops.map { it.mediaId to it.position })
        assertEquals(0, closeAwaitCalls, "Stale receipt must not enter remote confirmation wait after close()")

        // Case 2: prepare(ep2) (episode switch) arrives while reportCompleted(ep1)'s local enqueue is still in flight.
        val switchEnqueueEntered = CompletableDeferred<Unit>()
        val switchEnqueueGate = CompletableDeferred<Unit>()
        val switchStops = mutableListOf<PlaybackStopReport>()
        var switchAwaitCalls = 0
        var nextOpId = 20L
        val switchManager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    switchStops += report
                    if (switchStops.size == 1) {
                        switchEnqueueEntered.complete(Unit)
                        switchEnqueueGate.await()
                    }
                    return DomainResult.Success(
                        PlaybackStopReceipt(nextOpId++, report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> {
                    switchAwaitCalls++
                    return CompletableDeferred<DomainResult<Unit>>().await()
                }
            },
        )
        val ep1 = assertSuccess(switchManager.prepare(request(ref = mediaRef("ep-switch-1"), reporter = reporter))).ref
        assertIs<DomainResult.Success<Unit>>(switchManager.reportStarted(ep1, 3.minutes))

        val completedBeforeSwitch = async { switchManager.reportCompleted(ep1, 10.minutes) }
        switchEnqueueEntered.await()

        val switchJob = async { switchManager.prepare(request(ref = mediaRef("ep-switch-2"), reporter = reporter)) }
        runCurrent()

        switchEnqueueGate.complete(Unit)
        val ep2 = assertSuccess(switchJob.await()).ref
        assertIs<DomainResult.Failure>(completedBeforeSwitch.await())
        assertEquals(listOf(MediaId("ep-switch-1") to 10.minutes), switchStops.map { it.mediaId to it.position })
        assertEquals(0, switchAwaitCalls, "Old episode receipt must not enter confirmation wait after ep2 started")

        // New episode ep2 must remain intact and unaffected.
        assertIs<DomainResult.Success<Unit>>(switchManager.reportStarted(ep2, 0.seconds))
        assertIs<DomainResult.Success<Unit>>(switchManager.reportStopped(ep2, 45.seconds))
        assertEquals(
            listOf(MediaId("ep-switch-1") to 10.minutes, MediaId("ep-switch-2") to 45.seconds),
            switchStops.map { it.mediaId to it.position },
        )
    }

    @Test
    fun hasLocalPlaybackActivityBoundaryRequiresActualPlaybackAfterStartFailure() = runTest {
        val reporter = FakePlaybackReporter(
            startResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("offline", cause = "offline")),
        )
        val stops = mutableListOf<PlaybackStopReport>()
        val progressReports = mutableListOf<Pair<PlaybackProgressReport, String?>>()
        var nextOpId = 1L
        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            progressSink = object : PlaybackProgressSink {
                override suspend fun enqueue(report: PlaybackProgressReport): DomainResult<Unit> =
                    enqueue(report, null)

                override suspend fun enqueue(
                    report: PlaybackProgressReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<Unit> {
                    progressReports += report to clientPlaybackSessionId
                    return DomainResult.Success(Unit)
                }
            },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    stops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(nextOpId++, report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> =
                    DomainResult.Success(Unit)
            },
        )

        // Start fails offline, actual playback advances (progressed == true) -> ReportStop IS enqueued.
        val s1 = assertSuccess(manager.prepare(request(ref = mediaRef("m1"), reporter = reporter))).ref
        assertIs<DomainResult.Failure>(manager.reportStarted(s1, 1.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(s1, 33.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(s1, 40.seconds))

        // Start fails offline, NO actual playback occurred -> reportStopped preserves startFailure and does NOT enqueue ReportStop.
        val s2 = assertSuccess(manager.prepare(request(ref = mediaRef("m2"), reporter = reporter))).ref
        assertIs<DomainResult.Failure>(manager.reportStarted(s2, 12.seconds))
        val s2Stopped = assertIs<DomainResult.Failure>(manager.reportStopped(s2, 12.seconds))
        assertIs<PlaybackError.NetworkFailure>(s2Stopped.error)

        // Start fails offline, NO actual playback occurred -> close does NOT enqueue ReportStop.
        val s3 = assertSuccess(manager.prepare(request(ref = mediaRef("m3"), reporter = reporter))).ref
        assertIs<DomainResult.Failure>(manager.reportStarted(s3, 12.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.close(s3))

        // Prepared only (even with resumePosition) -> close does NOT enqueue ReportStop.
        val s4 = assertSuccess(
            manager.prepare(
                request(
                    ref = mediaRef("m4"),
                    reporter = reporter,
                    resumePosition = PlaybackPosition(5.minutes, 10.minutes),
                ),
            ),
        ).ref
        assertIs<DomainResult.Success<Unit>>(manager.close(s4))

        assertEquals(0, reporter.stops.size)
        assertEquals(
            listOf(MediaId("m1") to 40.seconds),
            stops.map { it.mediaId to it.position },
        )
        assertEquals(1, progressReports.size)
        assertEquals(true, progressReports.single().second?.isNotBlank())
    }

    @Test
    fun reportCompletedPersistsStopEvenWhenServerConfirmationFailsAndReturnsFailureForAutoNext() = runTest {
        val stops = mutableListOf<PlaybackStopReport>()
        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    stops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(42L, report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> =
                    DomainResult.Failure(PlaybackError.NetworkFailure("offline"))
            },
        )
        val session = assertSuccess(manager.prepare(request(reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 5.seconds))

        val result = assertIs<DomainResult.Failure>(manager.reportCompleted(session, 10.minutes))
        assertIs<PlaybackError.NetworkFailure>(result.error)
        assertEquals(listOf(10.minutes), stops.map { it.position })
        // Local stop already persisted and active session closed; subsequent close is a no-op without duplicating stop.
        assertIs<DomainResult.Success<Unit>>(manager.close(session))
        assertEquals(1, stops.size)
    }

    @Test
    fun defaultSessionManagersAcrossProcessRestartsGenerateDistinctUuidClientSessionIds() = runTest {
        val capturedIds = mutableListOf<String?>()
        fun newManager(): DefaultPlaybackSessionManager = DefaultPlaybackSessionManager(
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    capturedIds += clientPlaybackSessionId
                    return DomainResult.Success(
                        PlaybackStopReceipt(1L, report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> =
                    DomainResult.Success(Unit)
            },
        )

        val manager1 = newManager()
        val s1 = assertSuccess(manager1.prepare(request(reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager1.reportStarted(s1, 1.seconds))
        assertIs<DomainResult.Success<Unit>>(manager1.reportStopped(s1, 10.seconds))

        // Simulates a fresh process restart creating a brand-new DefaultPlaybackSessionManager.
        val manager2 = newManager()
        val s2 = assertSuccess(manager2.prepare(request(reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager2.reportStarted(s2, 1.seconds))
        assertIs<DomainResult.Success<Unit>>(manager2.reportStopped(s2, 20.seconds))

        assertEquals(2, capturedIds.size)
        assertEquals(2, capturedIds.filterNotNull().toSet().size)
        assertEquals(2, setOf(s1.id, s2.id).size)
    }

    @Test
    fun stopSinkExceptionReturnsStorageFailureAndKeepsActiveSessionForRetry() = runTest {
        var shouldThrow = true
        val stops = mutableListOf<PlaybackStopReport>()
        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    if (shouldThrow) error("disk full")
                    stops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(1L, report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> =
                    DomainResult.Success(Unit)
            },
        )
        val session = assertSuccess(manager.prepare(request(reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(session, 5.seconds))

        val failed = assertIs<DomainResult.Failure>(manager.close(session))
        assertIs<PlaybackError.StorageFailure>(failed.error)

        shouldThrow = false
        assertIs<DomainResult.Success<Unit>>(manager.close(session))
        assertEquals(listOf(5.seconds), stops.map { it.position })
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun lateCloseOfPreviousSessionDuringNewSessionReportCompletedEnqueueDoesNotCancelNewSessionConfirmation() = runTest {
        val stops = mutableListOf<PlaybackStopReport>()
        val awaitedReceipts = mutableListOf<PlaybackStopReceipt>()
        val cancelledBeforeConfirm = mutableListOf<PlaybackStopReceipt>()
        var confirmReturned = false
        val enqueueBEntered = CompletableDeferred<Unit>()
        val enqueueBRelease = CompletableDeferred<Unit>()
        val confirmBEntered = CompletableDeferred<Unit>()
        val confirmBRelease = CompletableDeferred<Unit>()
        var gateNextEnqueue = false

        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> = enqueue(report, clientPlaybackSessionId, expectConfirmation = false)

                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                    expectConfirmation: Boolean,
                ): DomainResult<PlaybackStopReceipt> {
                    if (gateNextEnqueue) {
                        gateNextEnqueue = false
                        enqueueBEntered.complete(Unit)
                        enqueueBRelease.await()
                    }
                    stops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(stops.size.toLong(), report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> {
                    awaitedReceipts += receipt
                    confirmBEntered.complete(Unit)
                    confirmBRelease.await()
                    confirmReturned = true
                    return DomainResult.Success(Unit)
                }

                override fun cancelConfirmation(receipt: PlaybackStopReceipt) {
                    if (!confirmReturned) {
                        cancelledBeforeConfirm += receipt
                    }
                }
            },
        )

        // End session A so lastClosedSessionRef == A.
        val sessionA = assertSuccess(manager.prepare(request(ref = mediaRef("media-a"), reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(sessionA, 5.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(sessionA, 30.seconds))

        // Prepare and start session B (activeSession == B, lastClosedSessionRef is still A).
        val sessionB = assertSuccess(manager.prepare(request(ref = mediaRef("media-b"), reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(sessionB, 10.seconds))

        // Hold B's reportCompleted inside local stopSink.enqueue.
        gateNextEnqueue = true
        val completeB = async { manager.reportCompleted(sessionB, 10.minutes) }
        enqueueBEntered.await()

        // Late close(A) arrives while B's local enqueue is in flight.
        val lateCloseA = async { manager.close(sessionA) }
        runCurrent()

        // Release B's local enqueue and wait for B to enter awaitConfirmation.
        enqueueBRelease.complete(Unit)
        runCurrent()
        confirmBEntered.await()

        // Release B's server confirmation.
        confirmBRelease.complete(Unit)
        val completeBResult = completeB.await()
        lateCloseA.await()

        assertIs<DomainResult.Success<Unit>>(
            completeBResult,
            "Late close(A) must NOT cancel or fail B's reportCompleted confirmation",
        )
        assertEquals(
            listOf(MediaId("media-a") to 30.seconds, MediaId("media-b") to 10.minutes),
            stops.map { it.mediaId to it.position },
        )
        assertEquals(1, awaitedReceipts.size, "B must enter awaitConfirmation once")
        assertEquals(0, cancelledBeforeConfirm.size, "B's receipt must not be cancelled before confirmation")
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun lateStartFailureDoesNotRestoreOldSessionOrClobberInFlightProgress() = runTest {
        val stops = mutableListOf<PlaybackStopReport>()
        val startAEntered = CompletableDeferred<Unit>()
        val startARelease = CompletableDeferred<Unit>()
        val startCEntered = CompletableDeferred<Unit>()
        val startCRelease = CompletableDeferred<Unit>()

        val gatedReporterA = object : DatasourcePlaybackReporter {
            override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
                startAEntered.complete(Unit)
                startARelease.await()
                return DatasourceResult.Failure(DatasourceError.NetworkFailure("offline-a"))
            }

            override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> =
                DatasourceResult.Success(Unit)

            override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> =
                DatasourceResult.Success(Unit)

            override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> =
                DatasourceResult.Success(Unit)
        }
        val gatedReporterC = object : DatasourcePlaybackReporter {
            override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
                startCEntered.complete(Unit)
                startCRelease.await()
                return DatasourceResult.Failure(DatasourceError.NetworkFailure("offline-c"))
            }

            override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> =
                DatasourceResult.Success(Unit)

            override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> =
                DatasourceResult.Success(Unit)

            override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> =
                DatasourceResult.Success(Unit)
        }

        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            progressSink = PlaybackProgressSink { DomainResult.Success(Unit) },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    stops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(stops.size.toLong(), report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> =
                    DomainResult.Success(Unit)
            },
        )

        // Order 1: Suspend A's start, prepare & start B, then fail A's start -> B must remain active.
        val sessionA = assertSuccess(manager.prepare(request(ref = mediaRef("media-a"), reporter = gatedReporterA))).ref
        val startA = async { manager.reportStarted(sessionA, 10.seconds) }
        startAEntered.await()

        val sessionB = assertSuccess(manager.prepare(request(ref = mediaRef("media-b"), reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(sessionB, 5.seconds))

        startARelease.complete(Unit)
        val startAResult = assertIs<DomainResult.Failure>(startA.await())
        assertIs<PlaybackError.NetworkFailure>(startAResult.error)

        assertIs<DomainResult.Success<Unit>>(
            manager.reportProgress(sessionB, 30.seconds, PlaybackProgressReportReason.Checkpoint),
            "B must remain active after A's late start failure",
        )
        assertIs<DomainResult.Success<Unit>>(
            manager.reportStopped(sessionB, 45.seconds),
            "B's stop must succeed after A's late start failure",
        )
        assertEquals(
            listOf(MediaId("media-b") to 45.seconds),
            stops.map { it.mediaId to it.position },
        )

        // Order 2: Suspend C's start, record progress on C while start is in flight, then fail C's start ->
        // progressed & 45s position must be preserved so close(C) enqueues stop at 45s.
        val sessionC = assertSuccess(manager.prepare(request(ref = mediaRef("media-c"), reporter = gatedReporterC))).ref
        val startC = async { manager.reportStarted(sessionC, 10.seconds) }
        startCEntered.await()

        assertIs<DomainResult.Success<Unit>>(
            manager.reportProgress(sessionC, 45.seconds, PlaybackProgressReportReason.Checkpoint),
        )

        startCRelease.complete(Unit)
        val startCResult = assertIs<DomainResult.Failure>(startC.await())
        assertIs<PlaybackError.NetworkFailure>(startCResult.error)

        assertIs<DomainResult.Success<Unit>>(manager.close(sessionC))
        assertEquals(
            listOf(MediaId("media-b") to 45.seconds, MediaId("media-c") to 45.seconds),
            stops.map { it.mediaId to it.position },
            "Late start failure on C must preserve in-flight progressed=true and 45s position for close(C) stop",
        )
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun releaseSessionIsDeferredUntilInFlightProgressExitsAndFiredImmediatelyOtherwise() = runTest {
        val releasedSessions = mutableListOf<String>()
        val progressEntered = CompletableDeferred<Unit>()
        val progressRelease = CompletableDeferred<Unit>()
        var gateProgress = true

        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            clientSessionIdFactory = object {
                private var n = 0
                fun next(): String = "client-session-${++n}"
            }::next,
            progressSink = object : PlaybackProgressSink {
                override suspend fun enqueue(report: PlaybackProgressReport): DomainResult<Unit> =
                    enqueue(report, null)

                override suspend fun enqueue(
                    report: PlaybackProgressReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<Unit> {
                    if (gateProgress) {
                        gateProgress = false
                        progressEntered.complete(Unit)
                        progressRelease.await()
                    }
                    return DomainResult.Success(Unit)
                }
            },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> = DomainResult.Success(
                    PlaybackStopReceipt(1L, report.serverId, report.userId, clientPlaybackSessionId),
                )

                override suspend fun releaseSession(
                    serverId: ServerId,
                    userId: UserId,
                    mediaId: MediaId,
                    clientPlaybackSessionId: String,
                ) {
                    releasedSessions += clientPlaybackSessionId
                }
            },
        )

        // Session 1 has an in-flight reportProgress when reportStopped commits -> release deferred.
        val s1 = assertSuccess(manager.prepare(request(ref = mediaRef("m1"), reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s1, 5.seconds))
        val inFlightProgress = async {
            manager.reportProgress(s1, 20.seconds, PlaybackProgressReportReason.Checkpoint)
        }
        progressEntered.await()

        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(s1, 30.seconds))
        assertEquals(emptyList(), releasedSessions, "Must NOT release s1 while its progress call is still in flight")

        // Release the in-flight progress -> s1 is now released immediately.
        progressRelease.complete(Unit)
        inFlightProgress.await()
        assertEquals(listOf("client-session-1"), releasedSessions)

        // Session 2 has no in-flight progress when stopped -> released immediately on stop.
        val s2 = assertSuccess(manager.prepare(request(ref = mediaRef("m2"), reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s2, 5.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(s2, 40.seconds))
        assertEquals(listOf("client-session-1", "client-session-2"), releasedSessions)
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun throttledPeriodicAndDuplicateCheckpointProgressDoNotResurrectSessionAcrossConcurrentPrepare() = runTest {
        val clock = FakePlaybackReportClock()
        val stops = mutableListOf<PlaybackStopReport>()
        val progressCalls = mutableListOf<PlaybackProgressReport>()
        val stopEnqueueEntered = CompletableDeferred<Unit>()
        val stopEnqueueRelease = CompletableDeferred<Unit>()
        var gateStopForMediaId: MediaId? = null
        var nextOpId = 1L

        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            reportClock = clock,
            progressSink = PlaybackProgressSink { report ->
                progressCalls += report
                DomainResult.Success(Unit)
            },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    if (report.mediaId == gateStopForMediaId) {
                        gateStopForMediaId = null
                        stopEnqueueEntered.complete(Unit)
                        stopEnqueueRelease.await()
                    }
                    stops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(nextOpId++, report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }
            },
        )

        // Phase 1: prepare(sessionB) holds installMutex inside validateBeforeInstall while
        // throttled periodic and duplicate checkpoint reportProgress(sessionA) queue behind it.
        val sessionA = assertSuccess(manager.prepare(request(ref = mediaRef("media-a"), reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(sessionA, 5.seconds))
        clock.advance(1.seconds)
        assertIs<DomainResult.Success<Unit>>(
            manager.reportProgress(sessionA, 10.seconds, PlaybackProgressReportReason.Checkpoint, isPaused = false),
        )
        assertEquals(1, progressCalls.size)

        val preValidateEntered = CompletableDeferred<Unit>()
        val preValidateRelease = CompletableDeferred<Unit>()
        var preValidateCalls = 0
        val prepareB = async {
            manager.prepare(
                request(ref = mediaRef("media-b"), reporter = FakePlaybackReporter()).copy(
                    validateBeforeInstall = {
                        if (++preValidateCalls == 1) {
                            preValidateEntered.complete(Unit)
                            preValidateRelease.await()
                        }
                        null
                    },
                ),
            )
        }
        preValidateEntered.await()

        val throttledPeriodicA = async {
            manager.reportProgress(sessionA, 12.seconds, PlaybackProgressReportReason.Periodic)
        }
        val duplicateCheckpointA = async {
            manager.reportProgress(sessionA, 10.seconds, PlaybackProgressReportReason.Checkpoint, isPaused = false)
        }
        runCurrent()

        preValidateRelease.complete(Unit)
        val sessionB = assertSuccess(prepareB.await()).ref
        val periodicAResult = assertIs<DomainResult.Failure>(throttledPeriodicA.await())
        assertIs<PlaybackError.MissingSession>(periodicAResult.error)
        val checkpointAResult = assertIs<DomainResult.Failure>(duplicateCheckpointA.await())
        assertIs<PlaybackError.MissingSession>(checkpointAResult.error)

        // sessionB must remain active and sessionA must never be resurrected.
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(sessionB, 2.seconds))
        clock.advance(1.seconds)
        assertIs<DomainResult.Success<Unit>>(
            manager.reportProgress(sessionB, 20.seconds, PlaybackProgressReportReason.Checkpoint, isPaused = true),
        )

        // Phase 2: prepare(sessionC) pauses in closeForReplacement(sessionB) after clearing activeSession
        // while throttled periodic and duplicate checkpoint reportProgress(sessionB) execute.
        gateStopForMediaId = MediaId("media-b")
        val prepareC = async {
            manager.prepare(request(ref = mediaRef("media-c"), reporter = FakePlaybackReporter()))
        }
        stopEnqueueEntered.await()

        val periodicBResult = assertIs<DomainResult.Failure>(
            manager.reportProgress(sessionB, 22.seconds, PlaybackProgressReportReason.Periodic),
        )
        assertIs<PlaybackError.MissingSession>(periodicBResult.error)
        val checkpointBResult = assertIs<DomainResult.Failure>(
            manager.reportProgress(sessionB, 20.seconds, PlaybackProgressReportReason.Checkpoint, isPaused = true),
        )
        assertIs<PlaybackError.MissingSession>(checkpointBResult.error)

        stopEnqueueRelease.complete(Unit)
        val sessionC = assertSuccess(prepareC.await()).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(sessionC, 1.seconds))
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(sessionC, 30.seconds))
        assertIs<PlaybackError.MissingSession>(
            assertIs<DomainResult.Failure>(
                manager.reportProgress(sessionA, 15.seconds, PlaybackProgressReportReason.Checkpoint),
            ).error,
        )
        assertEquals(
            listOf(MediaId("media-a") to 10.seconds, MediaId("media-b") to 20.seconds, MediaId("media-c") to 30.seconds),
            stops.map { it.mediaId to it.position },
        )
        assertEquals(2, progressCalls.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun throttledPeriodicAndDuplicateCheckpointProgressDoNotResurrectSessionDuringConcurrentClose() = runTest {
        val clock = FakePlaybackReportClock()
        val stops = mutableListOf<PlaybackStopReport>()
        val stopEnqueueEntered = CompletableDeferred<Unit>()
        val stopEnqueueRelease = CompletableDeferred<Unit>()

        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            reportClock = clock,
            progressSink = PlaybackProgressSink { DomainResult.Success(Unit) },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    stopEnqueueEntered.complete(Unit)
                    stopEnqueueRelease.await()
                    stops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(1L, report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }
            },
        )

        val sessionA = assertSuccess(manager.prepare(request(ref = mediaRef("media-a"), reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(sessionA, 5.seconds))
        clock.advance(1.seconds)
        assertIs<DomainResult.Success<Unit>>(
            manager.reportProgress(sessionA, 10.seconds, PlaybackProgressReportReason.Checkpoint, isPaused = false),
        )

        val closeJob = async { manager.close(sessionA) }
        stopEnqueueEntered.await()

        val periodicFailure = assertIs<DomainResult.Failure>(
            manager.reportProgress(sessionA, 14.seconds, PlaybackProgressReportReason.Periodic),
        )
        assertIs<PlaybackError.MissingSession>(periodicFailure.error)
        val duplicateCheckpointFailure = assertIs<DomainResult.Failure>(
            manager.reportProgress(sessionA, 10.seconds, PlaybackProgressReportReason.Checkpoint, isPaused = false),
        )
        assertIs<PlaybackError.MissingSession>(duplicateCheckpointFailure.error)

        stopEnqueueRelease.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(closeJob.await())

        // Session must remain cleared (null), never resurrected.
        val afterCloseFailure = assertIs<DomainResult.Failure>(
            manager.reportProgress(sessionA, 15.seconds, PlaybackProgressReportReason.Checkpoint),
        )
        assertIs<PlaybackError.MissingSession>(afterCloseFailure.error)
        assertEquals(listOf(MediaId("media-a") to 10.seconds), stops.map { it.mediaId to it.position })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun concurrentReportStartedAndReportProgressPreserveStartedProgressedAndLastKnownPosition() = runTest {
        // Case 1: reportStarted pauses in reporter.reportStart while reportProgress completes.
        val startEntered = CompletableDeferred<Unit>()
        val startRelease = CompletableDeferred<Unit>()
        var startCount1 = 0
        val reporter1 = object : DatasourcePlaybackReporter {
            override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
                startCount1++
                startEntered.complete(Unit)
                startRelease.await()
                return DatasourceResult.Success(Unit)
            }
            override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        }
        val stops1 = mutableListOf<PlaybackStopReport>()
        val manager1 = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            progressSink = PlaybackProgressSink { DomainResult.Success(Unit) },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    stops1 += report
                    return DomainResult.Success(PlaybackStopReceipt(1L, report.serverId, report.userId, clientPlaybackSessionId))
                }
            },
        )
        val s1 = assertSuccess(manager1.prepare(request(ref = mediaRef("m1"), reporter = reporter1))).ref
        val startJob1 = async { manager1.reportStarted(s1, 5.seconds) }
        startEntered.await()

        assertIs<DomainResult.Success<Unit>>(manager1.reportProgress(s1, 42.seconds, PlaybackProgressReportReason.Checkpoint))
        startRelease.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(startJob1.await())

        // started == true must be preserved (second reportStarted is a no-op) and lastKnownPosition == 42s.
        assertIs<DomainResult.Success<Unit>>(manager1.reportStarted(s1, 6.seconds))
        assertEquals(1, startCount1)
        assertIs<DomainResult.Success<Unit>>(manager1.close(s1))
        assertEquals(listOf(MediaId("m1") to 42.seconds), stops1.map { it.mediaId to it.position })

        // Case 2 (queue sink path): reportProgress pauses in progressSink.enqueue while reportStarted completes.
        val sinkEntered = CompletableDeferred<Unit>()
        val sinkRelease = CompletableDeferred<Unit>()
        val reporter2 = FakePlaybackReporter()
        val stops2 = mutableListOf<PlaybackStopReport>()
        val manager2 = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            progressSink = PlaybackProgressSink {
                sinkEntered.complete(Unit)
                sinkRelease.await()
                DomainResult.Success(Unit)
            },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    stops2 += report
                    return DomainResult.Success(PlaybackStopReceipt(1L, report.serverId, report.userId, clientPlaybackSessionId))
                }
            },
        )
        val s2 = assertSuccess(manager2.prepare(request(ref = mediaRef("m2"), reporter = reporter2))).ref
        val progressJob2 = async { manager2.reportProgress(s2, 35.seconds, PlaybackProgressReportReason.Checkpoint) }
        sinkEntered.await()

        assertIs<DomainResult.Success<Unit>>(manager2.reportStarted(s2, 5.seconds))
        sinkRelease.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(progressJob2.await())

        // reportProgress post-I/O merge must not clobber started == true, and must preserve lastKnownPosition == 35s.
        assertIs<DomainResult.Success<Unit>>(manager2.reportStarted(s2, 6.seconds))
        assertEquals(1, reporter2.starts.size)
        assertIs<DomainResult.Success<Unit>>(manager2.close(s2))
        assertEquals(listOf(MediaId("m2") to 35.seconds), stops2.map { it.mediaId to it.position })

        // Case 3 (direct reporter path): reportProgress pauses in reporter.reportProgress while reportStarted completes.
        val reporterProgressEntered = CompletableDeferred<Unit>()
        val reporterProgressRelease = CompletableDeferred<Unit>()
        var startCount3 = 0
        val stops3 = mutableListOf<PlaybackStopReport>()
        val reporter3 = object : DatasourcePlaybackReporter {
            override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
                startCount3++
                return DatasourceResult.Success(Unit)
            }
            override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> {
                reporterProgressEntered.complete(Unit)
                reporterProgressRelease.await()
                return DatasourceResult.Success(Unit)
            }
            override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> {
                stops3 += report
                return DatasourceResult.Success(Unit)
            }
            override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        }
        val manager3 = manager()
        val s3 = assertSuccess(manager3.prepare(request(ref = mediaRef("m3"), reporter = reporter3))).ref
        val progressJob3 = async { manager3.reportProgress(s3, 50.seconds, PlaybackProgressReportReason.Checkpoint) }
        reporterProgressEntered.await()

        assertIs<DomainResult.Success<Unit>>(manager3.reportStarted(s3, 5.seconds))
        reporterProgressRelease.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(progressJob3.await())

        assertIs<DomainResult.Success<Unit>>(manager3.reportStarted(s3, 6.seconds))
        assertEquals(1, startCount3)
        assertIs<DomainResult.Success<Unit>>(manager3.close(s3))
        assertEquals(listOf(MediaId("m3") to 50.seconds), stops3.map { it.mediaId to it.position })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun reportProgressAfterSessionClearedByCloseStoppedOrPrepareReturnsMissingSessionWithoutEnqueue() = runTest {
        var progressEnqueueCalls = 0
        var gateStopEntered: CompletableDeferred<Unit>? = null
        var gateStopRelease: CompletableDeferred<Unit>? = null
        var nextOpId = 1L

        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            progressSink = PlaybackProgressSink {
                progressEnqueueCalls++
                DomainResult.Success(Unit)
            },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    gateStopEntered?.complete(Unit)
                    gateStopRelease?.await()
                    return DomainResult.Success(
                        PlaybackStopReceipt(nextOpId++, report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }
            },
        )

        // 1. Cleared by close()
        val s1 = assertSuccess(manager.prepare(request(ref = mediaRef("m1"), reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s1, 5.seconds))
        val closeEntered = CompletableDeferred<Unit>()
        val closeRelease = CompletableDeferred<Unit>()
        gateStopEntered = closeEntered
        gateStopRelease = closeRelease
        val closeJob = async { manager.close(s1) }
        closeEntered.await()
        assertIs<PlaybackError.MissingSession>(
            assertIs<DomainResult.Failure>(manager.reportProgress(s1, 15.seconds, PlaybackProgressReportReason.Checkpoint)).error,
        )
        closeRelease.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(closeJob.await())
        assertIs<PlaybackError.MissingSession>(
            assertIs<DomainResult.Failure>(manager.reportProgress(s1, 16.seconds, PlaybackProgressReportReason.Checkpoint)).error,
        )

        // 2. Cleared by reportStopped()
        val s2 = assertSuccess(manager.prepare(request(ref = mediaRef("m2"), reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s2, 5.seconds))
        val stopEntered = CompletableDeferred<Unit>()
        val stopRelease = CompletableDeferred<Unit>()
        gateStopEntered = stopEntered
        gateStopRelease = stopRelease
        val stopJob = async { manager.reportStopped(s2, 20.seconds) }
        stopEntered.await()
        assertIs<PlaybackError.MissingSession>(
            assertIs<DomainResult.Failure>(manager.reportProgress(s2, 25.seconds, PlaybackProgressReportReason.Checkpoint)).error,
        )
        stopRelease.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(stopJob.await())
        assertIs<PlaybackError.MissingSession>(
            assertIs<DomainResult.Failure>(manager.reportProgress(s2, 26.seconds, PlaybackProgressReportReason.Checkpoint)).error,
        )

        // 3. Cleared by prepare()
        val s3 = assertSuccess(manager.prepare(request(ref = mediaRef("m3"), reporter = FakePlaybackReporter()))).ref
        assertIs<DomainResult.Success<Unit>>(manager.reportStarted(s3, 5.seconds))
        val replaceEntered = CompletableDeferred<Unit>()
        val replaceRelease = CompletableDeferred<Unit>()
        gateStopEntered = replaceEntered
        gateStopRelease = replaceRelease
        val replaceJob = async { manager.prepare(request(ref = mediaRef("m4"), reporter = FakePlaybackReporter())) }
        replaceEntered.await()
        assertIs<PlaybackError.MissingSession>(
            assertIs<DomainResult.Failure>(manager.reportProgress(s3, 35.seconds, PlaybackProgressReportReason.Checkpoint)).error,
        )
        replaceRelease.complete(Unit)
        assertSuccess(replaceJob.await())
        assertIs<PlaybackError.MissingSession>(
            assertIs<DomainResult.Failure>(manager.reportProgress(s3, 36.seconds, PlaybackProgressReportReason.Checkpoint)).error,
        )

        assertEquals(0, progressEnqueueCalls, "progressSink.enqueue must never be called after activeSession is cleared")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stalledReportStartedWithProgressEnqueuesStopAndIgnoresLateStartCompletion() = runTest {
        val startEntered = CompletableDeferred<Unit>()
        val startRelease = CompletableDeferred<Unit>()
        val gatedReporter = object : DatasourcePlaybackReporter {
            override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
                startEntered.complete(Unit)
                startRelease.await()
                return DatasourceResult.Success(Unit)
            }
            override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        }
        val stops = mutableListOf<PlaybackStopReport>()
        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            progressSink = PlaybackProgressSink { DomainResult.Success(Unit) },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    stops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(stops.size.toLong(), report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }
            },
        )

        // Session A: reportStarted hangs, reportProgress runs and sets progressed=true, reportStopped enqueues stop.
        val sessionA = assertSuccess(manager.prepare(request(ref = mediaRef("ep-a"), reporter = gatedReporter))).ref
        val startAJob = async { manager.reportStarted(sessionA, 0.seconds) }
        startEntered.await()

        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(sessionA, 42.seconds, PlaybackProgressReportReason.Periodic))
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(sessionA, 55.seconds))
        assertEquals(listOf(MediaId("ep-a") to 55.seconds), stops.map { it.mediaId to it.position })

        // Session B starts while A's reportStart finishes late -> late A start must be ignored safely.
        val sessionB = assertSuccess(manager.prepare(request(ref = mediaRef("ep-b"), reporter = FakePlaybackReporter()))).ref
        startRelease.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(startAJob.await())

        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(sessionB, 15.seconds, PlaybackProgressReportReason.Checkpoint))
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(sessionB, 20.seconds))
        assertEquals(
            listOf(MediaId("ep-a") to 55.seconds, MediaId("ep-b") to 20.seconds),
            stops.map { it.mediaId to it.position },
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stalledReportStartedWithoutProgressSkipsStopAndIgnoresLateStartCompletion() = runTest {
        val startEntered = CompletableDeferred<Unit>()
        val startRelease = CompletableDeferred<Unit>()
        val gatedReporter = object : DatasourcePlaybackReporter {
            override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
                startEntered.complete(Unit)
                startRelease.await()
                return DatasourceResult.Success(Unit)
            }
            override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        }
        val stops = mutableListOf<PlaybackStopReport>()
        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            progressSink = PlaybackProgressSink { DomainResult.Success(Unit) },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    stops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(stops.size.toLong(), report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }
            },
        )

        val sessionA = assertSuccess(
            manager.prepare(
                request(
                    ref = mediaRef("ep-no-progress"),
                    reporter = gatedReporter,
                    resumePosition = PlaybackPosition(120.seconds, 10.minutes),
                ),
            ),
        ).ref
        val startJob = async { manager.reportStarted(sessionA, 120.seconds) }
        startEntered.await()

        // No reportProgress occurred -> reportStopped must skip stopSink.enqueue().
        assertIs<DomainResult.Success<Unit>>(manager.reportStopped(sessionA, 120.seconds))
        assertEquals(0, stops.size)

        // Late reportStarted completion after session closed must not resurrect session or emit stop.
        startRelease.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(startJob.await())
        assertIs<DomainResult.Success<Unit>>(manager.close(sessionA))
        assertEquals(0, stops.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stalledReportStartedWithProgressAndConcurrentReportCompletedAwaitsServerConfirmation() = runTest {
        val startEntered = CompletableDeferred<Unit>()
        val startRelease = CompletableDeferred<Unit>()
        val confirmEntered = CompletableDeferred<Unit>()
        val confirmRelease = CompletableDeferred<DomainResult<Unit>>()
        val gatedReporter = object : DatasourcePlaybackReporter {
            override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
                startEntered.complete(Unit)
                startRelease.await()
                return DatasourceResult.Success(Unit)
            }
            override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
            override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        }
        val stops = mutableListOf<PlaybackStopReport>()
        val manager = DefaultPlaybackSessionManager(
            sessionIdFactory = FakePlaybackSessionIdFactory()::nextId,
            progressSink = PlaybackProgressSink { DomainResult.Success(Unit) },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): DomainResult<PlaybackStopReceipt> {
                    stops += report
                    return DomainResult.Success(
                        PlaybackStopReceipt(stops.size.toLong(), report.serverId, report.userId, clientPlaybackSessionId),
                    )
                }

                override suspend fun awaitConfirmation(receipt: PlaybackStopReceipt): DomainResult<Unit> {
                    confirmEntered.complete(Unit)
                    return confirmRelease.await()
                }
            },
        )

        val session = assertSuccess(manager.prepare(request(ref = mediaRef("ep-complete"), reporter = gatedReporter))).ref
        val startJob = async { manager.reportStarted(session, 0.seconds) }
        startEntered.await()

        assertIs<DomainResult.Success<Unit>>(manager.reportProgress(session, 120.seconds, PlaybackProgressReportReason.Periodic))
        val completedJob = async { manager.reportCompleted(session, 120.seconds) }
        confirmEntered.await()
        assertEquals(listOf(MediaId("ep-complete") to 120.seconds), stops.map { it.mediaId to it.position })
        assertEquals(false, completedJob.isCompleted)

        // Late reportStarted completes while reportCompleted awaits confirmation -> ignored safely.
        startRelease.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(startJob.await())

        confirmRelease.complete(DomainResult.Success(Unit))
        assertIs<DomainResult.Success<Unit>>(completedJob.await())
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

}

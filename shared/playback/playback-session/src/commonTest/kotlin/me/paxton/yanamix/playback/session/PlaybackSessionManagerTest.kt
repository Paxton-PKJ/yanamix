package me.paxton.yanamix.playback.session

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStartReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource

class PlaybackSessionManagerTest {
    @Test
    fun prepareCreatesLocalSessionWithoutStartReport() {
        val reporter = RecordingReporter()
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
        val reporter = RecordingReporter()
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
    fun startedReportUsesResumePositionWhenCallerProvidesIt() {
        val reporter = RecordingReporter()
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
        val reporter = RecordingReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 10.seconds) })

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(session, 30.seconds) })

        val progress = reporter.progresses.single()
        assertEquals(30.seconds, progress.position)
        assertEquals(10.minutes, progress.duration)
        assertEquals("play-session-1", progress.playSessionId)
        assertEquals("media-source-1", progress.mediaSourceId)
    }

    @Test
    fun completedStopsStartedSessionWithoutWatchStateWrite() {
        val reporter = RecordingReporter()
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
        val reporter = RecordingReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 5.seconds) })

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStopped(session, 45.seconds) })

        assertEquals(45.seconds, reporter.stops.single().position)
    }

    @Test
    fun closingUnstartedSessionDoesNotReportStartOrStop() {
        val reporter = RecordingReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.close(session) })

        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun closeStartedSessionReportsStopWithLastKnownPosition() {
        val reporter = RecordingReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 5.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(session, 50.seconds) })

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.close(session) })

        assertEquals(50.seconds, reporter.stops.single().position)
    }

    @Test
    fun unstartedPreparedSessionCanBeClearedAfterPlayerFailsBeforeStarted() {
        val reporter = RecordingReporter()
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref

        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStopped(session, 0.seconds) })

        assertEquals(0, reporter.starts.size)
        assertEquals(0, reporter.stops.size)
    }

    @Test
    fun newPrepareStopsPreviousStartedSession() {
        val reporter = RecordingReporter()
        val manager = manager()
        val first = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(first, 10.seconds) })
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportProgress(first, 64.seconds) })

        val second = assertSuccess(runSuspend { manager.prepare(request(ref = mediaRef("media-2"), reporter = reporter)) }).ref

        assertEquals(PlaybackSessionId("session-2"), second.id)
        assertEquals(64.seconds, reporter.stops.single().position)
        assertEquals(MediaId("media-1"), reporter.stops.single().mediaId)
    }

    @Test
    fun newPrepareClosesPreviousUnstartedSessionWithoutStop() {
        val reporter = RecordingReporter()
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
        val reporter = RecordingReporter(
            progressResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("network failed", cause = "offline")),
        )
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref
        assertIs<DomainResult.Success<Unit>>(runSuspend { manager.reportStarted(session, 1.seconds) })

        val result = runSuspend { manager.reportProgress(session, 2.seconds) }

        val failure = assertIs<DomainResult.Failure>(result)
        val error = assertIs<PlaybackError.NetworkFailure>(failure.error)
        assertEquals("offline", error.cause)
    }

    @Test
    fun reporterResponseFailureIsExposed() {
        val reporter = RecordingReporter(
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
        val reporter = RecordingReporter(
            startResult = DatasourceResult.Failure(DatasourceError.InvalidSession("expired")),
        )
        val manager = manager()
        val session = assertSuccess(runSuspend { manager.prepare(request(reporter = reporter)) }).ref

        val result = runSuspend { manager.reportStarted(session, 1.seconds) }

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.AuthenticationExpired>(failure.error)
    }

    private fun manager(): DefaultPlaybackSessionManager {
        var nextId = 0
        return DefaultPlaybackSessionManager {
            nextId += 1
            PlaybackSessionId("session-$nextId")
        }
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

    private class RecordingReporter(
        private val startResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
        private val progressResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
        private val stopResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
        private val watchStateResult: DatasourceResult<Unit> = DatasourceResult.Success(Unit),
    ) : DatasourcePlaybackReporter {
        val starts = mutableListOf<PlaybackStartReport>()
        val progresses = mutableListOf<PlaybackProgressReport>()
        val stops = mutableListOf<PlaybackStopReport>()
        val watchStates = mutableListOf<WatchStateReport>()

        override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> {
            starts += report
            return startResult
        }

        override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> {
            progresses += report
            return progressResult
        }

        override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> {
            stops += report
            return stopResult
        }

        override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> {
            watchStates += report
            return watchStateResult
        }
    }
}

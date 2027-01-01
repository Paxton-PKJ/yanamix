package me.paxton.yanamix.videoplayer.backend.mediamp

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.reportUncaughtCoroutineFailure
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger
import org.openani.mediamp.InternalForInheritanceMediampApi
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.MediampPlayer
import org.openani.mediamp.PlaybackEvent
import org.openani.mediamp.PlaybackState
import org.openani.mediamp.PlayerState as MediampState
import org.openani.mediamp.features.PlayerFeatures
import org.openani.mediamp.features.buildPlayerFeatures
import org.openani.mediamp.metadata.MediaProperties
import org.openani.mediamp.source.MediaData

class DesktopMediampBackgroundFailureTest {

    @Test
    fun reportBackgroundScopeFailureForwardsToAppLoggerAndCrashReporterAndEmitsErrorOccurred(): Unit = runBlocking {
        val fake = BackgroundFailureTestMediampPlayer()
        val logged = CopyOnWriteArrayList<Triple<LogLevel, String, Throwable?>>()
        val recorded = CopyOnWriteArrayList<Pair<Throwable, Map<String, String>>>()
        val logger = object : AppLogger {
            override fun log(
                level: LogLevel,
                tag: String,
                message: String,
                cause: Throwable?,
                context: LogContext?,
            ) {
                logged += Triple(level, message, cause)
            }
        }
        val crashReporter = object : CrashReporter {
            override fun record(error: Throwable, context: Map<String, String>) {
                recorded += error to context
            }
        }
        val diagnosticRecords = CopyOnWriteArrayList<DiagnosticRecord>()
        val diagnosticLogger = PlayerDiagnosticLogger { level, tag, message, cause ->
            diagnosticRecords += DiagnosticRecord(level, tag, message, cause)
        }
        val player = DesktopMediampMediaPlayer(
            mediamp = fake,
            capabilities = mediampWindowsCapabilities(),
            diagnosticLogger = diagnosticLogger,
            onBackgroundFailure = { message, cause ->
                reportUncaughtCoroutineFailure(
                    logger = logger,
                    crashReporter = crashReporter,
                    tag = "DesktopMediampMediaPlayer",
                    source = "desktop_mediamp_background",
                    message = message,
                    cause = cause,
                    domain = LogDomain.Playback,
                )
            },
        )
        val received = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            received += player.events.first { it is PlayerEvent.ErrorOccurred }
        }
        try {
            val boom = IllegalStateException("desktop-mediamp-bg-boom")
            player.reportBackgroundScopeFailure(boom)

            withTimeout(5_000) { collector.join() }

            assertEquals(1, logged.size)
            assertEquals(LogLevel.Error, logged.single().first)
            assertTrue("desktop-mediamp-bg-boom" in logged.single().second)
            assertSame(boom, logged.single().third)
            assertTrue(
                diagnosticRecords.none { it.tag == "DesktopMediamp" && it.level == PlayerDiagnosticLogLevel.Error },
                "Fallback diagnosticLogger must not duplicate background failure when onBackgroundFailure succeeds",
            )

            assertEquals(1, recorded.size)
            assertSame(boom, recorded.single().first)
            assertEquals("desktop_mediamp_background", recorded.single().second["source"])

            val errorEvent = assertIs<PlayerEvent.ErrorOccurred>(received.single())
            val backendFailure = assertIs<PlayerError.BackendFailure>(errorEvent.error)
            assertEquals("desktop-mediamp-bg-boom", backendFailure.cause)
        } finally {
            collector.cancel()
            player.release()
            fake.shutdown()
        }
    }

    @Test
    fun reportBackgroundScopeFailureFallsBackToDiagnosticLoggerWhenCallbackAbsent(): Unit = runBlocking {
        val fake = BackgroundFailureTestMediampPlayer()
        val diagnosticRecords = CopyOnWriteArrayList<DiagnosticRecord>()
        val diagnosticLogger = PlayerDiagnosticLogger { level, tag, message, cause ->
            diagnosticRecords += DiagnosticRecord(level, tag, message, cause)
        }
        val player = DesktopMediampMediaPlayer(
            mediamp = fake,
            capabilities = mediampWindowsCapabilities(),
            diagnosticLogger = diagnosticLogger,
        )
        val received = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            received += player.events.first { it is PlayerEvent.ErrorOccurred }
        }
        try {
            val boom = IllegalStateException("diagnostic-fallback-mediamp")
            player.reportBackgroundScopeFailure(boom)

            withTimeout(5_000) { collector.join() }

            val bgErrors = diagnosticRecords.filter {
                it.tag == "DesktopMediamp" && it.level == PlayerDiagnosticLogLevel.Error
            }
            assertEquals(1, bgErrors.size)
            assertTrue("diagnostic-fallback-mediamp" in bgErrors.single().message)
            assertSame(boom, bgErrors.single().cause)
            assertIs<PlayerEvent.ErrorOccurred>(received.single())
        } finally {
            collector.cancel()
            player.release()
            fake.shutdown()
        }
    }

    @Test
    fun reportBackgroundScopeFailureFallsBackToDiagnosticLoggerWhenCallbackThrows(): Unit = runBlocking {
        val fake = BackgroundFailureTestMediampPlayer()
        val diagnosticRecords = CopyOnWriteArrayList<DiagnosticRecord>()
        val diagnosticLogger = PlayerDiagnosticLogger { level, tag, message, cause ->
            diagnosticRecords += DiagnosticRecord(level, tag, message, cause)
        }
        val player = DesktopMediampMediaPlayer(
            mediamp = fake,
            capabilities = mediampWindowsCapabilities(),
            diagnosticLogger = diagnosticLogger,
            onBackgroundFailure = { _, _ -> error("callback unavailable") },
        )
        val received = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            received += player.events.first { it is PlayerEvent.ErrorOccurred }
        }
        try {
            val boom = IllegalStateException("throwing-callback-fallback-mediamp")
            player.reportBackgroundScopeFailure(boom)

            withTimeout(5_000) { collector.join() }

            val bgErrors = diagnosticRecords.filter {
                it.tag == "DesktopMediamp" && it.level == PlayerDiagnosticLogLevel.Error
            }
            assertEquals(1, bgErrors.size)
            assertTrue("throwing-callback-fallback-mediamp" in bgErrors.single().message)
            assertSame(boom, bgErrors.single().cause)
            assertIs<PlayerEvent.ErrorOccurred>(received.single())
        } finally {
            collector.cancel()
            player.release()
            fake.shutdown()
        }
    }
}

private data class DiagnosticRecord(
    val level: PlayerDiagnosticLogLevel,
    val tag: String,
    val message: String,
    val cause: Throwable?,
)

private class BackgroundFailureTestMpvHandle : DesktopMpvHandle {
    override fun getPropertyString(name: String): String? = null
    override fun setPropertyString(name: String, value: String): Boolean = true
    override fun command(vararg args: String): Boolean = true
}

@OptIn(InternalForInheritanceMediampApi::class)
private class BackgroundFailureTestMediampPlayer : MediampPlayer {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bg-failure-test-mediamp").apply { isDaemon = true }
    }
    override val mainDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    override val impl: Any = BackgroundFailureTestMpvHandle()
    override val state: StateFlow<MediampState> =
        MutableStateFlow(MediampState(MediaStatus.Idle, playWhenReady = false, isBuffering = false)).asStateFlow()
    override val events: SharedFlow<PlaybackEvent> = MutableSharedFlow<PlaybackEvent>(extraBufferCapacity = 8).asSharedFlow()
    override val mediaData: StateFlow<MediaData?> = MutableStateFlow<MediaData?>(null).asStateFlow()
    override val mediaProperties: StateFlow<MediaProperties?> = MutableStateFlow<MediaProperties?>(null).asStateFlow()
    override val currentPositionMillis: StateFlow<Long> = MutableStateFlow(0L).asStateFlow()
    override val playbackProgress: Flow<Float> = emptyFlow()
    override val features: PlayerFeatures = buildPlayerFeatures {}

    @Suppress("DEPRECATION")
    @Deprecated("Legacy state")
    override val playbackState: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.CREATED)

    override suspend fun setMediaData(data: MediaData, playWhenReady: Boolean, startPositionMillis: Long) = Unit
    override fun play() = Unit
    override fun pause() = Unit
    override fun stopPlayback() = Unit
    override fun seekTo(positionMillis: Long) = Unit
    override fun close() = Unit

    fun shutdown() {
        executor.shutdownNow()
    }
}

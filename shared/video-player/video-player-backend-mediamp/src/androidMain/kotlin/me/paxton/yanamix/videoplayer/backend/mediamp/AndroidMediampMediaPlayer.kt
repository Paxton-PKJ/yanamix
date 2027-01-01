@file:OptIn(org.openani.mediamp.ExperimentalMediampApi::class, org.openani.mediamp.InternalMediampApi::class)

package me.paxton.yanamix.videoplayer.backend.mediamp

import android.content.Context
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.domain.http.HttpHeaderValidationResult
import me.paxton.yanamix.domain.http.validateHttpHeaders
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshotSupport
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.PlaybackEvent
import org.openani.mediamp.exoplayer.ExoPlayerMediampPlayer
import org.openani.mediamp.features.NetworkStats
import org.openani.mediamp.features.PlaybackSpeed as MediampPlaybackSpeed
import org.openani.mediamp.source.UriMediaData

/**
 * Android MediaMP transport adapter. Constructed on Main; every subsequent native access is
 * confined to Main as well. The injected ExoPlayerMediampPlayerSurface owns the video output.
 * A load opens eagerly with playback intent, independently of surface marker notifications.
 *
 * Desktop-only optional interfaces (`PlayerScreenshotSupport`, `PlayerStatsOverlayVisibilitySupport`,
 * and `VideoEnhancementSupport`) are intentionally omitted on Android and remain gated by
 * [PlayerCapabilities] / runtime interface checks rather than stub implementations.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AndroidMediampMediaPlayer(
    context: Context,
    override val capabilities: PlayerCapabilities,
    onEventOverload: ((SubscriberOverloadSignal) -> Unit)? = null,
    onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)? = null,
) : MediaPlayer, PlayerSessionSnapshotSupport {
    private val epoch = AndroidMediampMediaPlayerEpoch()

    // Non-blocking, session-isolated event hub: coalesces high-frequency PositionChanged and
    // BufferingChanged snapshots between critical events while reliably delivering every critical
    // event in causal order without blocking commandMutex or growing an unbounded tick backlog.
    private val eventDispatcher = AndroidMediampEventDispatcher(onOverload = onEventOverload)
    override val events: Flow<PlayerEvent> = eventDispatcher.events

    private val scopeExceptionHandler = createAndroidMediampExceptionHandler(
        eventDispatcher = eventDispatcher,
        currentSessionEpoch = { epoch.current },
        isReleased = { epoch.released },
        onBackgroundFailure = onBackgroundFailure,
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + scopeExceptionHandler)
    internal val delegate: ExoPlayerMediampPlayer = ExoPlayerMediampPlayer(
        context = context.applicationContext,
        parentCoroutineContext = scope.coroutineContext,
        configurePlayerBuilder = ::configureAndroidMediampExoPlayerBuilder,
    )
    private val native get() = delegate.impl
    private val tracks = AndroidMediampTracks(delegate)
    private val commandMutex = Mutex()
    private val mutableState = MutableStateFlow(PlayerState.Idle)
    override val state: StateFlow<PlayerState> = mutableState.asStateFlow()

    override fun currentSessionSnapshot(): PlayerSessionSnapshot =
        eventDispatcher.currentSessionSnapshot()

    private var session: Session? = null
    private val attachments = AndroidMediampAttachments<AnalyticsListener>()
    private val bufferingTracker = AndroidMediampBufferingTracker()
    private var desiredPlaying = true
    private var downloadRate: Long? = null
    private var releaseResult: PlayerResult<Unit>? = null

    private data class Session(
        val epoch: Long,
        val media: PlayerMedia,
        val source: PlayerMediaSource,
        val tracks: PlayerTracks,
        val data: UriMediaData,
        var selected: SelectedTrackState,
        var completionPending: Boolean = false,
        var completionEmitted: Boolean = false,
    )

    override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> =
        withContext(Dispatchers.Main.immediate) {
            val source = media.sources.firstOrNull()
                ?: return@withContext command(fatal = true) {
                    emitFinalPositionIfActive()
                    detach()
                    delegate.stopPlayback()
                    fail(PlayerError.MediaLoadFailed("Media has no playable sources."))
                }
            loadSource(media, source, startPosition)
        }

    private suspend fun loadSource(
        media: PlayerMedia,
        source: PlayerMediaSource,
        startPosition: PlayerPosition?,
    ): PlayerResult<Unit> {
        var request: Session? = null
        val prepared = command(fatal = true) {
            emitFinalPositionIfActive()
            detach()
            tracks.clear()
            val merged = androidMediampTracks(media, source)
            val headerValidation = validateHttpHeaders(source.requiredHttpHeaders)
            if (headerValidation is HttpHeaderValidationResult.Invalid) {
                delegate.stopPlayback()
                tracks.clear()
                return@command fail(
                    PlayerError.MediaLoadFailed(
                        "MediaMP rejected invalid HTTP headers.",
                        headerValidation.failure.safeReason,
                    ),
                )
            }
            val data = try {
                tracks.mediaData(source, merged)
            } catch (error: IllegalArgumentException) {
                delegate.stopPlayback()
                tracks.clear()
                return@command fail(PlayerError.MediaLoadFailed("Media source URI failed validation.", error.message))
            }
            val next = Session(epoch.begin(), media, source, merged, data, source.selectedTracks.copy(sourceId = source.id))
            request = next
            session = next
            eventDispatcher.beginSession(next.epoch)
            transition(PlayerState.Loading, next.epoch)
            emitBuffering(next.epoch)
            installFrameListener(next)
            observe(next)
            PlayerResult.Success(Unit)
        }
        if (prepared is PlayerResult.Failure) return prepared
        val next = checkNotNull(request)
        try {
            // Do not hold commandMutex while opening: stop/release and a replacement load must
            // be able to abort an open, including one waiting indefinitely on network I/O.
            delegate.setMediaData(
                next.data,
                playWhenReady = desiredPlaying,
                startPositionMillis = startPosition?.position?.inWholeMilliseconds ?: 0L,
            )
            return command(fatal = true) {
                if (!epoch.owns(next.epoch)) return@command superseded()
                val timeline = native.currentTimeline
                val periods = (0 until timeline.periodCount).mapTo(mutableSetOf()) { timeline.getUidOfPeriod(it) }
                val firstFrame = epoch.ready(next.epoch, periods)
                if (!desiredPlaying && delegate.state.value.playWhenReady) {
                    delegate.pause()
                }
                transition(androidMediampState(delegate.state.value), next.epoch)
                emitForSession(next.epoch, PlayerEvent.SourceChanged(source.id))
                // Publish selection only after the engine accepted it. A rejected preselection
                // is an asynchronous action failure; media opening itself has succeeded.
                when (val applied = tracks.apply(next.tracks, next.selected)) {
                    is PlayerResult.Success -> emitTracks(next, TrackChangeOrigin.System)
                    is PlayerResult.Failure -> {
                        next.selected = SelectedTrackState(sourceId = source.id)
                        emitTracks(next, TrackChangeOrigin.System)
                        emitForSession(next.epoch, PlayerEvent.ActionFailed(applied.error))
                    }
                }
                emitPosition(next.epoch)
                emitBuffering(next.epoch)
                delegate.features[MediampPlaybackSpeed.Key]?.let { feature ->
                    val rate = feature.value
                    if (rate > 0f) emitForSession(next.epoch, PlayerEvent.SpeedChanged(PlaybackSpeed(rate)))
                }
                if (firstFrame) emitForSession(next.epoch, PlayerEvent.FirstFrameRendered())
                if (next.completionPending) complete(next)
                PlayerResult.Success(Unit)
            }
        } catch (error: CancellationException) {
            // MediaMP also uses CancellationException for superseded/aborted opens. Cleanup of
            // a caller-cancelled load must not unload a newer epoch or resurrect a released one.
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                commandMutex.withLock {
                    if (epoch.owns(next.epoch)) {
                        detach()
                        try {
                            delegate.stopPlayback()
                            tracks.clear()
                            transition(PlayerState.Stopped, next.epoch, allowEndedSession = true)
                        } catch (cleanupError: Exception) {
                            fail(PlayerError.BackendFailure("MediaMP could not abort the cancelled load.", cleanupError.message))
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            return superseded()
        } catch (error: Exception) {
            return commandMutex.withLock {
                if (!epoch.owns(next.epoch)) superseded()
                else fail(PlayerError.MediaLoadFailed("MediaMP failed to open media.", error.message))
            }
        }
    }

    override suspend fun play(): PlayerResult<Unit> = command(fatal = true) {
        desiredPlaying = true
        if (delegate.state.value.mediaStatus == MediaStatus.Ended) {
            session?.completionEmitted = false
            session?.completionPending = false
        }
        delegate.play()
        updateState()
        PlayerResult.Success(Unit)
    }

    override suspend fun pause(): PlayerResult<Unit> = command(fatal = true) {
        desiredPlaying = false
        delegate.pause()
        // Emit the latest position before Paused so exit/pause checkpoints persist the final offset.
        emitFinalPositionIfActive()
        updateState(emitPositionBeforePause = false)
        PlayerResult.Success(Unit)
    }

    override suspend fun stop(): PlayerResult<Unit> = command(fatal = true) {
        // Capture and publish the final playback position before detaching and stopping ExoPlayer
        // so episode switches and explicit stops report the accurate outgoing position before Stopped.
        val endingEpoch = session?.epoch
        emitFinalPositionIfActive()
        detach()
        delegate.stopPlayback()
        tracks.clear()
        transition(PlayerState.Stopped, endingEpoch, allowEndedSession = true)
        emitBuffering(endingEpoch, allowEndedSession = true)
        PlayerResult.Success(Unit)
    }

    override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> = command {
        if (!loaded()) return@command invalid("Cannot seek before media is loaded.")
        session?.completionEmitted = false
        session?.completionPending = false
        delegate.seekTo(position.position.inWholeMilliseconds)
        updateState()
        // SeekCompleted is the engine's landed position event, never a synthetic echo.
        PlayerResult.Success(Unit)
    }

    override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> = selectTrack { active ->
        if (active.tracks.audio.none { it.id == trackId }) null
        else active.selected.copy(audioTrackId = trackId)
    }

    override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> = selectTrack { active ->
        if (trackId != null && active.tracks.subtitles.none { it.id == trackId }) null
        else active.selected.copy(subtitleTrackId = trackId)
    }

    override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> = selectTrack { active ->
        if (active.tracks.video.none { it.id == trackId }) null
        else active.selected.copy(videoTrackId = trackId)
    }

    private suspend fun selectTrack(selection: (Session) -> SelectedTrackState?): PlayerResult<Unit> = command {
        val active = session?.takeIf { loaded() }
            ?: return@command invalid("Cannot select tracks before media is loaded.")
        val selected = selection(active)
            ?: return@command invalid("The requested track is not available in the current source.")
        when (val result = tracks.apply(active.tracks, selected)) {
            is PlayerResult.Failure -> result
            is PlayerResult.Success -> {
                active.selected = selected
                emitTracks(active, TrackChangeOrigin.User)
                PlayerResult.Success(Unit)
            }
        }
    }

    override suspend fun selectSource(sourceId: String): PlayerResult<Unit> = withContext(Dispatchers.Main.immediate) {
        var media: PlayerMedia? = null
        var source: PlayerMediaSource? = null
        val validated = command {
            val active = session?.takeIf { loaded() }
                ?: return@command invalid("Cannot select a source before media is loaded.")
            media = active.media
            source = active.media.sources.firstOrNull { it.id == sourceId }
                ?: return@command invalid("The requested source is not available in the current media.")
            PlayerResult.Success(Unit)
        }
        if (validated is PlayerResult.Failure) validated
        else loadSource(checkNotNull(media), checkNotNull(source), startPosition = null)
    }

    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> = command {
        val feature = delegate.features[MediampPlaybackSpeed.Key]
            ?: return@command unsupported("Playback speed is unavailable in this runtime.")
        feature.set(speed.rate)
        PlayerResult.Success(Unit)
    }

    override suspend fun toggleStatsOverlay(): PlayerResult<Unit> = command {
        unsupported("The Android MediaMP backend does not provide a stats overlay.")
    }

    override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> = command {
        unsupported("Android MediaMP video output is owned by its Compose surface.")
    }

    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> = command {
        unsupported("Android MediaMP video output is owned by its Compose surface.")
    }

    override suspend fun release(): PlayerResult<Unit> = withContext(NonCancellable + Dispatchers.Main.immediate) {
        commandMutex.withLock {
            releaseResult?.let { return@withLock it }
            var cleanupFailure: Exception? = null
            val result = try {
                try {
                    emitFinalPositionIfActive()
                    detach()
                    tracks.clear()
                } catch (error: Exception) {
                    cleanupFailure = error
                } finally {
                    // Even if observer/track cleanup fails, always attempt native release.
                    // Close the gate first so late callbacks never read the released player.
                    epoch.release()
                    eventDispatcher.endSession()
                    bufferingTracker.reset()
                    emitBuffering()
                    delegate.close()
                }
                cleanupFailure?.let { throw it }
                transition(PlayerState.Released)
                PlayerResult.Success(Unit)
            } catch (error: Exception) {
                val failure = PlayerError.BackendFailure("MediaMP release failed.", error.message)
                transition(PlayerState.Error)
                emitLifecycle(PlayerEvent.ErrorOccurred(failure))
                PlayerResult.Failure(failure)
            } finally {
                scope.cancel()
            }
            releaseResult = result
            result
        }
    }

    private fun observe(active: Session) {
        attachments.attachObservers(
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                delegate.events.collect { event ->
                    if (!epoch.owns(active.epoch)) return@collect
                    when (event) {
                        is PlaybackEvent.MediaEnded -> if (event.mediaData === active.data) {
                            if (epoch.loading) active.completionPending = true else complete(active)
                        }
                        is PlaybackEvent.SeekCompleted -> if (!epoch.loading) {
                            emitForSession(active.epoch, PlayerEvent.SeekCompleted(position(event.positionMillis)))
                        }
                        is PlaybackEvent.ExternalPlayWhenReadyChanged -> {
                            val outcome = handleExternalPlayWhenReadyChanged(
                                playWhenReady = event.value,
                                isLoading = epoch.loading,
                                currentState = mutableState.value,
                            )
                            desiredPlaying = outcome.desiredPlaying
                            if (outcome.shouldEmitPausePosition) {
                                emitPosition(active.epoch)
                            }
                            if (outcome.shouldSyncState) {
                                updateState(active.epoch, emitPositionBeforePause = false)
                            }
                        }
                        is PlaybackEvent.ErrorOccurred -> if (!epoch.loading) {
                            fail(PlayerError.PlaybackFailed("MediaMP playback failed.", event.error.message))
                        }
                    }
                }
            }
            launch(start = CoroutineStart.UNDISPATCHED) {
                delegate.state.collect {
                    if (epoch.owns(active.epoch) && !epoch.loading) {
                        updateState(active.epoch)
                        emitBuffering(active.epoch)
                    }
                }
            }
            launch(start = CoroutineStart.UNDISPATCHED) {
                combine(delegate.currentPositionMillis, delegate.mediaProperties) { position, _ -> position }.collect {
                    if (epoch.owns(active.epoch) && !epoch.loading) {
                        emitPosition(active.epoch)
                        emitBufferingIfChanged(active.epoch)
                    }
                }
            }
            // Refresh forward bufferedPosition on Main.immediate so timeline buffer progress
            // advances smoothly even while paused (cancelled automatically on session detach).
            launch(start = CoroutineStart.UNDISPATCHED) {
                while (currentCoroutineContext().isActive && epoch.owns(active.epoch)) {
                    delay(ANDROID_BUFFER_POLL_INTERVAL_MILLIS)
                    if (epoch.owns(active.epoch) && !epoch.loading) {
                        emitBufferingIfChanged(active.epoch)
                    }
                }
            }
            delegate.features[MediampPlaybackSpeed.Key]?.let { feature ->
                launch(start = CoroutineStart.UNDISPATCHED) {
                    feature.valueFlow.collect {
                        if (epoch.owns(active.epoch) && !epoch.loading && it > 0f) {
                            emitForSession(active.epoch, PlayerEvent.SpeedChanged(PlaybackSpeed(it)))
                        }
                    }
                }
            }
            delegate.features[NetworkStats.Key]?.let { feature ->
                launch(start = CoroutineStart.UNDISPATCHED) {
                    feature.downloadSpeedBytesPerSecond.collect {
                        if (epoch.owns(active.epoch) && !epoch.loading) {
                            downloadRate = it.takeIf { rate -> rate >= 0L }
                            emitBuffering(active.epoch)
                        }
                    }
                }
            }
        },
        )
    }

    private fun installFrameListener(active: Session) {
        val listener = object : AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                if (!epoch.owns(active.epoch)) return
                // Unlike Player.Listener, AnalyticsListener carries the renderer's period ID.
                // Removing/replacing a listener alone cannot reject an old queued frame callback.
                val periodUid = eventTime.mediaPeriodId?.periodUid ?: return
                if (!epoch.loading) {
                    val timeline = native.currentTimeline
                    if (timeline.getIndexOfPeriod(periodUid) == C.INDEX_UNSET) return
                    val periods = (0 until timeline.periodCount).mapTo(mutableSetOf()) { timeline.getUidOfPeriod(it) }
                    if (epoch.ready(active.epoch, periods)) emitForSession(active.epoch, PlayerEvent.FirstFrameRendered())
                }
                if (epoch.rendered(active.epoch, periodUid)) emitForSession(active.epoch, PlayerEvent.FirstFrameRendered())
            }
        }
        native.addAnalyticsListener(listener)
        attachments.installFrameListener(listener)
    }

    private suspend fun detach() {
        epoch.invalidate()
        eventDispatcher.endSession()
        session = null
        downloadRate = null
        bufferingTracker.reset()
        attachments.detach { native.removeAnalyticsListener(it) }
    }

    private fun complete(active: Session) {
        if (active.completionEmitted) return
        active.completionEmitted = true
        emitPosition(active.epoch)
        transition(PlayerState.Completed, active.epoch)
        emitForSession(active.epoch, PlayerEvent.PlaybackCompleted())
    }

    private fun updateState(
        sessionEpoch: Long? = session?.epoch,
        emitPositionBeforePause: Boolean = true,
    ) {
        val activeEpoch = sessionEpoch ?: return
        if (epoch.owns(activeEpoch) && !epoch.loading) {
            val next = androidMediampState(delegate.state.value)
            if (emitPositionBeforePause && shouldEmitPositionBeforeStateTransition(mutableState.value, next)) {
                emitPosition(activeEpoch)
            }
            transition(next, activeEpoch)
        }
    }

    private fun loaded(): Boolean = session != null && !epoch.loading &&
        (delegate.state.value.mediaStatus == MediaStatus.Ready || delegate.state.value.mediaStatus == MediaStatus.Ended)

    private fun position(millis: Long): PlayerPosition = PlayerPosition(
        millis.milliseconds,
        delegate.mediaProperties.value?.durationMillis?.takeIf { it >= 0L }?.milliseconds ?: session?.media?.duration,
    )

    private fun emitFinalPositionIfActive() {
        val active = session ?: return
        if (epoch.loading || !epoch.owns(active.epoch)) return
        emitPosition(active.epoch)
    }

    private fun emitPosition(sessionEpoch: Long) =
        emitForSession(sessionEpoch, PlayerEvent.PositionChanged(position(delegate.currentPositionMillis.value)))

    private fun currentBufferingState(
        sessionEpoch: Long?,
        allowEndedSession: Boolean,
    ): PlayerBufferingState {
        val isLoaded = !allowEndedSession &&
            sessionEpoch != null &&
            epoch.owns(sessionEpoch) &&
            loaded()
        val currentPos = if (isLoaded) native.currentPosition else C.TIME_UNSET
        val bufferedPos = if (isLoaded) native.bufferedPosition else C.TIME_UNSET
        return bufferingTracker.buildState(
            isLoading = epoch.loading,
            hasActiveEpoch = epoch.current != null,
            isLoaded = isLoaded,
            engineIsBuffering = epoch.current != null && delegate.state.value.isBuffering,
            currentPositionMillis = currentPos,
            bufferedPositionMillis = bufferedPos,
            downloadRateBytesPerSec = downloadRate,
        )
    }

    private fun emitBuffering(sessionEpoch: Long? = null, allowEndedSession: Boolean = false) {
        val state = currentBufferingState(sessionEpoch, allowEndedSession)
        bufferingTracker.record(state)
        dispatchBuffering(state, sessionEpoch, allowEndedSession)
    }

    private fun emitBufferingIfChanged(sessionEpoch: Long) {
        val state = currentBufferingState(sessionEpoch, allowEndedSession = false)
        val changed = bufferingTracker.takeIfChanged(state) ?: return
        dispatchBuffering(changed, sessionEpoch, allowEndedSession = false)
    }

    private fun dispatchBuffering(
        state: PlayerBufferingState,
        sessionEpoch: Long?,
        allowEndedSession: Boolean,
    ) {
        val event = PlayerEvent.BufferingChanged(state)
        when {
            sessionEpoch != null && allowEndedSession -> eventDispatcher.emitTerminalForSession(sessionEpoch, event)
            sessionEpoch != null -> emitForSession(sessionEpoch, event)
            else -> emitLifecycle(event)
        }
    }

    private fun emitTracks(active: Session, origin: TrackChangeOrigin) =
        emitForSession(active.epoch, PlayerEvent.TracksChanged(active.tracks, active.selected, origin))

    private fun transition(next: PlayerState, sessionEpoch: Long? = null, allowEndedSession: Boolean = false) {
        val previous = mutableState.value
        if (previous == next) return
        mutableState.value = next
        val event = PlayerEvent.StateChanged(previous, next)
        when {
            sessionEpoch != null && allowEndedSession -> eventDispatcher.emitTerminalForSession(sessionEpoch, event)
            sessionEpoch != null -> emitForSession(sessionEpoch, event)
            else -> emitLifecycle(event)
        }
    }

    private fun emitForSession(sessionEpoch: Long, event: PlayerEvent) {
        eventDispatcher.emitForSession(sessionEpoch, event)
    }

    private fun emitLifecycle(event: PlayerEvent) {
        eventDispatcher.emitLifecycle(event)
    }

    private fun fail(error: PlayerError): PlayerResult.Failure {
        val failingEpoch = session?.epoch
        epoch.invalidate()
        eventDispatcher.endSession()
        session = null
        downloadRate = null
        return attachments.clearForFailure(
            error = error,
            removeListener = { native.removeAnalyticsListener(it) },
            clearTracks = { tracks.clear() },
            onErrorReady = { reported ->
                transition(PlayerState.Error, failingEpoch, allowEndedSession = true)
                if (failingEpoch != null) {
                    eventDispatcher.emitTerminalForSession(failingEpoch, PlayerEvent.ErrorOccurred(reported))
                } else {
                    emitLifecycle(PlayerEvent.ErrorOccurred(reported))
                }
                emitBuffering(failingEpoch, allowEndedSession = true)
            },
        )
    }

    private fun invalid(message: String) = PlayerResult.Failure(PlayerError.InvalidState(message))
    private fun unsupported(message: String) = PlayerResult.Failure(PlayerError.UnsupportedOperation(message))
    private fun superseded() = invalid("The media load was superseded or stopped.")

    private suspend fun <T> command(
        fatal: Boolean = false,
        block: suspend () -> PlayerResult<T>,
    ): PlayerResult<T> = withContext(Dispatchers.Main.immediate) {
        commandMutex.withLock {
            if (epoch.released) return@withLock invalid("The player has been released.")
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val failure = PlayerError.BackendFailure("MediaMP command failed.", error.message)
                if (fatal) fail(failure) else PlayerResult.Failure(failure)
            }
        }
    }
}

private const val ANDROID_MEDIAMP_LOG_TAG = "YanamixMediamp"

/** UI refresh cadence for forward bufferedPosition sampling on Main.immediate (matches desktop 1s cadence). */
private const val ANDROID_BUFFER_POLL_INTERVAL_MILLIS = 1_000L

internal data class AndroidMediampAudioConfiguration(
    val audioAttributes: AudioAttributes,
    val handleAudioFocus: Boolean,
    val handleAudioBecomingNoisy: Boolean,
)

internal fun androidMediampAudioConfiguration(): AndroidMediampAudioConfiguration =
    AndroidMediampAudioConfiguration(
        audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build(),
        handleAudioFocus = true,
        handleAudioBecomingNoisy = true,
    )

internal fun configureAndroidMediampExoPlayerBuilder(
    setAudioAttributes: (AudioAttributes, Boolean) -> Unit,
    setHandleAudioBecomingNoisy: (Boolean) -> Unit,
) {
    val audio = androidMediampAudioConfiguration()
    setAudioAttributes(audio.audioAttributes, audio.handleAudioFocus)
    setHandleAudioBecomingNoisy(audio.handleAudioBecomingNoisy)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun configureAndroidMediampExoPlayerBuilder(builder: ExoPlayer.Builder) {
    configureAndroidMediampExoPlayerBuilder(
        setAudioAttributes = { attributes, handleAudioFocus ->
            builder.setAudioAttributes(attributes, handleAudioFocus)
        },
        setHandleAudioBecomingNoisy = { handleAudioBecomingNoisy ->
            builder.setHandleAudioBecomingNoisy(handleAudioBecomingNoisy)
        },
    )
}

internal data class ExternalPlayWhenReadyOutcome(
    val desiredPlaying: Boolean,
    val shouldEmitPausePosition: Boolean,
    val shouldSyncState: Boolean,
)

internal fun handleExternalPlayWhenReadyChanged(
    playWhenReady: Boolean,
    isLoading: Boolean,
    currentState: PlayerState,
): ExternalPlayWhenReadyOutcome = ExternalPlayWhenReadyOutcome(
    desiredPlaying = playWhenReady,
    shouldEmitPausePosition = !playWhenReady && !isLoading && currentState != PlayerState.Paused,
    shouldSyncState = !playWhenReady && !isLoading,
)

internal fun shouldEmitPositionBeforeStateTransition(
    current: PlayerState,
    next: PlayerState,
): Boolean = next == PlayerState.Paused && current != PlayerState.Paused

private fun logAndroidMediampBackgroundError(message: String, cause: Throwable) {
    try {
        Log.e(ANDROID_MEDIAMP_LOG_TAG, message, cause)
    } catch (_: RuntimeException) {
        // Host JVM unit tests without Robolectric stub android.util.Log with RuntimeException.
        System.err.println("[Yanamix mediamp][error] $message")
    }
}

/**
 * Pure coroutine exception handler factory for [AndroidMediampMediaPlayer.scope].
 * Logs uncaught non-cancellation exceptions and publishes [PlayerEvent.ErrorOccurred] non-blockingly
 * through [eventDispatcher] without acquiring `commandMutex` or blocking `release()`.
 */
internal fun createAndroidMediampExceptionHandler(
    eventDispatcher: AndroidMediampEventDispatcher,
    currentSessionEpoch: () -> Long?,
    isReleased: () -> Boolean,
    logError: (message: String, cause: Throwable) -> Unit = ::logAndroidMediampBackgroundError,
    onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)? = null,
): CoroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
    if (throwable is CancellationException) return@CoroutineExceptionHandler
    val causeSummary = throwable.message ?: throwable::class.qualifiedName
    val message = "Uncaught exception in AndroidMediampMediaPlayer background scope: $causeSummary"
    if (onBackgroundFailure != null) {
        try {
            onBackgroundFailure(message, throwable)
        } catch (_: Throwable) {
            logError(message, throwable)
        }
    } else {
        logError(message, throwable)
    }
    if (isReleased()) return@CoroutineExceptionHandler
    val errorEvent = PlayerEvent.ErrorOccurred(
        PlayerError.BackendFailure(
            message = "Android MediaMP background coroutine failed.",
            cause = causeSummary,
        ),
    )
    val activeEpoch = currentSessionEpoch()
    if (activeEpoch == null || !eventDispatcher.emitForSession(activeEpoch, errorEvent)) {
        eventDispatcher.emitLifecycle(errorEvent)
    }
}

/**
 * Diagnostic overload signal emitted (outside internal locks and without blocking `commandMutex`)
 * when an already-subscribed consumer's irreplaceable checkpoint backlog remains at or above
 * [AndroidMediampEventDispatcher.DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK] after compaction.
 */
internal data class SubscriberOverloadSignal(
    val sessionEpoch: Long?,
    val pendingSize: Int,
    val nextCompactionThreshold: Int,
    val overloadCount: Int,
)

/**
 * Ordered, non-blocking, session-isolated event hub for [AndroidMediampMediaPlayer].
 *
 * Separates **new-subscriber state replay** ([SessionReplayBuffer]) from **already-subscribed
 * consumer reliable delivery** ([SubscriberEventQueue]):
 *
 * - **New-subscriber state replay ([SessionReplayBuffer])**: Strictly O(1) bounded fixed-slot state
 *   snapshot (updated in O(1), zero rescanning) representing the current session's latest state
 *   dimensions in causal order. Never grows unbounded even under synthetic floods of distinct
 *   [PlayerEvent.ActionFailed] or [PlayerEvent.SeekCompleted] events.
 * - **Existing-subscriber reliable delivery ([SubscriberEventQueue])**:
 *   - Coalesces high-frequency [PlayerEvent.PositionChanged] and [PlayerEvent.BufferingChanged]
 *     snapshots in O(1) within the trailing segment (at most 2 slots) while preserving true arrival
 *     order between the two types.
 *   - Preserves **100%** of irreplaceable critical events and checkpoints in exact causal order:
 *     every [PlayerEvent.SeekCompleted], [PlayerEvent.PauseCheckpoint],
 *     `StateChanged(* -> Paused)` (with its causal preceding `PositionChanged`, even if
 *     `BufferingChanged` or other telemetry occurred in between), every playback-interval entry/resume
 *     `StateChanged(* -> Playing)` (including `Paused -> Buffering -> Playing`, `Loading -> Playing`,
 *     and `Paused -> Playing`), `Loading`, terminal `StateChanged` and [PlayerEvent.PlaybackCompleted]
 *     (with their causal preceding `PositionChanged`), [PlayerEvent.ErrorOccurred],
 *     [PlayerEvent.ActionFailed], `TracksChanged(User)`, [PlayerEvent.SourceChanged],
 *     [PlayerEvent.FirstFrameRendered], and [PlayerEvent.SurfaceChanged].
 *   - Under sustained interleaved telemetry/buffering-jitter load exceeding [subscriberCompactionWatermark],
 *     [SubscriberEventQueue.compact] collapses **only** overwritable non-checkpoint telemetry
 *     (superseded intermediate `PositionChanged` not needed by any `Paused`/terminal/completion
 *     transition, intermediate `BufferingChanged`, intermediate `SpeedChanged`, intermediate
 *     `TracksChanged(System)`, and pure `Playing <-> Buffering` network jitter within an active
 *     playing interval).
 *   - **Explicit non-dropping overload handling**: If a stalled consumer accumulates irreplaceable
 *     checkpoints past [subscriberCompactionWatermark], compaction backs off geometrically
 *     (`nextCompactionThreshold = max(baseWatermark, size * 2)`) for amortized O(1) append (never
 *     O(N^2) rescanning) and invokes [onOverload] outside internal locks without silently dropping
 *     critical events or blocking `commandMutex`. Backlog is reclaimed automatically on consumer
 *     recovery (`poll()`), episode switch (`beginSession()`), or exit (`unsubscribe()`).
 * - **Session ownership & unified handover ([PlayerSessionSnapshotSupport])**: Session-scoped
 *   emissions ([emitForSession]), ending-session terminal emissions ([emitTerminalForSession]), and
 *   post-session lifecycle emissions ([emitLifecycle]) update [currentSnapshot] (exposed via
 *   [PlayerSessionSnapshotSupport.currentSessionSnapshot] on [AndroidMediampMediaPlayer]).
 *   [endSession] closes the active epoch without clearing [currentSnapshot] or queued terminal
 *   events so before/after `stop()` and `release()` callers still observe the ending session's full
 *   snapshot. [beginSession] resets [currentSnapshot] to the new load's `sessionEpoch` and clears
 *   both [replay] and every existing subscriber's queue so episode B can never read episode A's
 *   snapshot or receive episode A's backlogged events.
 */
internal class AndroidMediampEventDispatcher(
    private val subscriberCompactionWatermark: Int = DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK,
    private val onOverload: ((SubscriberOverloadSignal) -> Unit)? = null,
) {
    init {
        require(subscriberCompactionWatermark >= MIN_COMPACTION_WATERMARK) {
            "subscriberCompactionWatermark must be >= $MIN_COMPACTION_WATERMARK: $subscriberCompactionWatermark"
        }
    }

    private val lock = Any()
    private val replay = SessionReplayBuffer()
    private val subscribers = LinkedHashSet<Subscriber>()
    private var activeSessionEpoch: Long? = null
    private var lastEndedSessionEpoch: Long? = null
    private var currentSnapshot: PlayerSessionSnapshot = PlayerSessionSnapshot(sessionEpoch = 0L)

    val events: Flow<PlayerEvent> = flow {
        val subscriber = subscribe()
        try {
            while (true) {
                while (true) {
                    val next = poll(subscriber) ?: break
                    emit(next)
                }
                subscriber.signal.receive()
            }
        } finally {
            unsubscribe(subscriber)
        }
    }

    /**
     * Starts a new playback session [sessionEpoch] (using the load's epoch). Resets
     * [currentSnapshot] to the new empty session so the incoming episode can never read the
     * previous episode's snapshot, and clears both [replay] and all existing subscriber queues so
     * paused consumers resuming after an episode switch cannot deliver stale events to the new bridge.
     */
    fun beginSession(sessionEpoch: Long) {
        synchronized(lock) {
            activeSessionEpoch = sessionEpoch
            lastEndedSessionEpoch = null
            currentSnapshot = PlayerSessionSnapshot(sessionEpoch = sessionEpoch)
            replay.clear()
            for (subscriber in subscribers) {
                subscriber.queue.clear()
            }
        }
    }

    /**
     * Ends the active playback session without clearing [currentSnapshot], [replay], or existing
     * subscriber queues, allowing callers before/after `stop()` and `release()` to read the ending
     * session's snapshot and allowing consumers that resume before the next [beginSession] to still
     * observe the ended session's terminal events.
     */
    fun endSession(): PlayerSessionSnapshot = synchronized(lock) {
        val currentEpoch = activeSessionEpoch
        if (currentEpoch != null) {
            activeSessionEpoch = null
            lastEndedSessionEpoch = currentEpoch
        }
        currentSnapshot
    }

    /**
     * Publishes a session-scoped event only if [sessionEpoch] still matches the active session.
     * Returns `true` if accepted, or `false` if dropped because the session was superseded/ended.
     */
    fun emitForSession(sessionEpoch: Long, event: PlayerEvent): Boolean {
        val plan = synchronized(lock) {
            if (activeSessionEpoch != sessionEpoch) return false
            currentSnapshot = updateSessionSnapshot(currentSnapshot, event)
            dispatchLocked(event)
        }
        finishDispatch(plan)
        return true
    }

    /**
     * Publishes a terminal/teardown event belonging to [sessionEpoch] (such as `Stopped`, `Error`,
     * `ErrorOccurred`, or post-detach `BufferingChanged`). Accepted only while [sessionEpoch] is
     * still active or is the most recently ended session before a newer [beginSession] starts.
     */
    fun emitTerminalForSession(sessionEpoch: Long, event: PlayerEvent): Boolean {
        val plan = synchronized(lock) {
            val isActive = activeSessionEpoch == sessionEpoch
            val isJustEnded = activeSessionEpoch == null && lastEndedSessionEpoch == sessionEpoch
            if (!isActive && !isJustEnded) return false
            currentSnapshot = updateSessionSnapshot(currentSnapshot, event)
            dispatchLocked(event)
        }
        finishDispatch(plan)
        return true
    }

    /**
     * Publishes a player-level lifecycle event (e.g. Released, or pre-session/release Error)
     * outside an active session. Never suspends and never drops critical events.
     */
    fun emitLifecycle(event: PlayerEvent) {
        val plan = synchronized(lock) {
            if (activeSessionEpoch == null) {
                currentSnapshot = updateSessionSnapshot(currentSnapshot, event)
            }
            dispatchLocked(event)
        }
        finishDispatch(plan)
    }

    fun currentSessionSnapshot(): PlayerSessionSnapshot = synchronized(lock) {
        currentSnapshot
    }

    internal fun replaySnapshot(): List<PlayerEvent> = synchronized(lock) {
        replay.snapshot()
    }

    internal fun maxSubscriberQueueSize(): Int = synchronized(lock) {
        subscribers.maxOfOrNull { it.queue.size } ?: 0
    }

    internal fun totalSubscriberCompactionCount(): Int = synchronized(lock) {
        subscribers.sumOf { it.queue.compactionCount }
    }

    internal fun totalSubscriberOverloadCount(): Int = synchronized(lock) {
        subscribers.sumOf { it.queue.overloadCount }
    }

    internal fun hasOverloadedSubscriber(): Boolean = synchronized(lock) {
        subscribers.any { it.queue.isOverloaded }
    }

    private fun updateSessionSnapshot(
        current: PlayerSessionSnapshot,
        event: PlayerEvent,
    ): PlayerSessionSnapshot = when (event) {
        is PlayerEvent.PositionChanged -> current.copy(latestPosition = event.position.position)
        is PlayerEvent.SeekCompleted -> current.copy(latestPosition = event.position.position)
        is PlayerEvent.PauseCheckpoint -> current.copy(latestPosition = event.position.position)
        is PlayerEvent.TracksChanged -> if (event.origin == TrackChangeOrigin.User) {
            current.copy(latestUserTrackSelection = event)
        } else {
            current
        }
        is PlayerEvent.StateChanged -> {
            val playingObserved = current.playingObserved || event.to == PlayerState.Playing
            val terminalEvent = if (
                event.to == PlayerState.Stopped ||
                event.to == PlayerState.Error ||
                event.to == PlayerState.Released
            ) {
                event
            } else {
                current.terminalEvent
            }
            current.copy(
                playingObserved = playingObserved,
                terminalEvent = terminalEvent,
            )
        }
        is PlayerEvent.PlaybackCompleted -> current.copy(terminalEvent = event)
        is PlayerEvent.ErrorOccurred -> current.copy(terminalEvent = event)
        is PlayerEvent.BufferingChanged,
        is PlayerEvent.SourceChanged,
        is PlayerEvent.SurfaceChanged,
        is PlayerEvent.SpeedChanged,
        is PlayerEvent.FirstFrameRendered,
        is PlayerEvent.ActionFailed,
        -> current
    }

    private data class DispatchPlan(
        val signals: List<Channel<Unit>>,
        val overloadSignal: SubscriberOverloadSignal?,
    )

    private fun dispatchLocked(event: PlayerEvent): DispatchPlan {
        replay.record(event)
        var maxOverload: SubscriberOverloadSignal? = null
        val epoch = currentSnapshot.sessionEpoch.takeIf { it > 0L }
        val signals = if (subscribers.isEmpty()) {
            emptyList()
        } else {
            ArrayList<Channel<Unit>>(subscribers.size).also { list ->
                for (subscriber in subscribers) {
                    val signal = subscriber.queue.enqueue(event, epoch)
                    if (signal != null && (maxOverload == null || signal.pendingSize > maxOverload.pendingSize)) {
                        maxOverload = signal
                    }
                    list.add(subscriber.signal)
                }
            }
        }
        return DispatchPlan(signals = signals, overloadSignal = maxOverload)
    }

    private fun finishDispatch(plan: DispatchPlan) {
        for (i in 0 until plan.signals.size) {
            plan.signals[i].trySend(Unit)
        }
        plan.overloadSignal?.let { onOverload?.invoke(it) }
    }

    private fun subscribe(): Subscriber = synchronized(lock) {
        val subscriber = Subscriber(
            SubscriberEventQueue(
                baseWatermark = subscriberCompactionWatermark,
                initialItems = replay.snapshot(),
            ),
        )
        subscribers.add(subscriber)
        subscriber
    }

    private fun poll(subscriber: Subscriber): PlayerEvent? = synchronized(lock) {
        subscriber.queue.poll()
    }

    private fun unsubscribe(subscriber: Subscriber) {
        synchronized(lock) {
            subscribers.remove(subscriber)
            subscriber.queue.clear()
        }
        subscriber.signal.close()
    }

    private class Subscriber(
        val queue: SubscriberEventQueue,
    ) {
        val signal = Channel<Unit>(Channel.CONFLATED)
    }

    /**
     * Strictly O(1)-bounded state-replay buffer for **new/late subscribers** joining mid-session.
     * Every [record] updates fixed state slots in O(1) without scanning or compaction loops.
     */
    private class SessionReplayBuffer {
        private data class Entry(val seq: Long, val event: PlayerEvent)

        private var nextSeq: Long = 0L
        private var latestPositionSinceAnchor: Entry? = null
        private var firstLoading: Entry? = null
        private var firstPlaying: Entry? = null
        private var latestNonTerminalState: Entry? = null
        private var positionBeforePaused: Entry? = null
        private var latestTerminalState: Entry? = null
        private var positionBeforeTerminal: Entry? = null
        private var latestPosition: Entry? = null
        private var latestBuffering: Entry? = null
        private var latestSource: Entry? = null
        private var latestSystemTracks: Entry? = null
        private var latestUserTracks: Entry? = null
        private var firstFrameRendered: Entry? = null
        private var latestSpeed: Entry? = null
        private var latestSurface: Entry? = null
        private var latestSeekCompleted: Entry? = null
        private var latestPauseCheckpoint: Entry? = null
        private var playbackCompleted: Entry? = null
        private var latestErrorOccurred: Entry? = null
        private var latestActionFailed: Entry? = null

        fun record(event: PlayerEvent) {
            val entry = Entry(nextSeq++, event)
            if (event is PlayerEvent.PositionChanged) {
                latestPosition = entry
                latestPositionSinceAnchor = entry
                return
            }
            when (event) {
                is PlayerEvent.BufferingChanged -> latestBuffering = entry
                is PlayerEvent.SourceChanged -> latestSource = entry
                is PlayerEvent.TracksChanged -> {
                    if (event.origin == TrackChangeOrigin.User) {
                        latestUserTracks = entry
                    } else {
                        latestSystemTracks = entry
                    }
                }
                is PlayerEvent.FirstFrameRendered -> if (firstFrameRendered == null) firstFrameRendered = entry
                is PlayerEvent.SpeedChanged -> latestSpeed = entry
                is PlayerEvent.SurfaceChanged -> latestSurface = entry
                is PlayerEvent.SeekCompleted -> {
                    latestSeekCompleted = entry
                    latestPositionSinceAnchor = null
                }
                is PlayerEvent.PauseCheckpoint -> {
                    latestPauseCheckpoint = entry
                    latestPositionSinceAnchor = null
                }
                is PlayerEvent.PlaybackCompleted -> {
                    playbackCompleted = entry
                    if (positionBeforeTerminal == null) {
                        positionBeforeTerminal = latestPositionSinceAnchor
                    }
                }
                is PlayerEvent.ErrorOccurred -> latestErrorOccurred = entry
                is PlayerEvent.ActionFailed -> latestActionFailed = entry
                is PlayerEvent.StateChanged -> {
                    if (event.to == PlayerState.Loading && firstLoading == null) {
                        firstLoading = entry
                    }
                    if (event.to == PlayerState.Playing && firstPlaying == null) {
                        firstPlaying = entry
                    }
                    if (event.to.isTerminalState()) {
                        latestTerminalState = entry
                        positionBeforeTerminal = latestPositionSinceAnchor
                    } else {
                        latestNonTerminalState = entry
                        positionBeforePaused = if (event.to == PlayerState.Paused) {
                            latestPositionSinceAnchor
                        } else {
                            null
                        }
                    }
                }
                is PlayerEvent.PositionChanged -> Unit
            }
        }

        fun clear() {
            nextSeq = 0L
            latestPositionSinceAnchor = null
            firstLoading = null
            firstPlaying = null
            latestNonTerminalState = null
            positionBeforePaused = null
            latestTerminalState = null
            positionBeforeTerminal = null
            latestPosition = null
            latestBuffering = null
            latestSource = null
            latestSystemTracks = null
            latestUserTracks = null
            firstFrameRendered = null
            latestSpeed = null
            latestSurface = null
            latestSeekCompleted = null
            latestPauseCheckpoint = null
            playbackCompleted = null
            latestErrorOccurred = null
            latestActionFailed = null
        }

        fun snapshot(): List<PlayerEvent> {
            val entries = ArrayList<Entry>(MAX_REPLAY_SLOTS)
            fun addIfPresent(entry: Entry?) {
                if (entry != null) entries.add(entry)
            }
            addIfPresent(firstLoading)
            addIfPresent(firstPlaying)
            addIfPresent(latestNonTerminalState)
            addIfPresent(positionBeforePaused)
            addIfPresent(latestTerminalState)
            addIfPresent(positionBeforeTerminal)
            addIfPresent(latestPosition)
            addIfPresent(latestBuffering)
            addIfPresent(latestSource)
            addIfPresent(latestSystemTracks)
            addIfPresent(latestUserTracks)
            addIfPresent(firstFrameRendered)
            addIfPresent(latestSpeed)
            addIfPresent(latestSurface)
            addIfPresent(latestSeekCompleted)
            addIfPresent(latestPauseCheckpoint)
            addIfPresent(playbackCompleted)
            addIfPresent(latestErrorOccurred)
            addIfPresent(latestActionFailed)
            if (entries.isEmpty()) return emptyList()
            entries.sortBy { it.seq }
            val result = ArrayList<PlayerEvent>(entries.size)
            var lastSeq = -1L
            for (entry in entries) {
                if (entry.seq != lastSeq) {
                    result.add(entry.event)
                    lastSeq = entry.seq
                }
            }
            return result
        }
    }

    /**
     * Ordered reliable delivery queue for an **already-subscribed** consumer.
     *
     * - Trailing [PlayerEvent.PositionChanged] and [PlayerEvent.BufferingChanged] are coalesced in
     *   O(1) in-place.
     * - On overload (`size > nextCompactionThreshold`), [compact] collapses **only** overwritable
     *   non-checkpoint telemetry and never drops any irreplaceable checkpoint or critical event.
     * - If irreplaceable events still occupy more than half of [nextCompactionThreshold] after
     *   compaction, [nextCompactionThreshold] backs off geometrically (`size * 2`) so sustained
     *   bursts of distinct irreplaceable events (e.g. distinct `ActionFailed`) stay amortized O(1)
     *   per append instead of rescanning on every append, while raising explicit overload telemetry
     *   ([overloadCount] / [isOverloaded]) whenever `size >= baseWatermark`.
     */
    private class SubscriberEventQueue(
        private val baseWatermark: Int,
        initialItems: List<PlayerEvent> = emptyList(),
    ) {
        private val items: ArrayDeque<PlayerEvent> = ArrayDeque(initialItems)
        private var nextCompactionThreshold: Int = baseWatermark
        private var trailingPositionIndex: Int = -1
        private var trailingBufferingIndex: Int = -1

        val size: Int get() = items.size
        var compactionCount: Int = 0
            private set
        var overloadCount: Int = 0
            private set
        var isOverloaded: Boolean = false
            private set

        init {
            recomputeTrailingIndices()
        }

        fun enqueue(event: PlayerEvent, sessionEpoch: Long?): SubscriberOverloadSignal? {
            when (event) {
                is PlayerEvent.PositionChanged -> {
                    if (trailingPositionIndex >= 0) {
                        if (trailingBufferingIndex > trailingPositionIndex) {
                            // Keep true arrival order [BufferingChanged, PositionChanged] in O(1)
                            // while preserving 2-slot coalescing for pure position/buffering streams.
                            items[trailingPositionIndex] = items[trailingBufferingIndex]
                            items[trailingBufferingIndex] = event
                            val previousPositionIndex = trailingPositionIndex
                            trailingPositionIndex = trailingBufferingIndex
                            trailingBufferingIndex = previousPositionIndex
                        } else {
                            items[trailingPositionIndex] = event
                        }
                    } else {
                        trailingPositionIndex = items.size
                        items.addLast(event)
                    }
                }
                is PlayerEvent.BufferingChanged -> {
                    if (trailingBufferingIndex >= 0) {
                        if (trailingPositionIndex > trailingBufferingIndex) {
                            items[trailingBufferingIndex] = items[trailingPositionIndex]
                            items[trailingPositionIndex] = event
                            val previousBufferingIndex = trailingBufferingIndex
                            trailingBufferingIndex = trailingPositionIndex
                            trailingPositionIndex = previousBufferingIndex
                        } else {
                            items[trailingBufferingIndex] = event
                        }
                    } else {
                        trailingBufferingIndex = items.size
                        items.addLast(event)
                    }
                }
                else -> {
                    items.addLast(event)
                    trailingPositionIndex = -1
                    trailingBufferingIndex = -1
                }
            }
            return if (items.size > nextCompactionThreshold) {
                compact(sessionEpoch)
            } else {
                null
            }
        }

        fun poll(): PlayerEvent? {
            if (items.isEmpty()) return null
            val event = items.removeFirst()
            if (trailingPositionIndex >= 0) trailingPositionIndex--
            if (trailingBufferingIndex >= 0) trailingBufferingIndex--
            if (items.size <= baseWatermark) {
                nextCompactionThreshold = baseWatermark
                isOverloaded = false
            }
            return event
        }

        fun clear() {
            items.clear()
            trailingPositionIndex = -1
            trailingBufferingIndex = -1
            nextCompactionThreshold = baseWatermark
            isOverloaded = false
        }

        private fun compact(sessionEpoch: Long?): SubscriberOverloadSignal? {
            val keep = BooleanArray(items.size)
            var anyStateSeen = false
            var playingIntervalActive = false
            var lastNonTerminalStateIndex = -1
            var lastPositionIndex = -1
            var lastPositionSinceAnchor = -1
            var lastBufferingIndex = -1
            var lastSpeedIndex = -1
            var lastSystemTracksIndex = -1

            for (i in 0 until items.size) {
                when (val event = items[i]) {
                    is PlayerEvent.PositionChanged -> {
                        lastPositionIndex = i
                        lastPositionSinceAnchor = i
                    }
                    is PlayerEvent.BufferingChanged -> lastBufferingIndex = i
                    is PlayerEvent.SpeedChanged -> lastSpeedIndex = i
                    is PlayerEvent.TracksChanged -> {
                        if (event.origin == TrackChangeOrigin.User) {
                            keep[i] = true
                        } else {
                            lastSystemTracksIndex = i
                        }
                    }
                    // Explicit position checkpoints carry their own PlayerPosition, superseding earlier ticks.
                    is PlayerEvent.SeekCompleted,
                    is PlayerEvent.PauseCheckpoint,
                    -> {
                        keep[i] = true
                        lastPositionSinceAnchor = -1
                    }
                    // Completion depends on the most recent causal PositionChanged before it.
                    is PlayerEvent.PlaybackCompleted -> {
                        keep[i] = true
                        if (lastPositionSinceAnchor >= 0) {
                            keep[lastPositionSinceAnchor] = true
                        }
                    }
                    // Every user action, lifecycle boundary, and error is irreplaceable.
                    is PlayerEvent.SourceChanged,
                    is PlayerEvent.SurfaceChanged,
                    is PlayerEvent.FirstFrameRendered,
                    is PlayerEvent.ErrorOccurred,
                    is PlayerEvent.ActionFailed,
                    -> keep[i] = true
                    is PlayerEvent.StateChanged -> {
                        if (!anyStateSeen) {
                            anyStateSeen = true
                            if (event.from == PlayerState.Playing) {
                                playingIntervalActive = true
                            }
                        }
                        if (event.to.isTerminalState()) {
                            keep[i] = true
                            playingIntervalActive = false
                            if (lastPositionSinceAnchor >= 0) {
                                keep[lastPositionSinceAnchor] = true
                            }
                        } else {
                            lastNonTerminalStateIndex = i
                            when (event.to) {
                                PlayerState.Paused -> {
                                    keep[i] = true
                                    playingIntervalActive = false
                                    if (lastPositionSinceAnchor >= 0) {
                                        keep[lastPositionSinceAnchor] = true
                                    }
                                }
                                PlayerState.Loading -> {
                                    keep[i] = true
                                    playingIntervalActive = false
                                }
                                PlayerState.Idle -> {
                                    playingIntervalActive = false
                                }
                                PlayerState.Playing -> {
                                    if (!playingIntervalActive || event.from != PlayerState.Buffering) {
                                        playingIntervalActive = true
                                        keep[i] = true
                                        if (lastPositionSinceAnchor >= 0) {
                                            keep[lastPositionSinceAnchor] = true
                                        }
                                    }
                                }
                                // Pure Playing <-> Buffering oscillation within the same playing interval
                                // is overwritable telemetry; the latest non-terminal state is preserved below.
                                else -> Unit
                            }
                        }
                    }
                }
            }

            fun mark(index: Int) {
                if (index >= 0) keep[index] = true
            }

            mark(lastNonTerminalStateIndex)
            mark(lastPositionIndex)
            mark(lastBufferingIndex)
            mark(lastSpeedIndex)
            mark(lastSystemTracksIndex)

            val compacted = ArrayDeque<PlayerEvent>(keep.count { it })
            for (i in 0 until items.size) {
                if (keep[i]) compacted.addLast(items[i])
            }
            items.clear()
            items.addAll(compacted)
            recomputeTrailingIndices()
            compactionCount++

            nextCompactionThreshold = if (items.size * 2 > nextCompactionThreshold) {
                maxOf(baseWatermark, items.size * 2)
            } else if (items.size <= baseWatermark) {
                baseWatermark
            } else {
                nextCompactionThreshold
            }

            return if (items.size >= baseWatermark) {
                overloadCount++
                isOverloaded = true
                SubscriberOverloadSignal(
                    sessionEpoch = sessionEpoch,
                    pendingSize = items.size,
                    nextCompactionThreshold = nextCompactionThreshold,
                    overloadCount = overloadCount,
                )
            } else {
                isOverloaded = false
                null
            }
        }

        private fun recomputeTrailingIndices() {
            trailingPositionIndex = -1
            trailingBufferingIndex = -1
            for (i in items.size - 1 downTo 0) {
                when (items[i]) {
                    is PlayerEvent.PositionChanged -> if (trailingPositionIndex < 0) trailingPositionIndex = i
                    is PlayerEvent.BufferingChanged -> if (trailingBufferingIndex < 0) trailingBufferingIndex = i
                    else -> break
                }
            }
        }
    }

    companion object {
        const val MAX_REPLAY_SLOTS = 19
        const val DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK = 64
        private const val MIN_COMPACTION_WATERMARK = 16

        private fun PlayerState.isTerminalState(): Boolean = when (this) {
            PlayerState.Stopped,
            PlayerState.Completed,
            PlayerState.Error,
            PlayerState.Released,
            -> true
            else -> false
        }
    }
}

/**
 * Tracks the active ExoPlayer analytics listener and observer job for a single load epoch.
 * Both [detach] and [clearForFailure] clear references before invoking native removal or
 * coroutine cancellation so re-entrant or subsequent cleanups cannot double-remove.
 */
internal class AndroidMediampAttachments<L : Any> {
    var frameListener: L? = null
        private set
    var observers: Job? = null
        private set

    fun installFrameListener(listener: L) {
        frameListener = listener
    }

    fun attachObservers(job: Job) {
        observers = job
    }

    suspend fun detach(removeListener: (L) -> Unit) {
        val listener = frameListener
        frameListener = null
        val previous = observers
        observers = null
        try {
            listener?.let(removeListener)
        } finally {
            previous?.cancelAndJoin()
        }
    }

    fun clearForFailure(
        error: PlayerError,
        removeListener: (L) -> Unit,
        clearTracks: () -> Unit,
        onErrorReady: (PlayerError) -> Unit,
    ): PlayerResult.Failure {
        val listener = frameListener
        frameListener = null
        val previous = observers
        observers = null
        val reported = try {
            listener?.let(removeListener)
            clearTracks()
            error
        } catch (cleanupError: Exception) {
            PlayerError.BackendFailure(
                "MediaMP fatal error cleanup failed.",
                "${error.code}: ${error.message}; cleanup: ${cleanupError.message}",
            )
        }
        onErrorReady(reported)
        // Use non-suspending cancel() after emitting the error state so PlaybackEvent.ErrorOccurred
        // invoked from inside observe() cancels itself and sibling coroutines without deadlocking.
        previous?.cancel()
        return PlayerResult.Failure(reported)
    }
}

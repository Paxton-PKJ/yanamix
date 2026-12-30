@file:OptIn(org.openani.mediamp.ExperimentalMediampApi::class, org.openani.mediamp.InternalMediampApi::class)

package me.paxton.yanamix.videoplayer.backend.mediamp

import android.content.Context
import androidx.media3.common.C
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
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
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AndroidMediampMediaPlayer(
    context: Context,
    override val capabilities: PlayerCapabilities,
) : MediaPlayer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val delegate: ExoPlayerMediampPlayer = ExoPlayerMediampPlayer(context.applicationContext, scope.coroutineContext)
    private val native get() = delegate.impl
    private val tracks = AndroidMediampTracks(delegate)
    private val commandMutex = Mutex()
    private val epoch = AndroidMediampMediaPlayerEpoch()
    private val mutableState = MutableStateFlow(PlayerState.Idle)
    override val state: StateFlow<PlayerState> = mutableState.asStateFlow()

    // Non-blocking, session-isolated event hub: coalesces high-frequency PositionChanged and
    // BufferingChanged snapshots between critical events while reliably delivering every critical
    // event in causal order without blocking commandMutex or growing an unbounded tick backlog.
    private val eventDispatcher = AndroidMediampEventDispatcher()
    override val events: Flow<PlayerEvent> = eventDispatcher.events

    private var session: Session? = null
    private val attachments = AndroidMediampAttachments<AnalyticsListener>()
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
            val data = tracks.mediaData(source, merged)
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
                if (firstFrame) emitForSession(next.epoch, PlayerEvent.FirstFrameRendered)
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
                            transition(PlayerState.Stopped)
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
        updateState()
        PlayerResult.Success(Unit)
    }

    override suspend fun stop(): PlayerResult<Unit> = command(fatal = true) {
        // Capture and publish the final playback position before detaching and stopping ExoPlayer
        // so episode switches and explicit stops report the accurate outgoing position before Stopped.
        emitFinalPositionIfActive()
        detach()
        delegate.stopPlayback()
        tracks.clear()
        transition(PlayerState.Stopped)
        emitBuffering()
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
                        is PlaybackEvent.ExternalPlayWhenReadyChanged -> desiredPlaying = event.value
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
                    if (epoch.owns(active.epoch) && !epoch.loading) emitPosition(active.epoch)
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
                    if (epoch.ready(active.epoch, periods)) emitForSession(active.epoch, PlayerEvent.FirstFrameRendered)
                }
                if (epoch.rendered(active.epoch, periodUid)) emitForSession(active.epoch, PlayerEvent.FirstFrameRendered)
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
        attachments.detach { native.removeAnalyticsListener(it) }
    }

    private fun complete(active: Session) {
        if (active.completionEmitted) return
        active.completionEmitted = true
        emitPosition(active.epoch)
        transition(PlayerState.Completed, active.epoch)
        emitForSession(active.epoch, PlayerEvent.PlaybackCompleted)
    }

    private fun updateState(sessionEpoch: Long? = session?.epoch) {
        val activeEpoch = sessionEpoch ?: return
        if (epoch.owns(activeEpoch) && !epoch.loading) {
            transition(androidMediampState(delegate.state.value), activeEpoch)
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

    private fun emitBuffering(sessionEpoch: Long? = null) {
        val event = PlayerEvent.BufferingChanged(
            PlayerBufferingState(
                isBuffering = epoch.loading || (epoch.current != null && delegate.state.value.isBuffering),
                // ExoPlayer's bufferedPosition is only a forward extent; it does not prove the
                // public API's locally seekable ranges (evicted data must not be advertised).
                cachedRanges = null,
                downloadRateBytesPerSec = downloadRate,
            ),
        )
        if (sessionEpoch != null) emitForSession(sessionEpoch, event) else emitLifecycle(event)
    }

    private fun emitTracks(active: Session, origin: TrackChangeOrigin) =
        emitForSession(active.epoch, PlayerEvent.TracksChanged(active.tracks, active.selected, origin))

    private fun transition(next: PlayerState, sessionEpoch: Long? = null) {
        val previous = mutableState.value
        if (previous == next) return
        mutableState.value = next
        val event = PlayerEvent.StateChanged(previous, next)
        if (sessionEpoch != null) emitForSession(sessionEpoch, event) else emitLifecycle(event)
    }

    private fun emitForSession(sessionEpoch: Long, event: PlayerEvent) {
        eventDispatcher.emitForSession(sessionEpoch, event)
    }

    private fun emitLifecycle(event: PlayerEvent) {
        eventDispatcher.emitLifecycle(event)
    }

    private fun fail(error: PlayerError): PlayerResult.Failure {
        epoch.invalidate()
        eventDispatcher.endSession()
        session = null
        downloadRate = null
        return attachments.clearForFailure(
            error = error,
            removeListener = { native.removeAnalyticsListener(it) },
            clearTracks = { tracks.clear() },
            onErrorReady = { reported ->
                transition(PlayerState.Error)
                emitLifecycle(PlayerEvent.ErrorOccurred(reported))
                emitBuffering()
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

/**
 * Ordered, non-blocking, session-isolated event hub for [AndroidMediampMediaPlayer].
 *
 * - High-frequency snapshots ([PlayerEvent.PositionChanged] and [PlayerEvent.BufferingChanged])
 *   are coalesced in place within the trailing segment after the latest critical event, preventing
 *   unbounded backlog growth while a collector is stalled on slow I/O.
 * - Critical events (all other [PlayerEvent] variants) are never dropped and close the preceding
 *   coalescing segment, preserving exact causal order (e.g., final [PlayerEvent.PositionChanged]
 *   is delivered strictly before [PlayerEvent.StateChanged] to Paused/Stopped/Completed).
 * - Session-scoped emissions ([emitForSession]) are atomically gated by [activeSessionEpoch] so
 *   late callbacks from a superseded or ended session never pollute a new session. Starting a new
 *   session ([beginSession]) resets the replay buffer so late subscribers only observe the current
 *   session.
 */
internal class AndroidMediampEventDispatcher {
    private val lock = Any()
    private val replay = CoalescingEventQueue()
    private val subscribers = LinkedHashSet<Subscriber>()
    private var activeSessionEpoch: Long? = null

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

    fun beginSession(sessionEpoch: Long) {
        synchronized(lock) {
            activeSessionEpoch = sessionEpoch
            replay.clear()
        }
    }

    fun endSession() {
        synchronized(lock) {
            activeSessionEpoch = null
        }
    }

    /**
     * Publishes a session-scoped event only if [sessionEpoch] still matches the active session.
     * Returns `true` if accepted, or `false` if dropped because the session was superseded/ended.
     */
    fun emitForSession(sessionEpoch: Long, event: PlayerEvent): Boolean {
        synchronized(lock) {
            if (activeSessionEpoch != sessionEpoch) return false
            dispatchLocked(event)
            return true
        }
    }

    /**
     * Publishes a player-level lifecycle event (e.g. Stopped, Error, Released) outside an active
     * session. Never suspends and never drops critical events.
     */
    fun emitLifecycle(event: PlayerEvent) {
        synchronized(lock) {
            dispatchLocked(event)
        }
    }

    internal fun replaySnapshot(): List<PlayerEvent> = synchronized(lock) {
        replay.snapshot()
    }

    internal fun maxSubscriberQueueSize(): Int = synchronized(lock) {
        subscribers.maxOfOrNull { it.queue.size } ?: 0
    }

    private fun dispatchLocked(event: PlayerEvent) {
        replay.enqueue(event)
        for (subscriber in subscribers) {
            subscriber.queue.enqueue(event)
            subscriber.signal.trySend(Unit)
        }
    }

    private fun subscribe(): Subscriber = synchronized(lock) {
        val subscriber = Subscriber(replay.copy())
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
            subscriber.signal.close()
        }
    }

    private class Subscriber(
        val queue: CoalescingEventQueue,
    ) {
        val signal = Channel<Unit>(Channel.CONFLATED)
    }

    private class CoalescingEventQueue(
        private val items: ArrayDeque<PlayerEvent> = ArrayDeque(),
        private var trailingPositionIndex: Int = -1,
        private var trailingBufferingIndex: Int = -1,
    ) {
        val size: Int get() = items.size

        fun enqueue(event: PlayerEvent) {
            when (event) {
                is PlayerEvent.PositionChanged -> {
                    if (trailingPositionIndex >= 0) {
                        items[trailingPositionIndex] = event
                    } else {
                        trailingPositionIndex = items.size
                        items.addLast(event)
                    }
                }
                is PlayerEvent.BufferingChanged -> {
                    if (trailingBufferingIndex >= 0) {
                        items[trailingBufferingIndex] = event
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
        }

        fun poll(): PlayerEvent? {
            if (items.isEmpty()) return null
            val event = items.removeFirst()
            if (trailingPositionIndex >= 0) trailingPositionIndex--
            if (trailingBufferingIndex >= 0) trailingBufferingIndex--
            return event
        }

        fun clear() {
            items.clear()
            trailingPositionIndex = -1
            trailingBufferingIndex = -1
        }

        fun snapshot(): List<PlayerEvent> = items.toList()

        fun copy(): CoalescingEventQueue = CoalescingEventQueue(
            items = ArrayDeque(items),
            trailingPositionIndex = trailingPositionIndex,
            trailingBufferingIndex = trailingBufferingIndex,
        )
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

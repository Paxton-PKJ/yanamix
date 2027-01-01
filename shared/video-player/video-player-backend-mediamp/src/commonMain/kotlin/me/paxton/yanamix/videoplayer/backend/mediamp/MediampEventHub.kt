package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

/**
 * Diagnostic overload signal emitted (outside internal locks and without blocking `commandMutex`)
 * when an already-subscribed consumer's irreplaceable checkpoint backlog remains at or above
 * [MediampEventHub.DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK] (or the configured watermark) after compaction.
 */
internal data class SubscriberOverloadSignal(
    val sessionEpoch: Long?,
    val pendingSize: Int,
    val nextCompactionThreshold: Int,
    val overloadCount: Int,
)

/**
 * Shared ordered, non-suspending, session-isolated event hub for Android and Desktop MediaMP backends.
 *
 * Separates **new-subscriber state replay** ([SessionReplayBuffer]) from **already-subscribed
 * consumer reliable delivery** ([SubscriberEventQueue]):
 *
 * - **Non-suspending emission**: Every `emit*`, `beginSession`, and `endSession` call executes under
 *   a short [MediampLock] critical section and wakes subscribers / invokes [onOverload] strictly
 *   outside the lock, avoiding deadlocks under `commandMutex`, `bufferingMutex`, or `stateMutex`
 *   and preventing reentrant/unconfined subscriber races.
 * - **New-subscriber state replay ([SessionReplayBuffer])**: Strictly O(1) bounded fixed-slot state
 *   snapshot (updated in O(1), zero rescanning) representing the current session's latest state
 *   dimensions in causal order. Preserves the player-level [PlayerEvent.SurfaceChanged] anchor across
 *   [beginSession] so late UI subscribers on Desktop still observe the active surface binding.
 * - **Existing-subscriber reliable delivery ([SubscriberEventQueue])**:
 *   - Coalesces trailing high-frequency [PlayerEvent.PositionChanged] and
 *     [PlayerEvent.BufferingChanged] snapshots in O(1) (at most 2 trailing slots) while preserving
 *     true arrival order between the two types.
 *   - Preserves **100%** of irreplaceable critical events and checkpoints in exact causal order:
 *     every [PlayerEvent.SeekCompleted], [PlayerEvent.PauseCheckpoint],
 *     `StateChanged(* -> Paused)` (with its causal preceding `PositionChanged`, even if
 *     `BufferingChanged` or other telemetry occurred in between), every playback-interval entry/resume
 *     `StateChanged(* -> Playing)` (including `Paused -> Buffering -> Playing`, `Loading -> Playing`,
 *     and `Paused -> Playing`), `Loading`, terminal `StateChanged` and [PlayerEvent.PlaybackCompleted]
 *     (with their causal preceding `PositionChanged`), [PlayerEvent.ErrorOccurred],
 *     [PlayerEvent.ActionFailed], `TracksChanged(User)`, [PlayerEvent.SourceChanged],
 *     [PlayerEvent.FirstFrameRendered], and [PlayerEvent.SurfaceChanged].
 *   - Under sustained interleaved telemetry/buffering-jitter load exceeding
 *     [subscriberCompactionWatermark], [SubscriberEventQueue.compact] collapses **only** overwritable
 *     non-checkpoint telemetry.
 *   - **Explicit non-dropping overload handling**: If a stalled consumer accumulates irreplaceable
 *     checkpoints past [subscriberCompactionWatermark], compaction backs off geometrically
 *     (`nextCompactionThreshold = max(baseWatermark, size * 2)`) for amortized O(1) append and
 *     invokes [onOverload] outside internal locks without silently dropping critical events.
 * - **Session ownership & unified handover ([PlayerSessionSnapshot])**:
 *   - [beginSession] takes the load gate's `sessionEpoch` as the single source of truth, returns the
 *     outgoing session's [PlayerSessionSnapshot], resets [currentSnapshot] to the new `sessionEpoch`,
 *     and clears prior-session entries from [replay] and all existing subscriber queues while
 *     retaining the player-level [PlayerEvent.SurfaceChanged] anchor.
 *   - [endSession] closes the active epoch without clearing [currentSnapshot], [replay], or queued
 *     terminal events so before/after `stop()` and `release()` callers still observe the ending
 *     session's full snapshot.
 */
internal class MediampEventHub(
    private val subscriberCompactionWatermark: Int = DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK,
    private val onOverload: ((SubscriberOverloadSignal) -> Unit)? = null,
) {
    init {
        require(subscriberCompactionWatermark >= MIN_COMPACTION_WATERMARK) {
            "subscriberCompactionWatermark must be >= $MIN_COMPACTION_WATERMARK: $subscriberCompactionWatermark"
        }
    }

    private val lock: MediampLock = createMediampLock()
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
     * Starts a new playback session [sessionEpoch] (supplied by the backend's load epoch gate).
     * Captures and returns the outgoing session's [PlayerSessionSnapshot], resets [currentSnapshot]
     * to the new empty session so the incoming episode can never read the previous episode's snapshot,
     * and clears prior-session events from both [replay] and all existing subscriber queues while
     * preserving the player-level [PlayerEvent.SurfaceChanged] anchor.
     */
    fun beginSession(sessionEpoch: Long): PlayerSessionSnapshot {
        val (outgoing, signalsToWake) = lock.withLock {
            val previousSnapshot = currentSnapshot
            activeSessionEpoch = sessionEpoch
            lastEndedSessionEpoch = null
            currentSnapshot = PlayerSessionSnapshot(sessionEpoch = sessionEpoch)
            replay.clearSessionPreservingSurface()
            val wakeSignals = if (subscribers.isEmpty()) {
                emptyList()
            } else {
                val list = ArrayList<Channel<Unit>>(subscribers.size)
                for (subscriber in subscribers) {
                    if (subscriber.queue.resetForNewSession()) {
                        list.add(subscriber.signal)
                    }
                }
                list
            }
            previousSnapshot to wakeSignals
        }
        for (i in 0 until signalsToWake.size) {
            signalsToWake[i].trySend(Unit)
        }
        return outgoing
    }

    /**
     * Ends the active playback session without clearing [currentSnapshot], [replay], or existing
     * subscriber queues, allowing callers before/after `stop()` and `release()` to read the ending
     * session's snapshot and allowing consumers that resume before the next [beginSession] to still
     * observe the ended session's terminal events.
     */
    fun endSession(): PlayerSessionSnapshot = lock.withLock {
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
        val plan = lock.withLock {
            if (activeSessionEpoch != sessionEpoch) return@withLock null
            currentSnapshot = updateSessionSnapshot(currentSnapshot, event)
            dispatchLocked(event)
        } ?: return false
        finishDispatch(plan)
        return true
    }

    /**
     * Publishes a terminal/teardown event belonging to [sessionEpoch] (such as `Stopped`, `Error`,
     * `ErrorOccurred`, or post-detach `BufferingChanged`). Accepted only while [sessionEpoch] is
     * still active or is the most recently ended session before a newer [beginSession] starts.
     */
    fun emitTerminalForSession(sessionEpoch: Long, event: PlayerEvent): Boolean {
        val plan = lock.withLock {
            val isActive = activeSessionEpoch == sessionEpoch
            val isJustEnded = activeSessionEpoch == null && lastEndedSessionEpoch == sessionEpoch
            if (!isActive && !isJustEnded) return@withLock null
            currentSnapshot = updateSessionSnapshot(currentSnapshot, event)
            dispatchLocked(event)
        } ?: return false
        finishDispatch(plan)
        return true
    }

    /**
     * Publishes a player-level lifecycle or player-global event (e.g. `SurfaceChanged`, `SpeedChanged`,
     * `Released`, or pre-session/release `ErrorOccurred`). Never suspends and never drops critical events.
     */
    fun emitLifecycle(event: PlayerEvent) {
        val plan = lock.withLock {
            if (activeSessionEpoch == null) {
                currentSnapshot = updateSessionSnapshot(currentSnapshot, event)
            }
            dispatchLocked(event)
        }
        finishDispatch(plan)
    }

    fun currentSessionSnapshot(): PlayerSessionSnapshot = lock.withLock {
        currentSnapshot
    }

    internal fun replaySnapshot(): List<PlayerEvent> = lock.withLock {
        replay.snapshot()
    }

    internal fun maxSubscriberQueueSize(): Int = lock.withLock {
        subscribers.maxOfOrNull { it.queue.size } ?: 0
    }

    internal fun totalSubscriberCompactionCount(): Int = lock.withLock {
        subscribers.sumOf { it.queue.compactionCount }
    }

    internal fun totalSubscriberOverloadCount(): Int = lock.withLock {
        subscribers.sumOf { it.queue.overloadCount }
    }

    internal fun hasOverloadedSubscriber(): Boolean = lock.withLock {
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

    private fun subscribe(): Subscriber = lock.withLock {
        val subscriber = Subscriber(
            SubscriberEventQueue(
                baseWatermark = subscriberCompactionWatermark,
                initialItems = replay.snapshot(),
            ),
        )
        subscribers.add(subscriber)
        subscriber
    }

    private fun poll(subscriber: Subscriber): PlayerEvent? = lock.withLock {
        subscriber.queue.poll()
    }

    private fun unsubscribe(subscriber: Subscriber) {
        lock.withLock {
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

        fun clearSessionPreservingSurface() {
            val preservedSurface = latestSurface?.event
            clear()
            if (preservedSurface != null) {
                latestSurface = Entry(nextSeq++, preservedSurface)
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
     *   bursts of distinct irreplaceable events stay amortized O(1) per append instead of rescanning
     *   on every append, while raising explicit overload telemetry ([overloadCount] / [isOverloaded])
     *   whenever `size >= baseWatermark`.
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

        fun resetForNewSession(): Boolean {
            val latestSurface = items.lastOrNull { it is PlayerEvent.SurfaceChanged }
            clear()
            return if (latestSurface != null) {
                items.addLast(latestSurface)
                true
            } else {
                false
            }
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

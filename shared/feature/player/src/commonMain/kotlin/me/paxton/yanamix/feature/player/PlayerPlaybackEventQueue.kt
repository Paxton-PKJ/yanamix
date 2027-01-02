package me.paxton.yanamix.feature.player

import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

/**
 * 单个播放会话桥（[PlayerPlaybackEventBridge]）的可靠有序上报队列。
 *
 * 1. **O(1) 因果区间合并 + 过载压缩与可观测性**：使用轻量互斥锁保护的 `ArrayDeque` + `Channel.CONFLATED`
 *    唤醒信号（无 `Channel.UNLIMITED` 无界积压，无不可变 `List` 的 O(N) 反复拷贝，也无固定容量
 *    `DROP_OLDEST` 丢关键事件）。对桥无副作用的高频快照（如 [PlayerEvent.BufferingChanged]）在通过
 *    会话门控后不入待处理队列；同一因果区间内相邻 `PositionChanged` 与连续 `StateChanged(to=Playing)`
 *    原地 O(1) 尾替换；当慢网络下交替产生大量事件超过可配置压缩水位 [compactionWatermark] 时，
 *    执行无损语义压缩（折叠被紧随其后的显式位置事件覆盖的中间周期 `PositionChanged`、折叠同会话内
 *    被更新选轨覆盖的旧 `TracksChanged(User)` 及冗余 `StateChanged(Playing)`），绝不丢弃任何独立
 *    `SeekCompleted`/`PauseCheckpoint`/`Paused`/`Stopped`/`PlaybackCompleted`，并记录可观测过载计数。
 * 2. **会话隔离**：换集构造新队列时开启 [awaitingSessionStart]，在新会话的装载/起播边界到达前拒绝
 *    旧会话迟到事件，防止旧集位置、选轨、错误或终态污染新集会话。
 * 3. **已接收关键动作保全与独立交接**：仅在 `bridge.onEvent` 返回 [DomainResult.Success] 时清除待存
 *    用户选轨；退出或换集 [close] 可合并播放器总线侧的 [PlayerSessionSnapshot]（避免慢订阅者滞后导致
 *    旧集最终位置/选轨丢失），并且无论用户选轨补写返回 `Failure` 还是直接抛错，都必须独立执行最终有效
 *    位置的 `bridge.close(...)` 交接、保留失败诊断，且在失败或调用方取消后绝不提前置已完成标志而假报成功。
 */
internal class PlayerPlaybackEventQueue(
    val bridge: PlayerPlaybackEventBridge,
    scope: CoroutineScope,
    awaitingSessionStart: Boolean = false,
    expectedSessionEpoch: Long? = null,
    supersededSessionEpoch: Long? = null,
    private val compactionWatermark: Int = DEFAULT_COMPACTION_WATERMARK,
    private val onOverload: ((pendingSize: Int) -> Unit)? = null,
    private val shouldDispatchEvent: (event: PlayerEvent, ownership: PlayerSessionErrorGuard.BridgeEventOwnership?) -> Boolean = { _, _ -> true },
    private val onEventOutcome: ((
        bridge: PlayerPlaybackEventBridge,
        event: PlayerEvent,
        outcome: PlayerPlaybackEventBridge.BridgeEventOutcome,
        ownership: PlayerSessionErrorGuard.BridgeEventOwnership?,
    ) -> Unit)? = null,
    private val onEventResult: (bridge: PlayerPlaybackEventBridge, event: PlayerEvent, result: DomainResult<Unit>) -> Unit = { _, _, _ -> },
    private val onWorkerFailure: ((event: PlayerEvent, error: Throwable) -> Unit)? = null,
) {
    private data class QueuedEvent(
        val event: PlayerEvent,
        val ownership: PlayerSessionErrorGuard.BridgeEventOwnership?,
    )

    private data class PendingStartRequest(
        val event: PlayerEvent.StateChanged,
        val ownership: PlayerSessionErrorGuard.BridgeEventOwnership?,
        val position: Duration,
    )

    init {
        require(compactionWatermark > 0) { "compactionWatermark must be positive: $compactionWatermark" }
    }

    private val queueScope: CoroutineScope = scope
    private val lock = Any()
    private val pending = ArrayDeque<QueuedEvent>()
    private var pendingStartRequest: PendingStartRequest? = null
    private var activeStartJob: Job? = null
    private var awaitingSessionStartState: Boolean = awaitingSessionStart
    private var boundSessionEpoch: Long? = expectedSessionEpoch
    private val supersededSessionEpochState: Long? = supersededSessionEpoch
    private var closed: Boolean = false
    private var playingObserved: Boolean = false
    private var progressObserved: Boolean = false
    private var latestPosition: Duration? = null
    private var pendingUserTrackSelection: PlayerEvent.TracksChanged? = null
    private var lastCompletedUserTrackSelection: PlayerEvent.TracksChanged? = null
    private var userTrackWriteUncertain: Boolean = false
    private var userTrackVerificationTarget: PlayerEvent.TracksChanged? = null
    private var pendingUserTrackCount: Int = 0
    private var pendingRedundantPlayingCount: Int = 0
    private var hasPlayingInCurrentPendingSegment: Boolean = false
    private var pendingSupersededPositionCount: Int = 0
    private var nextCompactionThreshold: Int = compactionWatermark
    private var compactionCount: Int = 0
    private var compactionScanCount: Int = 0
    private var compactionScannedItems: Int = 0
    private var overloadCount: Int = 0
    private var overloaded: Boolean = false

    private val wakeup = Channel<Unit>(Channel.CONFLATED)
    private val closeMutex = Mutex()
    private var bridgeCloseCompleted = false
    private var closeCompleted = false

    private val workerJob: Job = scope.launch {
        while (true) {
            val queued = pollNext()
            if (queued != null) {
                ensureActive()
                val event = queued.event
                val ownership = queued.ownership
                try {
                    if (!shouldDispatchEvent(event, ownership)) {
                        continue
                    }
                    if (event is PlayerEvent.StateChanged && event.to == PlayerState.Playing) {
                        val startPosition = bridge.markPlayingObserved()
                        val shouldLaunchStart = withPlayerEventQueueLock(lock) {
                            if (closed) {
                                false
                            } else {
                                pendingStartRequest = PendingStartRequest(
                                    event = event,
                                    ownership = ownership,
                                    position = startPosition,
                                )
                                activeStartJob?.isActive != true
                            }
                        }
                        if (shouldLaunchStart) {
                            launchStartLane()
                        }
                        continue
                    }
                    val isUserTrackEvent =
                        event is PlayerEvent.TracksChanged && event.origin == TrackChangeOrigin.User
                    if (isUserTrackEvent && isSupersededUserTrackSelection(event)) {
                        continue
                    }
                    if (isUserTrackEvent) {
                        markUserTrackWriteStarted()
                    }
                    val outcome = bridge.onEventWithOutcome(event)
                    val result = outcome.result
                    if (isUserTrackEvent && result is DomainResult.Success) {
                        markUserTrackSelectionCompleted(event)
                    }
                    ensureActive()
                    val isClosed = withPlayerEventQueueLock(lock) { closed }
                    if (!isClosed) {
                        onEventOutcome?.invoke(bridge, event, outcome, ownership)
                        onEventResult(bridge, event, result)
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    handleWorkerFailure(event, error)
                }
            } else {
                val signal = wakeup.receiveCatching()
                if (signal.isClosed) break
            }
        }
    }

    /**
     * 将本队列绑定至对应 `load()` 产生的底层播放器会话代际（与 #24 共用同一单调 `sessionEpoch` 来源，
     * 不另建独立计数器）。绑定后，[close] 吸收 [PlayerSessionSnapshot] 时仅接受 `sessionEpoch` 精确匹配的快照。
     */
    fun bindSessionEpoch(sessionEpoch: Long) {
        withPlayerEventQueueLock(lock) {
            boundSessionEpoch = sessionEpoch
        }
    }

    /**
     * 非挂起入队。
     *
     * 返回 `true` 表示事件已归属本会话；返回 `false` 表示队列已关闭，或该事件是在换集边界前
     * 到达的旧会话迟到事件而被隔离丢弃。
     */
    fun enqueue(
        event: PlayerEvent,
        ownership: PlayerSessionErrorGuard.BridgeEventOwnership? = null,
    ): Boolean {
        var overloadSizeToReport: Int? = null
        val shouldWake = withPlayerEventQueueLock(lock) {
            if (closed) return false
            if (awaitingSessionStartState && !event.startsPlaybackSession()) {
                return false
            }
            awaitingSessionStartState = false
            if (event is PlayerEvent.StateChanged && event.to == PlayerState.Playing) {
                playingObserved = true
            }
            event.observedPosition()?.let {
                latestPosition = it
                if (playingObserved) {
                    progressObserved = true
                }
            }
            if (event is PlayerEvent.TracksChanged && event.origin == TrackChangeOrigin.User) {
                pendingUserTrackSelection = event
            }
            if (!event.requiresBridgeDispatch()) {
                return true
            }
            enqueueBridgeEventLocked(QueuedEvent(event = event, ownership = ownership))
            if (pending.size > nextCompactionThreshold && hasCompactableEntriesLocked()) {
                compactPendingLocked()
            }
            if (pending.size > compactionWatermark) {
                if (!overloaded) {
                    overloaded = true
                    overloadCount++
                    overloadSizeToReport = pending.size
                }
            } else {
                overloaded = false
                nextCompactionThreshold = compactionWatermark
            }
            true
        }
        overloadSizeToReport?.let { size -> onOverload?.invoke(size) }
        if (shouldWake) {
            wakeup.trySend(Unit)
        }
        return true
    }

    /**
     * 非阻塞停止接收新事件并取消在途慢上报，供退出路径在 `release()` 前立即调用。
     *
     * 已同步记录的 [latestPosition]、[playingObserved] 与尚未落盘的 [pendingUserTrackSelection]
     * 会保留至 [close] 执行，保证退出/换集时不丢失最终有效位置与已接收的用户选轨。
     */
    fun cancelPending() {
        val startJobToCancel = withPlayerEventQueueLock(lock) {
            closed = true
            pending.clear()
            pendingStartRequest = null
            pendingUserTrackCount = 0
            pendingRedundantPlayingCount = 0
            hasPlayingInCurrentPendingSegment = false
            pendingSupersededPositionCount = 0
            nextCompactionThreshold = compactionWatermark
            overloaded = false
            val job = activeStartJob
            activeStartJob = null
            job
        }
        wakeup.close()
        workerJob.cancel()
        startJobToCancel?.cancel()
    }

    /**
     * 幂等关闭：停止并等待 worker 退出（避免与 [PlayerPlaybackEventBridge.onEvent] 并发访问桥状态），
     * 合并可选的播放器总线侧 [sessionSnapshot]（防止慢消费者未及时交付旧会话最终状态），
     * 补齐尚未成功落盘的用户选轨，并**独立于选轨成功与否**调用 [PlayerPlaybackEventBridge.close]
     * 交接最终有效位置。
     *
     * 绝不把远端 HTTP 放进 `NonCancellable`；仅在选轨补写与 `bridge.close` 均成功时标记已完成，
     * 失败、抛错或调用方取消后再次 `close()` 绝不会假报 `DomainResult.Success`。
     */
    suspend fun close(sessionSnapshot: PlayerSessionSnapshot? = null): DomainResult<Unit> = closeMutex.withLock {
        if (closeCompleted) return@withLock DomainResult.Success(Unit)
        cancelPending()
        if (currentCoroutineContext()[Job] != workerJob) {
            workerJob.join()
        }
        if (sessionSnapshot != null) {
            absorbSessionSnapshot(sessionSnapshot)
        }

        var trackFailure: DomainResult.Failure? = null
        var trackException: Throwable? = null

        val verifyTarget = withPlayerEventQueueLock(lock) {
            if (pendingUserTrackSelection == null) userTrackVerificationTarget else null
        }
        if (verifyTarget != null) {
            try {
                when (val readResult = bridge.readPersistedUserTrackSelection()) {
                    is DomainResult.Success -> {
                        val persisted = readResult.value
                        val matchesPersisted = persisted != null &&
                            persisted.videoTrackId == verifyTarget.selected.videoTrackId &&
                            persisted.audioTrackId == verifyTarget.selected.audioTrackId &&
                            persisted.subtitleTrackId == verifyTarget.selected.subtitleTrackId
                        withPlayerEventQueueLock(lock) {
                            if (matchesPersisted) {
                                lastCompletedUserTrackSelection = verifyTarget
                                userTrackWriteUncertain = false
                                userTrackVerificationTarget = null
                            } else {
                                pendingUserTrackSelection = verifyTarget
                                userTrackVerificationTarget = null
                            }
                        }
                    }
                    is DomainResult.Failure -> trackFailure = readResult
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                trackException = error
            }
        }

        val trackToFlush = if (trackFailure == null && trackException == null) {
            withPlayerEventQueueLock(lock) { pendingUserTrackSelection }
        } else {
            null
        }
        if (trackToFlush != null) {
            markUserTrackWriteStarted()
            try {
                when (val result = bridge.onEvent(trackToFlush)) {
                    is DomainResult.Success -> markUserTrackSelectionCompleted(trackToFlush)
                    is DomainResult.Failure -> trackFailure = result
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                trackException = error
            }
        }

        val closeResult: DomainResult<Unit> = if (bridgeCloseCompleted) {
            DomainResult.Success(Unit)
        } else {
            val (finalPosition, startedObserved, hasProgressObserved) = withPlayerEventQueueLock(lock) {
                Triple(latestPosition, playingObserved, progressObserved)
            }
            try {
                val result = bridge.close(
                    finalPosition = finalPosition,
                    playbackStarted = startedObserved,
                    progressObserved = hasProgressObserved,
                )
                if (result is DomainResult.Success) {
                    bridgeCloseCompleted = true
                }
                result
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (trackException != null) {
                    error.addSuppressed(trackException)
                }
                throw error
            }
        }

        if (trackException != null) {
            if (closeResult is DomainResult.Failure) {
                trackException.addSuppressed(
                    IllegalStateException("bridge.close failed: ${closeResult.error.message}"),
                )
            }
            throw trackException
        }

        val combinedFailure = when {
            trackFailure != null && closeResult is DomainResult.Failure -> DomainResult.Failure(
                DomainError.ExternalFailure(
                    message = "用户选轨持久化失败(${trackFailure.error.message}); 会话关闭失败(${closeResult.error.message})",
                ),
            )
            closeResult is DomainResult.Failure -> closeResult
            trackFailure != null -> trackFailure
            else -> null
        }
        if (combinedFailure != null) {
            return@withLock combinedFailure
        }

        closeCompleted = true
        DomainResult.Success(Unit)
    }

    internal fun pendingCountForTest(): Int = withPlayerEventQueueLock(lock) { pending.size }

    internal fun compactionCountForTest(): Int = withPlayerEventQueueLock(lock) { compactionCount }

    internal fun compactionScanCountForTest(): Int = withPlayerEventQueueLock(lock) { compactionScanCount }

    internal fun compactionScannedItemsForTest(): Int = withPlayerEventQueueLock(lock) { compactionScannedItems }

    internal fun overloadCountForTest(): Int = withPlayerEventQueueLock(lock) { overloadCount }

    private fun absorbSessionSnapshot(snapshot: PlayerSessionSnapshot): Boolean =
        withPlayerEventQueueLock(lock) {
            // 严格核对会话代际：
            // 1. load 成功后已绑定精确代际（boundSessionEpoch != null）→ 仅接受相等代际；
            // 2. load 在途（尚未返回 Success，但已知上一会话代际 supersededSessionEpochState）→ 仅接受严格晚于旧会话的新代际，
            //    拒绝仍停留在旧会话 A 的快照，避免用 A 的位置、已播标记或选轨关闭 B；
            // 3. 未建立任何代际绑定 → 拒绝盲目吸收。
            val matchesSession = when {
                boundSessionEpoch != null -> snapshot.sessionEpoch == boundSessionEpoch
                supersededSessionEpochState != null -> snapshot.sessionEpoch > supersededSessionEpochState
                else -> false
            }
            if (!matchesSession) {
                return@withPlayerEventQueueLock false
            }
            if (snapshot.playingObserved) {
                playingObserved = true
            }
            if (snapshot.latestPosition != null) {
                latestPosition = snapshot.latestPosition
                if (playingObserved) {
                    progressObserved = true
                }
            }
            val snapshotTrack = snapshot.latestUserTrackSelection
            if (snapshotTrack != null) {
                if (lastCompletedUserTrackSelection?.selected == snapshotTrack.selected) {
                    if (userTrackWriteUncertain) {
                        // 上次成功落盘虽然也是同一选轨，但之后已发起过结果不确定的写入（例如平台 IO
                        // 可能已落盘 B 但在返回原调度器前被取消），不能把取消等同于写入未发生；
                        // 先撤销过期 pending，再由 close() 读回核实实际持久化状态，不一致则补写快照选轨。
                        pendingUserTrackSelection = null
                        userTrackVerificationTarget = snapshotTrack
                    } else {
                        pendingUserTrackSelection = null
                        userTrackVerificationTarget = null
                    }
                } else {
                    pendingUserTrackSelection = snapshotTrack
                    userTrackVerificationTarget = null
                }
            }
            true
        }

    private fun launchStartLane() {
        val job = queueScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val thisJob = coroutineContext[Job]
            try {
                while (true) {
                    val request = pollPendingStartRequest() ?: break
                    ensureActive()
                    try {
                        if (!shouldDispatchEvent(request.event, request.ownership)) {
                            continue
                        }
                        val outcome = bridge.reportStartedWithOutcome(request.position)
                        ensureActive()
                        val isClosed = withPlayerEventQueueLock(lock) { closed }
                        if (!isClosed && !outcome.ignoredAfterTerminal) {
                            onEventOutcome?.invoke(bridge, request.event, outcome, request.ownership)
                            onEventResult(bridge, request.event, outcome.result)
                        }
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        handleWorkerFailure(request.event, error)
                    }
                }
            } finally {
                val shouldRelaunch = withPlayerEventQueueLock(lock) {
                    if (activeStartJob === thisJob) {
                        activeStartJob = null
                    }
                    !closed && pendingStartRequest != null && activeStartJob?.isActive != true
                }
                if (shouldRelaunch) {
                    launchStartLane()
                }
            }
        }
        val cancelImmediately = withPlayerEventQueueLock(lock) {
            if (closed) {
                true
            } else {
                if (job.isActive) {
                    activeStartJob = job
                }
                false
            }
        }
        if (cancelImmediately) {
            job.cancel()
        }
    }

    private suspend fun handleWorkerFailure(event: PlayerEvent, error: Throwable) {
        currentCoroutineContext().ensureActive()
        try {
            onWorkerFailure?.invoke(event, error)
        } catch (callbackCancellation: CancellationException) {
            throw callbackCancellation
        } catch (_: Throwable) {
            // Guard against a throwing diagnostic callback so it cannot kill the worker loop or scope.
        }
    }

    private fun pollPendingStartRequest(): PendingStartRequest? = withPlayerEventQueueLock(lock) {
        if (closed) return null
        val next = pendingStartRequest
        pendingStartRequest = null
        next
    }

    private fun pollNext(): QueuedEvent? = withPlayerEventQueueLock(lock) {
        if (closed) return null
        val next = pending.removeFirstOrNull() ?: return null
        val nextEvent = next.event
        if (nextEvent is PlayerEvent.TracksChanged && nextEvent.origin == TrackChangeOrigin.User) {
            pendingUserTrackCount = (pendingUserTrackCount - 1).coerceAtLeast(0)
        } else if (nextEvent is PlayerEvent.StateChanged && nextEvent.to == PlayerState.Playing) {
            pendingRedundantPlayingCount = (pendingRedundantPlayingCount - 1).coerceAtLeast(0)
        } else if (nextEvent is PlayerEvent.PositionChanged) {
            val following = pending.firstOrNull()?.event
            if (following is PlayerEvent.SeekCompleted || following is PlayerEvent.PauseCheckpoint) {
                pendingSupersededPositionCount = (pendingSupersededPositionCount - 1).coerceAtLeast(0)
            }
        }
        if (pending.isEmpty()) {
            hasPlayingInCurrentPendingSegment = false
            pendingRedundantPlayingCount = 0
        }
        if (pending.size <= compactionWatermark) {
            overloaded = false
            nextCompactionThreshold = compactionWatermark
        }
        next
    }

    private fun isSupersededUserTrackSelection(event: PlayerEvent.TracksChanged): Boolean =
        withPlayerEventQueueLock(lock) {
            val latest = pendingUserTrackSelection
            latest != null && latest !== event
        }

    private fun markUserTrackWriteStarted() {
        withPlayerEventQueueLock(lock) {
            userTrackWriteUncertain = true
        }
    }

    private fun markUserTrackSelectionCompleted(event: PlayerEvent.TracksChanged) {
        withPlayerEventQueueLock(lock) {
            lastCompletedUserTrackSelection = event
            userTrackWriteUncertain = false
            if (pendingUserTrackSelection === event) {
                pendingUserTrackSelection = null
            }
            if (userTrackVerificationTarget === event) {
                userTrackVerificationTarget = null
            }
        }
    }

    private fun hasCompactableEntriesLocked(): Boolean =
        pendingSupersededPositionCount > 0 ||
            pendingUserTrackCount > 1 ||
            pendingRedundantPlayingCount > 0

    private fun enqueueBridgeEventLocked(queued: QueuedEvent) {
        val event = queued.event
        val tail = pending.lastOrNull()?.event
        when {
            event is PlayerEvent.PositionChanged && tail is PlayerEvent.PositionChanged -> {
                pending[pending.lastIndex] = queued
            }
            event is PlayerEvent.StateChanged &&
                event.to == PlayerState.Playing &&
                tail is PlayerEvent.StateChanged &&
                tail.to == PlayerState.Playing -> {
                pending[pending.lastIndex] = queued
            }
            pending.size >= compactionWatermark &&
                tail is PlayerEvent.PositionChanged &&
                (event is PlayerEvent.SeekCompleted || event is PlayerEvent.PauseCheckpoint) -> {
                // 达到水位后，紧跟周期 PositionChanged 的显式位置检查点直接 O(1) 原地覆盖，避免额外全队列扫描。
                pending[pending.lastIndex] = queued
                if (event.closesPlayingInterval()) {
                    hasPlayingInCurrentPendingSegment = false
                }
            }
            else -> {
                if (
                    tail is PlayerEvent.PositionChanged &&
                    (event is PlayerEvent.SeekCompleted || event is PlayerEvent.PauseCheckpoint)
                ) {
                    pendingSupersededPositionCount++
                }
                if (event is PlayerEvent.TracksChanged && event.origin == TrackChangeOrigin.User) {
                    pendingUserTrackCount++
                } else if (event is PlayerEvent.StateChanged && event.to == PlayerState.Playing) {
                    if (hasPlayingInCurrentPendingSegment) {
                        pendingRedundantPlayingCount++
                    } else {
                        hasPlayingInCurrentPendingSegment = true
                    }
                } else if (event.closesPlayingInterval()) {
                    hasPlayingInCurrentPendingSegment = false
                }
                pending.addLast(queued)
            }
        }
    }

    /**
     * 无损语义压缩（仅在超过几何退避阈值 [nextCompactionThreshold] 且存在可压缩条目时触发，调用方持有 [lock]）：
     * - 折叠紧邻在显式位置检查点（[PlayerEvent.SeekCompleted]、[PlayerEvent.PauseCheckpoint]）
     *   或后续 [PlayerEvent.PositionChanged] 之前的中间周期 `PositionChanged`（保留紧邻
     *   `Paused`/`Stopped`/`PlaybackCompleted` 与有效恢复 `Playing` 之前及队列末尾的 `PositionChanged`，
     *   保证 `currentPosition` 准确）；
     * - 折叠队列中已被更新选择覆盖的旧 `TracksChanged(User)`（`TrackSelectionRepository.set` 为整条覆盖写）；
     * - 区分连续/同播放区间内的冗余 `StateChanged(to = Playing)` 与真正暂停后恢复的 `Playing`：
     *   仅折叠同一连续播放区间内（未跨过 `Paused`/`PauseCheckpoint`/`Stopped`/`PlaybackCompleted`）的冗余 `Playing`，
     *   绝不跨过独立 `Paused` 折叠后续恢复 `Playing` 及其关联位置，保证首次 `reportStarted` 失败后的有效重试不丢失。
     * - **绝不丢弃**任何独立的 `SeekCompleted`、`PauseCheckpoint`、`Paused`、`Stopped` 或 `PlaybackCompleted`。
     * - 对纯不可压缩的关键检查点序列（含纯暂停/恢复周期），由 O(1) 可压缩计数门控直接跳过（0 次扫描）；
     *   对混合负载按几何退避提高下次扫描阈值，避免 O(N²) 退化。
     */
    private fun compactPendingLocked() {
        val size = pending.size
        if (size <= 1) return

        compactionScanCount++
        compactionScannedItems += size

        var lastUserTrackIndex = -1
        var userTrackCount = 0
        var hasRedundantPlaying = false
        var seenPlayingInInterval = false
        var hasSupersededPosition = false
        for (i in 0 until size) {
            val item = pending[i].event
            when {
                item is PlayerEvent.PositionChanged -> {
                    val next = if (i + 1 < size) pending[i + 1].event else null
                    if (
                        next is PlayerEvent.SeekCompleted ||
                        next is PlayerEvent.PauseCheckpoint ||
                        next is PlayerEvent.PositionChanged
                    ) {
                        hasSupersededPosition = true
                    }
                }
                item is PlayerEvent.TracksChanged && item.origin == TrackChangeOrigin.User -> {
                    lastUserTrackIndex = i
                    userTrackCount++
                }
                item is PlayerEvent.StateChanged && item.to == PlayerState.Playing -> {
                    if (seenPlayingInInterval) {
                        hasRedundantPlaying = true
                    } else {
                        seenPlayingInInterval = true
                    }
                }
                item.closesPlayingInterval() -> {
                    seenPlayingInInterval = false
                }
            }
        }

        if (!hasSupersededPosition && userTrackCount <= 1 && !hasRedundantPlaying) {
            pendingSupersededPositionCount = 0
            pendingUserTrackCount = userTrackCount
            pendingRedundantPlayingCount = 0
            hasPlayingInCurrentPendingSegment = seenPlayingInInterval
            nextCompactionThreshold = nextThresholdFor(size)
            return
        }

        val compacted = ArrayDeque<QueuedEvent>(size)
        var newUserTrackCount = 0
        var seenPlayingInCompactedInterval = false
        for (i in 0 until size) {
            val entry = pending[i]
            val item = entry.event
            val keep = when {
                item is PlayerEvent.PositionChanged -> {
                    val next = if (i + 1 < size) pending[i + 1].event else null
                    // 仅当下一条事件自带显式位置（SeekCompleted / PauseCheckpoint / PositionChanged）时，
                    // 该中间周期快照已被严格覆盖，可无损折叠；若下一条是 Paused / Stopped / Completed /
                    // 有效恢复 Playing 等依赖 currentPosition 的事件，或位于队尾，必须保留。
                    next !is PlayerEvent.SeekCompleted &&
                        next !is PlayerEvent.PauseCheckpoint &&
                        next !is PlayerEvent.PositionChanged
                }
                item is PlayerEvent.TracksChanged && item.origin == TrackChangeOrigin.User -> {
                    i == lastUserTrackIndex
                }
                item is PlayerEvent.StateChanged && item.to == PlayerState.Playing -> {
                    if (!seenPlayingInCompactedInterval) {
                        seenPlayingInCompactedInterval = true
                        true
                    } else {
                        false
                    }
                }
                item.closesPlayingInterval() -> {
                    seenPlayingInCompactedInterval = false
                    true
                }
                else -> true
            }
            if (keep) {
                val prev = compacted.lastOrNull()?.event
                if (
                    prev is PlayerEvent.PositionChanged &&
                    (item is PlayerEvent.PositionChanged ||
                        item is PlayerEvent.SeekCompleted ||
                        item is PlayerEvent.PauseCheckpoint)
                ) {
                    compacted[compacted.lastIndex] = entry
                } else {
                    compacted.addLast(entry)
                }
                if (item is PlayerEvent.TracksChanged && item.origin == TrackChangeOrigin.User) {
                    newUserTrackCount++
                }
            }
        }

        if (compacted.size < size) {
            pending.clear()
            pending.addAll(compacted)
            compactionCount++
        }
        pendingSupersededPositionCount = 0
        pendingUserTrackCount = newUserTrackCount
        pendingRedundantPlayingCount = 0
        hasPlayingInCurrentPendingSegment = seenPlayingInCompactedInterval
        nextCompactionThreshold = nextThresholdFor(pending.size)
    }

    private fun PlayerEvent.closesPlayingInterval(): Boolean = when (this) {
        is PlayerEvent.StateChanged -> to == PlayerState.Paused || to == PlayerState.Stopped
        is PlayerEvent.PauseCheckpoint,
        is PlayerEvent.PlaybackCompleted,
        -> true
        else -> false
    }

    private fun nextThresholdFor(currentSize: Int): Int = if (currentSize >= compactionWatermark) {
        maxOf(compactionWatermark, currentSize + (currentSize / 2).coerceAtLeast(1))
    } else {
        compactionWatermark
    }

    private fun PlayerEvent.requiresBridgeDispatch(): Boolean = when (this) {
        is PlayerEvent.PositionChanged,
        is PlayerEvent.SeekCompleted,
        is PlayerEvent.PauseCheckpoint,
        is PlayerEvent.PlaybackCompleted,
        -> true
        is PlayerEvent.StateChanged -> to == PlayerState.Playing ||
            to == PlayerState.Paused ||
            to == PlayerState.Stopped
        is PlayerEvent.TracksChanged -> origin == TrackChangeOrigin.User
        is PlayerEvent.BufferingChanged,
        is PlayerEvent.SourceChanged,
        is PlayerEvent.SurfaceChanged,
        is PlayerEvent.SpeedChanged,
        is PlayerEvent.FirstFrameRendered,
        is PlayerEvent.ErrorOccurred,
        is PlayerEvent.ActionFailed,
        -> false
    }

    private fun PlayerEvent.startsPlaybackSession(): Boolean = when (this) {
        is PlayerEvent.StateChanged -> to == PlayerState.Loading || (
            (to == PlayerState.Ready || to == PlayerState.Playing) &&
                from != PlayerState.Buffering &&
                from != PlayerState.Paused
            )
        else -> false
    }

    private fun PlayerEvent.observedPosition(): Duration? = when (this) {
        is PlayerEvent.PositionChanged -> position.position
        is PlayerEvent.SeekCompleted -> position.position
        is PlayerEvent.PauseCheckpoint -> position.position
        else -> null
    }

    companion object {
        // 触发无损语义压缩与过载观测的可配置水位：低于该水位保留完整中间周期进度（兼容既有单测与常规节奏），
        // 超过后折叠被覆盖的周期快照与重复选轨/起播，同时绝不丢弃独立关键动作。
        const val DEFAULT_COMPACTION_WATERMARK = 32
    }
}

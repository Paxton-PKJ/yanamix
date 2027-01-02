package me.paxton.yanamix.feature.player

import kotlin.time.Duration
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

class PlayerPlaybackEventBridge(
    private val playbackUseCase: PlaybackUseCase,
    private val session: PlaybackSessionRef,
    private val ref: MediaRef,
    private val trackSelectionRepository: TrackSelectionRepository,
    initialPosition: Duration = Duration.ZERO,
) {
    private var currentPosition: Duration = initialPosition
    private var started: Boolean = false
    private var playingObserved: Boolean = false
    private var terminalReported: Boolean = false
    private var terminalInFlightCount: Int = 0
    private val terminalInFlight: Boolean
        get() = terminalInFlightCount > 0
    private val terminalStateMutex = Mutex()
    // Serializes local-only terminal transitions (reportStopped / close) so concurrent stop+close
    // never duplicate local persistence. reportCompleted (which may await remote server confirmation)
    // deliberately does NOT hold this mutex so manual exit/switch never blocks on remote HTTP.
    private val localTerminalMutex = Mutex()

    // 播放上报全程发生在播放器内，故在本桥的两个公开入口（onEvent / close）统一绑定播放器页面归属，
    // 使上报链路（PlaybackUseCase → EmbyPlaybackReporter → HTTP）的日志自动带上「播放器」
    // （ADR-0048 决策 15）。
    //
    // 为什么绑在方法入口而非某个作用域：播放器是覆盖层、不入标签栈，事件流由 PlayerRoute 的
    // LaunchedEffect（组合作用域）驱动，拿不到壳层 entryHolder 的自动注入路径；而这两个方法是所有
    // 上报的唯一必经之处，在此包裹即可全覆盖，且不必改动调用方。
    internal data class BridgeEventOutcome(
        val result: DomainResult<Unit>,
        val completionReported: Boolean = false,
    )

    suspend fun onEvent(event: PlayerEvent): DomainResult<Unit> = onEventWithOutcome(event).result

    internal suspend fun onEventWithOutcome(event: PlayerEvent): BridgeEventOutcome = withPageScope(PlayerPageScope) {
        if (event is PlayerEvent.PlaybackCompleted) {
            reportCompletedOnceWithOutcome()
        } else {
            BridgeEventOutcome(
                result = dispatchEvent(event),
                completionReported = false,
            )
        }
    }

    private suspend fun dispatchEvent(event: PlayerEvent): DomainResult<Unit> = when (event) {
        is PlayerEvent.PositionChanged -> {
            currentPosition = event.position.position
            if ((started || playingObserved) && !terminalReported && !terminalInFlight) {
                playbackUseCase.reportProgress(
                    session = session,
                    position = currentPosition,
                    reason = PlaybackProgressReason.Periodic,
                    isPaused = false,
                )
            } else {
                DomainResult.Success(Unit)
            }
        }
        is PlayerEvent.SeekCompleted -> reportPositionCheckpoint(event.position.position, isPaused = false)
        is PlayerEvent.PauseCheckpoint -> reportPositionCheckpoint(event.position.position, isPaused = true)
        is PlayerEvent.StateChanged -> when (event.to) {
            PlayerState.Playing -> {
                // Remember that playback reached Playing even when the start request failed. Progress
                // after that point is still a real user intent and must enter the local-first queue.
                playingObserved = true
                reportStartedOnce()
            }
            PlayerState.Paused -> reportProgressCheckpoint(isPaused = true)
            PlayerState.Stopped -> reportStoppedOnce()
            else -> DomainResult.Success(Unit)
        }
        is PlayerEvent.PlaybackCompleted -> reportCompletedOnceWithOutcome().result
        is PlayerEvent.TracksChanged -> persistUserTrackSelection(event)
        is PlayerEvent.BufferingChanged,
        is PlayerEvent.SourceChanged,
        is PlayerEvent.SurfaceChanged,
        is PlayerEvent.SpeedChanged,
        is PlayerEvent.FirstFrameRendered,
        is PlayerEvent.ErrorOccurred,
        is PlayerEvent.ActionFailed,
        -> DomainResult.Success(Unit)
    }

    suspend fun close(
        finalPosition: Duration? = null,
        playbackStarted: Boolean = false,
    ): DomainResult<Unit> = withPageScope(PlayerPageScope) {
        closeInner(finalPosition = finalPosition, playbackStarted = playbackStarted)
    }

    private suspend fun closeInner(
        finalPosition: Duration?,
        playbackStarted: Boolean,
    ): DomainResult<Unit> = reportTerminalNonBlocking(
        overrideFinalPosition = finalPosition,
        overridePlaybackStarted = playbackStarted,
    ) { resolvedPosition, hasPlaybackActivity ->
        // 退出与换集时若本会话已进入播放且尚未终态上报，显式通过 reportStopped 持久化最终播放位置；
        // 未起播的预备会话仍走 playbackUseCase.close(session) 清理，不伪造停止上报。
        // 若关闭返回 Failure 或抛出异常（含 CancellationException），terminalReported 保持未置位，
        // 确保后续重试关闭不会假报已完成。
        if (hasPlaybackActivity) {
            playbackUseCase.reportStopped(session, resolvedPosition)
        } else {
            playbackUseCase.close(session)
        }
    }

    // Player-internal track changes are a valid selection origin (see ADR-0023). Only persist when
    // the user actively switched tracks (origin == User); selection ids are datasource ids at the
    // event boundary, so they can be written straight to the repository.
    private suspend fun persistUserTrackSelection(event: PlayerEvent.TracksChanged): DomainResult<Unit> {
        if (event.origin != TrackChangeOrigin.User) {
            return DomainResult.Success(Unit)
        }
        return trackSelectionRepository.update(ref) { existing ->
            (existing ?: UserTrackSelection()).copy(
                videoTrackId = event.selected.videoTrackId,
                audioTrackId = event.selected.audioTrackId,
                subtitleTrackId = event.selected.subtitleTrackId,
            )
        }
    }

    /**
     * 读取当前媒体在原账号归属（[ref]）下已持久化的选轨状态，用于在在途写入结果不确定（例如被取消）
     * 时核实磁盘实际状态，避免把取消等同于写入未发生。
     */
    internal suspend fun readPersistedUserTrackSelection(): DomainResult<UserTrackSelection?> =
        withPageScope(PlayerPageScope) {
            trackSelectionRepository.get(ref)
        }

    private suspend fun reportStartedOnce(): DomainResult<Unit> {
        if (started || terminalReported || terminalInFlight) return DomainResult.Success(Unit)
        return when (val result = playbackUseCase.reportStarted(session, currentPosition)) {
            is DomainResult.Success -> {
                started = true
                result
            }
            is DomainResult.Failure -> result
        }
    }

    private suspend fun reportStoppedOnce(): DomainResult<Unit> = reportTerminalNonBlocking { finalPosition, _ ->
        playbackUseCase.reportStopped(session, finalPosition)
    }

    private suspend fun reportProgressCheckpoint(isPaused: Boolean): DomainResult<Unit> {
        if ((!started && !playingObserved) || terminalReported || terminalInFlight) return DomainResult.Success(Unit)
        return playbackUseCase.reportProgress(
            session = session,
            position = currentPosition,
            reason = PlaybackProgressReason.Checkpoint,
            isPaused = isPaused,
        )
    }

    private suspend fun reportPositionCheckpoint(
        position: Duration,
        isPaused: Boolean,
    ): DomainResult<Unit> {
        currentPosition = position
        return reportProgressCheckpoint(isPaused)
    }

    private suspend fun reportCompletedOnceWithOutcome(): BridgeEventOutcome {
        val finalPosition = terminalStateMutex.withLock {
            if (terminalReported || terminalInFlight) {
                return BridgeEventOutcome(
                    result = DomainResult.Success(Unit),
                    completionReported = false,
                )
            }
            terminalInFlightCount++
            currentPosition
        }
        var succeeded = false
        return try {
            val result = playbackUseCase.reportCompleted(session, finalPosition)
            succeeded = result is DomainResult.Success
            BridgeEventOutcome(
                result = result,
                completionReported = true,
            )
        } finally {
            terminalStateMutex.withLock {
                if (succeeded) terminalReported = true
                terminalInFlightCount = (terminalInFlightCount - 1).coerceAtLeast(0)
            }
        }
    }

    /**
     * Executes a local-only terminal transition (`reportStopped` / `close`) serialized by
     * [localTerminalMutex] so concurrent `stop` + `close` do not duplicate terminal calls, while
     * never blocking on [reportCompletedOnce]'s remote confirmation wait.
     */
    private suspend fun reportTerminalNonBlocking(
        overrideFinalPosition: Duration? = null,
        overridePlaybackStarted: Boolean = false,
        report: suspend (finalPosition: Duration, hasPlaybackActivity: Boolean) -> DomainResult<Unit>,
    ): DomainResult<Unit> = localTerminalMutex.withLock {
        val snapshot = terminalStateMutex.withLock {
            if (overrideFinalPosition != null) {
                currentPosition = overrideFinalPosition
            }
            if (overridePlaybackStarted) {
                playingObserved = true
            }
            if (terminalReported) return@withLock null
            terminalInFlightCount++
            currentPosition to (started || playingObserved)
        } ?: return@withLock DomainResult.Success(Unit)
        var succeeded = false
        try {
            val result = report(snapshot.first, snapshot.second)
            succeeded = result is DomainResult.Success
            result
        } finally {
            terminalStateMutex.withLock {
                if (succeeded) terminalReported = true
                terminalInFlightCount = (terminalInFlightCount - 1).coerceAtLeast(0)
            }
        }
    }
}

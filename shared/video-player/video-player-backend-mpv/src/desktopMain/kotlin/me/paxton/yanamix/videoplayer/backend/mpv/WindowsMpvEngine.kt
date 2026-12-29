package me.paxton.yanamix.videoplayer.backend.mpv

import com.sun.jna.Native
import com.sun.jna.Pointer
import java.awt.Component
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.DesktopChildWindowPlayerSurface
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.mpv.DemuxerCacheStateParser
import me.paxton.yanamix.videoplayer.api.extractMpvOptionsForBackend

internal class WindowsMpvEngineFactory(
    private val nativeApiProvider: WindowsMpvNativeApiProvider = JnaWindowsMpvNativeApiProvider(),
    private val hwndProvider: WindowsHwndProvider = JnaWindowsHwndProvider(),
) : MpvEngineFactory {
    override val runtimeProfile: MpvRuntimeProfile = windowsMpvRuntimeProfile()

    override fun createEngine(settings: me.paxton.yanamix.videoplayer.api.PlayerEngineSettings): MpvEngine = WindowsMpvEngine(
        nativeApiProvider = nativeApiProvider,
        hwndProvider = hwndProvider,
        engineSettings = settings,
    )
}

internal fun interface WindowsHwndProvider {
    fun hwnd(component: Component): Result<Long>
}

internal class JnaWindowsHwndProvider : WindowsHwndProvider {
    override fun hwnd(component: Component): Result<Long> = runCatching {
        require(component.isDisplayable) {
            "Desktop child-window surface is not displayable; the AWT Canvas must be realized before binding mpv --wid."
        }
        require(component.isShowing) {
            "Desktop child-window surface is not showing; mpv --wid must be bound after the AWT Canvas is attached to a visible window."
        }
        val pointer = Native.getComponentPointer(component)
        val hwnd = Pointer.nativeValue(pointer)
        require(hwnd != 0L) {
            "Desktop child-window surface did not expose a non-zero HWND for mpv --wid."
        }
        hwnd
    }
}

internal class WindowsMpvEngine(
    private val nativeApiProvider: WindowsMpvNativeApiProvider = JnaWindowsMpvNativeApiProvider(),
    private val hwndProvider: WindowsHwndProvider = JnaWindowsHwndProvider(),
    private val logSink: WindowsMpvLogSink = WindowsMpvLogSink.stderr,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val engineSettings: me.paxton.yanamix.videoplayer.api.PlayerEngineSettings = me.paxton.yanamix.videoplayer.api.PlayerEngineSettings(),
) : MpvEngine {
    private val eventFlow = MutableSharedFlow<MpvEngineEvent>()
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private val mutex = Mutex()
    private val wakeupCallback = object : WindowsMpvWakeupCallback {
        override fun invoke(data: Pointer?) {
            wakeups.trySend(Unit)
        }
    }

    private var nativeApi: WindowsMpvNativeApi? = null
    private var handle: Pointer? = null
    private var coreInitialized: Boolean = false
    private var eventJob: Job? = null
    private var activeSurfaceHandle: PlayerSurfaceHandle? = null
    private var boundWindowId: Long? = null
    private var pendingLoad: MpvLoadRequest? = null
    private var pendingSeek: MpvSeekRequest? = null
    private var pendingExternalSubtitles: List<MpvExternalSubtitle> = emptyList()
    private var currentLoad: MpvLoadRequest? = null
    private var desiredPaused: Boolean = true
    private var fileLoaded: Boolean = false
    // Tracks whether mpv has presented its first frame (first playback-restart) for the current load,
    // so FirstFrameRendered is emitted exactly once per load. Reset wherever fileLoaded is reset.
    private var firstFrameRendered: Boolean = false
    private var statsOverlayVisible: Boolean = false
    private var lastPositionSeconds: Double = 0.0
    private var lastDurationSeconds: Double? = null
    // cache-speed 与 paused-for-cache 是两个独立的 mpv 属性事件，各自异步到达；
    // 保留彼此最新值，才能在任一变更时合成携带下载速率的完整缓冲状态。
    // 缓存区间（seekable-ranges）不在此保留：它是 NODE 属性，无法 observe，每次合成缓冲状态时
    // 现读现解析（见 readCachedRanges）。
    private var lastBufferingActive: Boolean = false
    private var lastCacheSpeedBytesPerSec: Long? = null

    override val events: Flow<MpvEngineEvent> = eventFlow.asSharedFlow()

    override suspend fun initialize(): MpvEngineResult<Unit> = mutex.withLock {
        if (handle != null) return@withLock success()
        val api = nativeApiProvider.load().getOrElse {
            return@withLock failure(
                operation = MpvEngineOperation.Initialize,
                message = "Windows libmpv runtime could not be loaded.",
                cause = it.message,
            )
        }
        val createdHandle = try {
            api.create()
        } catch (error: RuntimeException) {
            return@withLock failure(
                operation = MpvEngineOperation.Initialize,
                message = "mpv_create failed before returning a handle.",
                cause = error.message,
            )
        } ?: return@withLock failure(
            operation = MpvEngineOperation.Initialize,
            message = "mpv_create returned a null handle.",
        )

        nativeApi = api
        handle = createdHandle
        for ((name, value) in windowsMpvInitialOptions()) {
            val result = setOptionStringLocked(MpvEngineOperation.Initialize, name, value)
            if (result is MpvEngineResult.Failure) {
                destroyFailedInitializationLocked(api, createdHandle)
                return@withLock result
            }
        }
        for (option in extractMpvOptionsForBackend(engineSettings.mpvOptionsText)) {
            val result = setOptionStringLocked(MpvEngineOperation.Initialize, option.name, option.value)
            if (result is MpvEngineResult.Failure) {
                destroyFailedInitializationLocked(api, createdHandle)
                return@withLock result
            }
        }
        success()
    }

    override suspend fun load(request: MpvLoadRequest): MpvEngineResult<Unit> = mutex.withLock {
        val initialized = requireInitializedLocked(MpvEngineOperation.Load)
        if (initialized is MpvEngineResult.Failure) return@withLock initialized
        currentLoad = request
        fileLoaded = false
        pendingSeek = null
        if (boundWindowId == null) {
            pendingLoad = request
            return@withLock success()
        }
        val coreResult = initializeCoreLocked()
        if (coreResult is MpvEngineResult.Failure) return@withLock coreResult
        executeLoadLocked(request)
    }

    override suspend fun play(): MpvEngineResult<Unit> = mutex.withLock {
        desiredPaused = false
        setPropertyStringLocked(MpvEngineOperation.Play, "pause", "no")
    }

    override suspend fun pause(): MpvEngineResult<Unit> = mutex.withLock {
        desiredPaused = true
        setPropertyStringLocked(MpvEngineOperation.Pause, "pause", "yes")
    }

    override suspend fun stop(): MpvEngineResult<Unit> = mutex.withLock {
        desiredPaused = true
        fileLoaded = false
        pendingLoad = null
        pendingSeek = null
        pendingExternalSubtitles = emptyList()
        commandLocked(MpvEngineOperation.Stop, listOf("stop"))
    }

    override suspend fun seek(request: MpvSeekRequest): MpvEngineResult<Unit> = mutex.withLock {
        if (!fileLoaded) {
            if (currentLoad == null && pendingLoad == null) {
                return@withLock failure(
                    operation = MpvEngineOperation.Seek,
                    message = "Cannot seek before a media load has been accepted by mpv.",
                )
            }
            pendingSeek = request
            return@withLock success()
        }
        executeSeekLocked(request)
    }

    override suspend fun selectAudioTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> = mutex.withLock {
        setPropertyStringLocked(MpvEngineOperation.SelectAudioTrack, "aid", selection.trackId)
    }

    override suspend fun selectSubtitleTrack(selection: MpvSubtitleSelection): MpvEngineResult<Unit> = mutex.withLock {
        val externalSubtitle = selection.externalSubtitle
        if (externalSubtitle != null) {
            addExternalSubtitleLocked(externalSubtitle, select = true)
        } else {
            setPropertyStringLocked(
                operation = MpvEngineOperation.SelectSubtitleTrack,
                name = "sid",
                value = selection.trackId ?: "no",
            )
        }
    }

    override suspend fun selectVideoTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> = mutex.withLock {
        setPropertyStringLocked(MpvEngineOperation.SelectVideoTrack, "vid", selection.trackId)
    }

    override suspend fun selectSource(selection: MpvSourceSelection): MpvEngineResult<Unit> =
        load(selection.request)

    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): MpvEngineResult<Unit> = mutex.withLock {
        setPropertyStringLocked(MpvEngineOperation.SetPlaybackSpeed, "speed", speed.rate.toString())
    }

    override suspend fun toggleStatsOverlay(): MpvEngineResult<Unit> = mutex.withLock {
        // Lua-free stats layer: flip libmpv's persistent osd-msg1 between the live property template
        // and an empty value. See MpvStatsOverlay for why the builtin stats.lua binding is unavailable.
        // Font size is injected via the native osd-font-size property (the ${osd-ass-cc}{\fs} ASS route
        // never applied in this LGPL build); set the fitted size on show, restore mpv's default on hide.
        val nextVisible = !statsOverlayVisible
        val fontResult = setPropertyStringLocked(
            operation = MpvEngineOperation.ToggleStatsOverlay,
            name = MPV_OSD_FONT_SIZE_PROPERTY,
            value = (if (nextVisible) statsOverlayOsdFontSize() else MPV_OSD_FONT_SIZE_DEFAULT).toString(),
        )
        if (fontResult is MpvEngineResult.Failure) return@withLock fontResult
        val result = setPropertyStringLocked(
            operation = MpvEngineOperation.ToggleStatsOverlay,
            name = MPV_STATS_OVERLAY_OSD_PROPERTY,
            value = if (nextVisible) MPV_STATS_OVERLAY_OSD_TEMPLATE else MPV_STATS_OVERLAY_OSD_CLEARED,
        )
        if (result is MpvEngineResult.Success) statsOverlayVisible = nextVisible
        result
    }

    override suspend fun bindSurface(request: PlayerSurfaceRequest): MpvEngineResult<PlayerSurfaceHandle> =
        mutex.withLock {
            val initialized = requireInitializedLocked(MpvEngineOperation.BindSurface)
            if (initialized is MpvEngineResult.Failure) return@withLock initialized
            val surface = request.surface as? DesktopChildWindowPlayerSurface
                ?: return@withLock failure(
                    operation = MpvEngineOperation.BindSurface,
                    message = "Windows mpv --wid requires DesktopChildWindowPlayerSurface.",
                )
            val hwnd = hwndProvider.hwnd(surface.component).getOrElse { error ->
                return@withLock failure(
                    operation = MpvEngineOperation.BindSurface,
                    message = "Unable to obtain HWND for Windows mpv --wid surface.",
                    cause = error.message,
                )
            }
            logBackend(
                "bind --wid hwnd=$hwnd displayable=${surface.component.isDisplayable} " +
                    "showing=${surface.component.isShowing} size=${surface.component.width}x${surface.component.height} " +
                    "preferred=${request.preferredSize?.width}x${request.preferredSize?.height} " +
                    "coreInitialized=$coreInitialized",
            )
            val previousWindowId = boundWindowId
            val windowChanged = previousWindowId != hwnd
            if (windowChanged) {
                val widResult = if (coreInitialized) {
                    setPropertyStringLocked(
                        operation = MpvEngineOperation.BindSurface,
                        name = "wid",
                        value = hwnd.toString(),
                    )
                } else {
                    setOptionInt64Locked(
                        operation = MpvEngineOperation.BindSurface,
                        name = "wid",
                        value = hwnd,
                    )
                }
                if (widResult is MpvEngineResult.Failure) return@withLock widResult
                boundWindowId = hwnd
                logBackend("set --wid hwnd=$hwnd coreInitialized=$coreInitialized")
            }
            val coreResult = initializeCoreLocked()
            if (coreResult is MpvEngineResult.Failure) return@withLock coreResult
            val handle = PlayerSurfaceHandle("windows-wid:$hwnd")
            activeSurfaceHandle = handle
            pendingLoad?.let { load ->
                val loadResult = executeLoadLocked(load)
                if (loadResult is MpvEngineResult.Failure) return@withLock loadResult
            }
            if (windowChanged && previousWindowId != null) {
                val recoveryResult = reselectVideoAfterWindowChangeIfVoIsMissingLocked(previousWindowId, hwnd)
                if (recoveryResult is MpvEngineResult.Failure) return@withLock recoveryResult
            }
            MpvEngineResult.Success(handle)
        }

    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): MpvEngineResult<Unit> = mutex.withLock {
        if (activeSurfaceHandle == handle) {
            activeSurfaceHandle = null
        }
        success()
    }

    override suspend fun release(): MpvEngineResult<Unit> {
        val job = mutex.withLock {
            val api = nativeApi
            val currentHandle = handle
            nativeApi = null
            handle = null
            coreInitialized = false
            activeSurfaceHandle = null
            boundWindowId = null
            pendingLoad = null
            pendingSeek = null
            pendingExternalSubtitles = emptyList()
            currentLoad = null
            fileLoaded = false
            statsOverlayVisible = false
            wakeups.close()
            if (api != null && currentHandle != null) {
                try {
                    api.setWakeupCallback(currentHandle, null)
                    api.terminateDestroy(currentHandle)
                } catch (error: RuntimeException) {
                    return@withLock failure(
                        operation = MpvEngineOperation.Release,
                        message = "Failed to release Windows libmpv runtime.",
                        cause = error.message,
                    ) to eventJob
                }
            }
            success() to eventJob
        }
        job.second?.cancelAndJoin()
        scope.cancel()
        return job.first
    }

    private suspend fun consumeWakeups() {
        try {
            for (ignored in wakeups) {
                val events = try {
                    mutex.withLock { drainEventsLocked() }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: RuntimeException) {
                    listOf(eventProcessingFailure(error))
                } catch (error: Error) {
                    if (error is VirtualMachineError) throw error
                    // JNA Structure wraps reflection and native event decoding failures in java.lang.Error.
                    listOf(eventProcessingFailure(error))
                }
                for (event in events) {
                    val diagnosticId = me.paxton.yanamix.videoplayer.api.diagnostics.DiagnosticPlayerTrace.begin("mpv.emit", event)
                    var completed = false
                    try {
                        eventFlow.emit(event)
                        completed = true
                    } finally {
                        me.paxton.yanamix.videoplayer.api.diagnostics.DiagnosticPlayerTrace.end("mpv.emit", event, diagnosticId, completed)
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        }
    }

    private fun eventProcessingFailure(error: Throwable): MpvEngineEvent.Error = MpvEngineEvent.Error(
        MpvEngineFailure(
            operation = MpvEngineOperation.Initialize,
            message = "Windows libmpv event processing failed.",
            cause = error.message ?: error::class.qualifiedName,
        ),
    )

    private fun drainEventsLocked(): List<MpvEngineEvent> {
        val api = nativeApi ?: return emptyList()
        val currentHandle = handle ?: return emptyList()
        val events = mutableListOf<MpvEngineEvent>()
        while (true) {
            val event = api.pollEvent(currentHandle) ?: break
            if (event.eventId == WindowsMpvConstants.EventNone) break
            when (event.eventId) {
                WindowsMpvConstants.EventShutdown -> events += MpvEngineEvent.State(PlayerState.Stopped)
                WindowsMpvConstants.EventStartFile -> {
                    firstFrameRendered = false
                    events += MpvEngineEvent.State(PlayerState.Loading)
                }
                WindowsMpvConstants.EventFileLoaded -> {
                    fileLoaded = true
                    pendingLoad = null
                    logOptionSnapshotLocked("file-loaded")
                    events += MpvEngineEvent.State(if (desiredPaused) PlayerState.Ready else PlayerState.Playing)
                    currentLoad?.sourceId?.let { events += MpvEngineEvent.Source(it) }
                    currentLoad?.let { load ->
                        events += applyInitialTrackSelectionLocked(load)
                        events += MpvEngineEvent.Tracks(load.tracks, load.selectedTracks)
                    }
                    val selectedSubtitleTrackId = currentLoad?.selectedTracks?.subtitleTrackId
                    pendingExternalSubtitles.forEach { subtitle ->
                        if (subtitle.trackId == selectedSubtitleTrackId) return@forEach
                        val addResult = addExternalSubtitleLocked(subtitle, select = false)
                        if (addResult is MpvEngineResult.Failure) {
                            events += MpvEngineEvent.Error(addResult.failure)
                        }
                    }
                    pendingExternalSubtitles = emptyList()
                    pendingSeek?.let { seek ->
                        val seekResult = executeSeekLocked(seek)
                        if (seekResult is MpvEngineResult.Failure) {
                            events += MpvEngineEvent.Error(seekResult.failure)
                        }
                    }
                }
                WindowsMpvConstants.EventVideoReconfig -> {
                    logOptionSnapshotLocked("video-reconfig")
                }
                WindowsMpvConstants.EventSeek -> events += MpvEngineEvent.State(PlayerState.Buffering)
                WindowsMpvConstants.EventPlaybackRestart -> {
                    pendingSeek?.let { seek ->
                        pendingSeek = null
                        events += MpvEngineEvent.SeekCompleted(
                            positionFromSeconds(seek.position.position.inWholeMilliseconds / 1000.0),
                        )
                    }
                    // mpv presents its first decoded frame at the first playback-restart after a load
                    // (fired whether starting paused or playing). Emit FirstFrameRendered once per load
                    // so surface consumers can tell "actually rendering" from the earlier Playing state.
                    if (!firstFrameRendered) {
                        firstFrameRendered = true
                        events += MpvEngineEvent.Player(PlayerEvent.FirstFrameRendered)
                    }
                    events += MpvEngineEvent.State(if (desiredPaused) PlayerState.Paused else PlayerState.Playing)
                }
                WindowsMpvConstants.EventLogMessage -> {
                    val logMessage = event.data as? WindowsMpvNativeEventData.LogMessage
                    if (logMessage != null) {
                        me.paxton.yanamix.videoplayer.api.diagnostics.DiagnosticPlayerTrace.engineLog(
                            "mpv", logMessage.prefix, logMessage.level, logMessage.text,
                        )
                        logSink.log(logMessage)
                    }
                }
                WindowsMpvConstants.EventEndFile -> events += endFileEvent(event)
                WindowsMpvConstants.EventPropertyChange -> propertyEvent(event)?.let { events += it }
                WindowsMpvConstants.EventQueueOverflow -> events += MpvEngineEvent.Error(
                    MpvEngineFailure(
                        operation = MpvEngineOperation.Initialize,
                        message = "Windows libmpv event queue overflowed before the backend could drain it.",
                    ),
                )
            }
        }
        return events
    }

    private fun propertyEvent(event: WindowsMpvNativeEvent): MpvEngineEvent? {
        val property = event.data as? WindowsMpvNativeEventData.PropertyChange ?: return null
        return when (property.name) {
            "time-pos" -> {
                val seconds = property.value as? Double ?: return null
                lastPositionSeconds = seconds
                MpvEngineEvent.Position(positionFromSeconds(seconds))
            }
            "duration" -> {
                lastDurationSeconds = property.value as? Double
                null
            }
            "pause" -> {
                val paused = property.value as? Boolean ?: return null
                desiredPaused = paused
                if (fileLoaded) {
                    MpvEngineEvent.State(if (paused) PlayerState.Paused else PlayerState.Playing)
                } else {
                    null
                }
            }
            "paused-for-cache" -> {
                val buffering = property.value as? Boolean ?: return null
                lastBufferingActive = buffering
                MpvEngineEvent.Buffering(
                    PlayerBufferingState(
                        isBuffering = buffering,
                        cachedRanges = readCachedRanges(),
                        downloadRateBytesPerSec = lastCacheSpeedBytesPerSec,
                    ),
                )
            }
            "cache-speed" -> {
                // mpv reports cache-speed as int64 bytes/sec; keep the latest so the next
                // buffering state carries the current download rate for the overlay indicator.
                lastCacheSpeedBytesPerSec = property.value as? Long
                MpvEngineEvent.Buffering(
                    PlayerBufferingState(
                        isBuffering = lastBufferingActive,
                        // 缓存区间随 cache-speed 的每秒一次通知一并刷新：seekable-ranges 是 NODE
                        // 属性，只能整体读取解析（子路径不可读），且它每秒变化多次——借这个既有的
                        // 秒级心跳采样即可，无需为它再开一条轮询。
                        cachedRanges = readCachedRanges(),
                        downloadRateBytesPerSec = lastCacheSpeedBytesPerSec,
                    ),
                )
            }
            "speed" -> {
                val rate = property.value as? Double ?: return null
                if (rate <= 0.0) {
                    logBackend("mpv reported non-positive playback speed $rate; ignored")
                    null
                } else {
                    MpvEngineEvent.Speed(PlaybackSpeed(rate.toFloat()))
                }
            }
            else -> null
        }
    }

    /**
     * 本地可直接 Seek 的缓存区间，用于进度条的缓存段。取 mpv `demuxer-cache-state` 的
     * `seekable-ranges`：mpv 文档明确它是「the buffered data that can actually be used for
     * cached seeking」，即拖到区间内不会重新下载；可有多段且不连续。
     *
     * 不用 `demuxer-cache-time`：mpv 文档称其为 "guessed buffering amount"（猜测值），且明说
     * seek range 的末端**通常小于**它——拿它画缓存段会承诺一段实际拖过去仍要重新拉流的区间。
     *
     * 只能整体读为字符串再解析：该属性是 NODE 类型，实测其所有子路径经字符串接口一律返回 null，
     * 也因此无法用 observeProperty 订阅，只能在合成缓冲状态时现读。
     *
     * 属性不可用时返回 null → UI 不画缓存段，不臆造空列表（能力缺席即隐藏）。
     */
    private fun readCachedRanges(): List<CachedRange>? {
        val api = nativeApi ?: return null
        val currentHandle = handle ?: return null
        return DemuxerCacheStateParser.parseSeekableRanges(
            api.getPropertyString(currentHandle, "demuxer-cache-state"),
        )
    }

    private fun endFileEvent(event: WindowsMpvNativeEvent): MpvEngineEvent {
        fileLoaded = false
        pendingExternalSubtitles = emptyList()
        val data = event.data as? WindowsMpvNativeEventData.EndFile
        val reason = when (data?.reason) {
            WindowsMpvConstants.EndFileReasonEof -> MpvEndFileReason.Completed
            WindowsMpvConstants.EndFileReasonStop,
            WindowsMpvConstants.EndFileReasonQuit,
            -> MpvEndFileReason.Stopped
            else -> MpvEndFileReason.Error
        }
        return MpvEngineEvent.EndFile(
            reason = reason,
            position = positionFromSeconds(lastPositionSeconds),
            failure = if (reason == MpvEndFileReason.Error) {
                MpvEngineFailure(
                    operation = MpvEngineOperation.Load,
                    message = "mpv ended playback with an error.",
                    cause = data?.error?.let { nativeApi?.errorString(it) ?: "mpv error $it" },
                )
            } else {
                null
            },
        )
    }

    private fun executeLoadLocked(request: MpvLoadRequest): MpvEngineResult<Unit> {
        val headerResult = setOptionStringLocked(
            operation = MpvEngineOperation.Load,
            name = "http-header-fields",
            value = request.httpHeaders.toMpvHttpHeaderFields(),
        )
        if (headerResult is MpvEngineResult.Failure) return headerResult
        val pauseResult = setPropertyStringLocked(
            operation = MpvEngineOperation.Load,
            name = "pause",
            value = if (desiredPaused) "yes" else "no",
        )
        if (pauseResult is MpvEngineResult.Failure) return pauseResult

        // Resume from history starts mpv decoding at the resume position via the `start` option instead
        // of a post-load seek (which presents frame 0 then jumps — a visible flash). The position comes
        // from the load request (set for both the first load and an in-place episode switch); the older
        // pendingSeek path stays a fallback for a seek queued before a deferred load executed. `start`
        // is set to a definite value every load so a stale resume position can never leak into a later
        // source/quality reload.
        val resumeStartSeconds = (request.startPosition ?: pendingSeek?.position)
            ?.position?.inWholeMilliseconds?.div(1000.0)
        val startResult = setOptionStringLocked(
            operation = MpvEngineOperation.Load,
            name = "start",
            value = resumeStartSeconds?.toString() ?: "none",
        )
        if (startResult is MpvEngineResult.Failure) return startResult
        if (pendingSeek != null) {
            // Consumed into this load; the file-loaded handler must not also post-seek.
            pendingSeek = null
        }

        currentLoad = request
        pendingLoad = null
        fileLoaded = false
        pendingExternalSubtitles = request.externalSubtitles
        return commandAsyncLocked(
            operation = MpvEngineOperation.Load,
            replyUserdata = LoadCommandReplyUserdata,
            args = listOf("loadfile", request.uri, "replace"),
        )
    }

    private fun executeSeekLocked(request: MpvSeekRequest): MpvEngineResult<Unit> {
        pendingSeek = request
        return commandLocked(
            operation = MpvEngineOperation.Seek,
            args = listOf(
                "seek",
                request.position.position.inWholeMilliseconds.div(1000.0).toString(),
                "absolute",
                "exact",
            ),
        )
    }

    private fun addExternalSubtitleLocked(
        subtitle: MpvExternalSubtitle,
        select: Boolean,
    ): MpvEngineResult<Unit> = commandLocked(
        operation = MpvEngineOperation.SelectSubtitleTrack,
        args = buildList {
            add("sub-add")
            add(subtitle.url)
            add(if (select) "select" else "auto")
            add(subtitle.displayName ?: subtitle.trackId)
            subtitle.language?.let(::add)
        },
    )

    private fun applyInitialTrackSelectionLocked(load: MpvLoadRequest): List<MpvEngineEvent.Error> = buildList {
        load.selectedTracks.videoTrackId?.let { trackId ->
            val result = setPropertyStringLocked(MpvEngineOperation.SelectVideoTrack, "vid", load.mpvVideoId(trackId))
            if (result is MpvEngineResult.Failure) add(MpvEngineEvent.Error(result.failure))
        }
        load.selectedTracks.audioTrackId?.let { trackId ->
            val result = setPropertyStringLocked(MpvEngineOperation.SelectAudioTrack, "aid", load.mpvAudioId(trackId))
            if (result is MpvEngineResult.Failure) add(MpvEngineEvent.Error(result.failure))
        }
        load.selectedTracks.subtitleTrackId?.let { trackId ->
            val externalSubtitle = load.externalSubtitles.firstOrNull { it.trackId == trackId }
            val result = if (externalSubtitle != null) {
                addExternalSubtitleLocked(externalSubtitle, select = true)
            } else {
                setPropertyStringLocked(MpvEngineOperation.SelectSubtitleTrack, "sid", load.mpvSubtitleId(trackId) ?: trackId)
            }
            if (result is MpvEngineResult.Failure) add(MpvEngineEvent.Error(result.failure))
        }
    }

    private fun reselectVideoAfterWindowChangeIfVoIsMissingLocked(
        previousWindowId: Long,
        currentWindowId: Long,
    ): MpvEngineResult<Unit> {
        if (currentLoad == null) return success()
        val api = nativeApi ?: return notInitialized(MpvEngineOperation.BindSurface)
        val currentHandle = handle ?: return notInitialized(MpvEngineOperation.BindSurface)
        val voConfigured = api.getPropertyString(currentHandle, "vo-configured")
        if (voConfigured == "yes") return success()
        val trackId = currentVideoTrackIdLocked()
        logBackend(
            "reselect video after --wid change previous=$previousWindowId current=$currentWindowId " +
                "vo-configured=${voConfigured ?: "<null>"} vid=$trackId",
        )
        return setPropertyStringLocked(MpvEngineOperation.BindSurface, "vid", trackId)
    }

    private fun currentVideoTrackIdLocked(): String {
        val currentMpvVideoId = nativeApi
            ?.let { api -> handle?.let { currentHandle -> api.getPropertyString(currentHandle, "vid") } }
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != "no" }
        return currentMpvVideoId
            ?: currentLoad?.selectedTracks?.videoTrackId
            ?: currentLoad?.tracks?.video?.singleOrNull()?.id
            // If the current media has multiple video tracks but no explicit selection has been
            // observed yet, mpv's own auto selection is the only protocol-level way to re-open VO
            // without inventing a track choice in Yanamix.
            ?: "auto"
    }

    private fun commandLocked(
        operation: MpvEngineOperation,
        args: List<String>,
    ): MpvEngineResult<Unit> {
        val api = nativeApi ?: return notInitialized(operation)
        val currentHandle = handle ?: return notInitialized(operation)
        return try {
            val code = api.command(currentHandle, args)
            if (code < 0) {
                nativeFailure(operation, args.firstOrNull() ?: "mpv command", code)
            } else {
                success()
            }
        } catch (error: RuntimeException) {
            failure(
                operation = operation,
                message = "Windows libmpv command failed.",
                cause = error.message,
            )
        }
    }

    private fun commandAsyncLocked(
        operation: MpvEngineOperation,
        replyUserdata: Long,
        args: List<String>,
    ): MpvEngineResult<Unit> {
        val api = nativeApi ?: return notInitialized(operation)
        val currentHandle = handle ?: return notInitialized(operation)
        return try {
            val code = api.commandAsync(currentHandle, replyUserdata, args)
            if (code < 0) {
                nativeFailure(operation, args.firstOrNull() ?: "mpv async command", code)
            } else {
                success()
            }
        } catch (error: RuntimeException) {
            failure(
                operation = operation,
                message = "Windows libmpv async command failed.",
                cause = error.message,
            )
        }
    }

    private fun setOptionStringLocked(
        operation: MpvEngineOperation,
        name: String,
        value: String,
    ): MpvEngineResult<Unit> {
        val api = nativeApi ?: return notInitialized(operation)
        val currentHandle = handle ?: return notInitialized(operation)
        return try {
            val code = api.setOptionString(currentHandle, name, value)
            if (code < 0) nativeFailure(operation, "set option $name", code) else success()
        } catch (error: RuntimeException) {
            failure(operation, "Windows libmpv option $name could not be set.", error.message)
        }
    }

    private fun setOptionInt64Locked(
        operation: MpvEngineOperation,
        name: String,
        value: Long,
    ): MpvEngineResult<Unit> {
        val api = nativeApi ?: return notInitialized(operation)
        val currentHandle = handle ?: return notInitialized(operation)
        return try {
            val code = api.setOptionInt64(currentHandle, name, value)
            if (code < 0) nativeFailure(operation, "set option $name", code) else success()
        } catch (error: RuntimeException) {
            failure(operation, "Windows libmpv option $name could not be set.", error.message)
        }
    }

    private fun setPropertyStringLocked(
        operation: MpvEngineOperation,
        name: String,
        value: String,
    ): MpvEngineResult<Unit> {
        val api = nativeApi ?: return notInitialized(operation)
        val currentHandle = handle ?: return notInitialized(operation)
        return try {
            val code = api.setPropertyString(currentHandle, name, value)
            if (code < 0) nativeFailure(operation, "set property $name", code) else success()
        } catch (error: RuntimeException) {
            failure(operation, "Windows libmpv property $name could not be set.", error.message)
        }
    }

    private fun requireInitializedLocked(operation: MpvEngineOperation): MpvEngineResult<Unit> =
        if (nativeApi != null && handle != null) success() else notInitialized(operation)

    private fun initializeCoreLocked(): MpvEngineResult<Unit> {
        if (coreInitialized) return success()
        val api = nativeApi ?: return notInitialized(MpvEngineOperation.Initialize)
        val currentHandle = handle ?: return notInitialized(MpvEngineOperation.Initialize)
        for (property in windowsMpvObservedProperties) {
            val code = api.observeProperty(currentHandle, property.userdata, property.name, property.format)
            if (code < 0) {
                destroyFailedInitializationLocked(api, currentHandle)
                return nativeFailure(
                    operation = MpvEngineOperation.Initialize,
                    action = "observe property ${property.name}",
                    code = code,
                )
            }
        }
        val logCode = api.requestLogMessages(currentHandle, WindowsMpvLogLevel)
        if (logCode < 0) {
            destroyFailedInitializationLocked(api, currentHandle)
            return nativeFailure(
                operation = MpvEngineOperation.Initialize,
                action = "mpv_request_log_messages",
                code = logCode,
            )
        }
        logBackend("mpv_initialize --wid=$boundWindowId")
        val initCode = api.initialize(currentHandle)
        if (initCode < 0) {
            destroyFailedInitializationLocked(api, currentHandle)
            return nativeFailure(
                operation = MpvEngineOperation.Initialize,
                action = "mpv_initialize",
                code = initCode,
            )
        }
        coreInitialized = true
        logBackend("mpv_initialize completed --wid=$boundWindowId")
        logOptionSnapshotLocked("after-initialize")
        api.setWakeupCallback(currentHandle, wakeupCallback)
        eventJob = scope.launch { consumeWakeups() }
        wakeups.trySend(Unit)
        return success()
    }

    private fun logOptionSnapshotLocked(label: String) {
        val api = nativeApi ?: return
        val currentHandle = handle ?: return
        val snapshot = windowsMpvSnapshotProperties.joinToString(" ") { property ->
            "$property=${api.getPropertyString(currentHandle, property) ?: "<null>"}"
        }
        logBackend("option_snapshot label=$label $snapshot")
    }

    private fun destroyFailedInitializationLocked(api: WindowsMpvNativeApi, currentHandle: Pointer) {
        try {
            api.terminateDestroy(currentHandle)
        } finally {
            nativeApi = null
            handle = null
            coreInitialized = false
        }
    }

    private fun positionFromSeconds(seconds: Double): PlayerPosition = PlayerPosition(
        position = seconds.seconds,
        duration = lastDurationSeconds?.seconds,
    )

    private fun nativeFailure(
        operation: MpvEngineOperation,
        action: String,
        code: Int,
    ): MpvEngineResult.Failure = failure(
        operation = operation,
        message = "$action failed with mpv error $code.",
        cause = nativeApi?.errorString(code),
    )

    private fun notInitialized(operation: MpvEngineOperation): MpvEngineResult.Failure = failure(
        operation = operation,
        message = "Windows libmpv engine is not initialized.",
    )

    private fun <T> success(value: T): MpvEngineResult.Success<T> = MpvEngineResult.Success(value)
    private fun success(): MpvEngineResult.Success<Unit> = success(Unit)

    private fun failure(
        operation: MpvEngineOperation,
        message: String,
        cause: String? = null,
    ): MpvEngineResult.Failure = MpvEngineResult.Failure(
        MpvEngineFailure(
            operation = operation,
            message = message,
            cause = cause,
        ),
    )

    private companion object {
        const val LoadCommandReplyUserdata = 1001L
        const val WindowsMpvLogLevel = "info"

        val windowsMpvObservedProperties = listOf(
            ObservedProperty(1L, "time-pos", WindowsMpvConstants.FormatDouble),
            ObservedProperty(2L, "duration", WindowsMpvConstants.FormatDouble),
            ObservedProperty(3L, "pause", WindowsMpvConstants.FormatFlag),
            ObservedProperty(4L, "paused-for-cache", WindowsMpvConstants.FormatFlag),
            ObservedProperty(5L, "cache-speed", WindowsMpvConstants.FormatInt64),
            ObservedProperty(6L, "speed", WindowsMpvConstants.FormatDouble),
            // 缓存区间不在此 observe：demuxer-cache-state 是 NODE 属性，本层只有字符串通道，
            // 其子路径实测一律返回 null。改为在合成缓冲状态时整体读取并解析（readCachedRanges），
            // 借 cache-speed 的秒级通知作为采样心跳。
        )

        val windowsMpvSnapshotProperties = listOf(
            "vo",
            "gpu-api",
            "gpu-context",
            "hwdec",
            "hwdec-current",
            "blend-subtitles",
            "sub-hdr-peak",
            "image-subs-hdr-peak",
            "image-subs-video-resolution",
            "sub-visibility",
            "sid",
            "secondary-sid",
            "vo-configured",
            "video-params/primaries",
            "video-params/gamma",
            "video-out-params/primaries",
            "video-out-params/gamma",
        )
    }
}

private fun logBackend(message: String) {
    System.err.println("[Yanamix mpv][info][backend] $message")
}

private data class ObservedProperty(
    val userdata: Long,
    val name: String,
    val format: Int,
)

internal fun windowsMpvInitialOptions(): List<Pair<String, String>> = listOf(
    // Embedded playback must not inherit user mpv.conf, otherwise subtitle placement and HDR/SDR
    // rendering can be overridden outside Yanamix and diverge from the Stage 6.1 verified profile.
    "config" to "no",
    "force-window" to "no",
    "vo" to "gpu-next",
    "gpu-api" to "d3d11",
    "gpu-context" to "d3d11",
    "hwdec" to "d3d11va",
    // Default Windows Stage 6 playback is SDR output because the current verified app test path
    // runs with Windows system HDR disabled. These options match the Stage 6.1 SDR spike profile.
    "target-prim" to "bt.709",
    "target-trc" to "gamma2.2",
    "tone-mapping" to "bt.2390",
    "tone-mapping-param" to "0.25",
    "gamut-mapping-mode" to "perceptual",
    "hdr-compute-peak" to "yes",
    "hdr-contrast-recovery" to "0.25",
    "blend-subtitles" to "video",
    "sub-hdr-peak" to "sdr",
    "image-subs-hdr-peak" to "sdr",
    // Direct embedded PGS should keep its own bitmap canvas. Forcing video resolution was only
    // useful on the old server-transcoded 1080p path and misplaces direct 4K PGS subtitles.
    "image-subs-video-resolution" to "no",
    // demuxer 缓存容量：桌面端放宽，使"已播放过的部分往回拖"命中后向缓存而不是重新拉流。
    // mpv 上游默认的后向缓存偏小，网络流回退超出该范围即触发底层重新下载。这里显式声明容量，
    // 不依赖上游默认值随版本漂移。后向 256 MiB 在 20 Mbps 下约可回退 1.7 分钟、10 Mbps 下约 3.4
    // 分钟，覆盖"看漏一句往回拖"的实际用法；内存增量有上界，仅长时间播放后才逼近。
    //
    // **本后端不接受「设置 → 播放器 → 播放缓存」下发**（ADR-0048 v2.0）：那套设置只对接 MediaMP
    // 后端。这里的值是本后端自己的内置行为，早于该设置系统存在，不随设置变化。
    "demuxer-max-bytes" to "${512L * 1024 * 1024}",
    "demuxer-max-back-bytes" to "${256L * 1024 * 1024}",
    "pause" to "yes",
)

internal fun interface WindowsMpvLogSink {
    fun log(message: WindowsMpvNativeEventData.LogMessage)

    companion object {
        val stderr = WindowsMpvLogSink { message ->
            val text = message.text.trimEnd()
            System.err.println("[Yanamix mpv][${message.level}][${message.prefix}] $text")
        }
    }
}

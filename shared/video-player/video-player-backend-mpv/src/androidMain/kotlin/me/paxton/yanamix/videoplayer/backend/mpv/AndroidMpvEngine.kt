package me.paxton.yanamix.videoplayer.backend.mpv

import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.videoplayer.api.AndroidPlayerSurface
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.mpv.DemuxerCacheStateParser
import me.paxton.yanamix.videoplayer.api.mpv.DiskCacheLimiter

internal class AndroidMpvEngineFactory(
    private val nativeApiProvider: AndroidMpvNativeApiProvider = JniAndroidMpvNativeApiProvider(),
    private val cacheSettings: PlayerCacheSettings? = null,
) : MpvEngineFactory {
    override val runtimeProfile: MpvRuntimeProfile = androidMpvRuntimeProfile()

    override fun createEngine(): MpvEngine =
        AndroidMpvEngine(nativeApiProvider = nativeApiProvider, cacheSettings = cacheSettings)
}

internal class AndroidMpvEngine(
    private val nativeApiProvider: AndroidMpvNativeApiProvider = JniAndroidMpvNativeApiProvider(),
    private val logSink: AndroidMpvLogSink = AndroidMpvLogSink.androidLog,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    // 播放缓存配置（来自「设置 → 播放器」）。null＝用 mpv/上游默认值。
    private val cacheSettings: PlayerCacheSettings? = null,
) : MpvEngine {
    private val eventFlow = MutableSharedFlow<MpvEngineEvent>()
    private val mutex = Mutex()
    private val eventLoopActive = AtomicBoolean(false)

    private var nativeApi: AndroidMpvNativeApi? = null
    private var handle: Long = 0L
    private var coreInitialized: Boolean = false
    private var eventJob: Job? = null
    private var activeSurfaceHandle: PlayerSurfaceHandle? = null
    private var activeSurfaceRef: Long = 0L
    private var pendingLoad: MpvLoadRequest? = null
    private var pendingSeek: MpvSeekRequest? = null
    private var pendingExternalSubtitles: List<MpvExternalSubtitle> = emptyList()
    private var currentLoad: MpvLoadRequest? = null
    private var desiredPaused: Boolean = true
    private var fileLoaded: Boolean = false
    private var statsOverlayVisible: Boolean = false
    private var lastPositionSeconds: Double = 0.0
    private var lastDurationSeconds: Double? = null
    // cache-speed 与 paused-for-cache 是两个独立的 mpv 属性事件，各自异步到达；
    // 分别缓存最新值，才能在任一事件触发时合成携带下载速率的完整缓冲状态。
    // 缓存区间（seekable-ranges）不在此保留：它是 NODE 属性，无法 observe，每次合成缓冲状态时
    // 现读现解析（见 readCachedRanges）。
    private var lastBufferingActive: Boolean = false
    // 本次媒体是否已因超限关闭过磁盘落盘。mpv 关闭媒体即删除缓存文件，故每次 load 重置：
    // 每集是全新预算。不按「文件缩小到阈值以下」恢复——缓存文件 append-only 不会缩小。
    private var diskCacheDisabled: Boolean = false
    private var lastCacheSpeedBytesPerSec: Long? = null

    override val events: Flow<MpvEngineEvent> = eventFlow.asSharedFlow()

    override suspend fun initialize(): MpvEngineResult<Unit> = mutex.withLock {
        if (handle != 0L) return@withLock success()
        val api = nativeApiProvider.load().getOrElse {
            return@withLock failure(
                operation = MpvEngineOperation.Initialize,
                message = "Android libmpv runtime could not be loaded.",
                cause = it.message ?: it::class.qualifiedName,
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
        }
        if (createdHandle == 0L) {
            return@withLock failure(
                operation = MpvEngineOperation.Initialize,
                message = "mpv_create returned a null handle.",
            )
        }

        nativeApi = api
        handle = createdHandle
        for ((name, value) in androidMpvInitialOptions() + androidMpvCacheOptions(cacheSettings)) {
            val result = setOptionStringLocked(MpvEngineOperation.Initialize, name, value)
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
        // 新媒体＝全新的磁盘缓存预算：mpv 在媒体关闭时删除缓存文件，上一集的用量不该拖累下一集。
        if (diskCacheDisabled) {
            diskCacheDisabled = false
            nativeApi?.let { api -> api.setPropertyString(handle, "cache-on-disk", "yes") }
        }
        pendingSeek = null
        if (activeSurfaceRef == 0L) {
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
        commandLocked(MpvEngineOperation.Stop, arrayOf("stop"))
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
            val surface = request.surface as? AndroidPlayerSurface
                ?: return@withLock failure(
                    operation = MpvEngineOperation.BindSurface,
                    message = "Android mpv --wid requires AndroidPlayerSurface.",
                )
            val api = nativeApi ?: return@withLock notInitialized(MpvEngineOperation.BindSurface)
            val currentHandle = handle.takeIf { it != 0L }
                ?: return@withLock notInitialized(MpvEngineOperation.BindSurface)
            request.preferredSize?.let { size ->
                val sizeResult = setOptionStringLocked(
                    operation = MpvEngineOperation.BindSurface,
                    name = "android-surface-size",
                    value = "${size.width}x${size.height}",
                )
                if (sizeResult is MpvEngineResult.Failure) return@withLock sizeResult
            }
            val surfaceRef = try {
                api.bindAndroidSurface(currentHandle, surface.surface)
            } catch (error: RuntimeException) {
                return@withLock failure(
                    operation = MpvEngineOperation.BindSurface,
                    message = "Android libmpv surface could not be bound.",
                    cause = error.message,
                )
            }
            if (surfaceRef < 0) {
                return@withLock nativeFailure(MpvEngineOperation.BindSurface, "set option wid", surfaceRef.toInt())
            }
            val previousSurfaceRef = activeSurfaceRef
            activeSurfaceRef = surfaceRef
            val coreResult = initializeCoreLocked()
            if (coreResult is MpvEngineResult.Failure) {
                api.deleteSurfaceRef(surfaceRef)
                activeSurfaceRef = 0L
                activeSurfaceHandle = null
                return@withLock coreResult
            }
            if (previousSurfaceRef != 0L) {
                api.deleteSurfaceRef(previousSurfaceRef)
            }
            val handle = PlayerSurfaceHandle("android-surface:$surfaceRef")
            activeSurfaceHandle = handle
            pendingLoad?.let { load ->
                val loadResult = executeLoadLocked(load)
                if (loadResult is MpvEngineResult.Failure) return@withLock loadResult
            }
            MpvEngineResult.Success(handle)
        }

    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): MpvEngineResult<Unit> = mutex.withLock {
        if (activeSurfaceHandle == handle) {
            nativeApi?.deleteSurfaceRef(activeSurfaceRef)
            activeSurfaceRef = 0L
            activeSurfaceHandle = null
        }
        success()
    }

    override suspend fun release(): MpvEngineResult<Unit> {
        val releasePlan = mutex.withLock {
            val api = nativeApi
            val currentHandle = handle
            val currentSurfaceRef = activeSurfaceRef
            val currentEventJob = eventJob
            nativeApi = null
            handle = 0L
            coreInitialized = false
            activeSurfaceHandle = null
            activeSurfaceRef = 0L
            pendingLoad = null
            pendingSeek = null
            pendingExternalSubtitles = emptyList()
            currentLoad = null
            fileLoaded = false
            statsOverlayVisible = false
            eventLoopActive.set(false)
            if (api != null && currentHandle != 0L) {
                api.wakeup(currentHandle)
            }
            AndroidReleasePlan(api, currentHandle, currentSurfaceRef, currentEventJob)
        }
        releasePlan.eventJob?.cancelAndJoin()
        releasePlan.api?.let { api ->
            try {
                if (releasePlan.surfaceRef != 0L) {
                    api.deleteSurfaceRef(releasePlan.surfaceRef)
                }
                if (releasePlan.handle != 0L) {
                    api.terminateDestroy(releasePlan.handle)
                }
            } catch (error: RuntimeException) {
                return failure(
                    operation = MpvEngineOperation.Release,
                    message = "Failed to release Android libmpv runtime.",
                    cause = error.message,
                )
            }
        }
        scope.cancel()
        return success()
    }

    private suspend fun consumeEvents(api: AndroidMpvNativeApi, currentHandle: Long) {
        try {
            while (currentCoroutineContext().isActive && eventLoopActive.get()) {
                val event = try {
                    api.waitEvent(currentHandle)
                } catch (error: RuntimeException) {
                    eventFlow.emit(eventProcessingFailure(error))
                    continue
                }
                if (event == null) continue
                if (event.eventId == AndroidMpvConstants.EventNone && !eventLoopActive.get()) break
                val events = mutex.withLock { processEventLocked(event) }
                for (mapped in events) {
                    eventFlow.emit(mapped)
                }
            }
        } catch (error: CancellationException) {
            throw error
        }
    }

    private fun eventProcessingFailure(error: Throwable): MpvEngineEvent.Error = MpvEngineEvent.Error(
        MpvEngineFailure(
            operation = MpvEngineOperation.Initialize,
            message = "Android libmpv event processing failed.",
            cause = error.message ?: error::class.qualifiedName,
        ),
    )

    private fun processEventLocked(event: AndroidMpvNativeEvent): List<MpvEngineEvent> = buildList {
        when (event.eventId) {
            AndroidMpvConstants.EventNone -> Unit
            AndroidMpvConstants.EventShutdown -> add(MpvEngineEvent.State(PlayerState.Stopped))
            AndroidMpvConstants.EventStartFile -> add(MpvEngineEvent.State(PlayerState.Loading))
            AndroidMpvConstants.EventFileLoaded -> {
                fileLoaded = true
                pendingLoad = null
                add(MpvEngineEvent.State(if (desiredPaused) PlayerState.Ready else PlayerState.Playing))
                currentLoad?.sourceId?.let { add(MpvEngineEvent.Source(it)) }
                currentLoad?.let { load ->
                    addAll(applyInitialTrackSelectionLocked(load))
                    add(MpvEngineEvent.Tracks(load.tracks, load.selectedTracks))
                }
                val selectedSubtitleTrackId = currentLoad?.selectedTracks?.subtitleTrackId
                pendingExternalSubtitles.forEach { subtitle ->
                    if (subtitle.trackId == selectedSubtitleTrackId) return@forEach
                    val addResult = addExternalSubtitleLocked(subtitle, select = false)
                    if (addResult is MpvEngineResult.Failure) {
                        add(MpvEngineEvent.Error(addResult.failure))
                    }
                }
                pendingExternalSubtitles = emptyList()
                pendingSeek?.let { seek ->
                    val seekResult = executeSeekLocked(seek)
                    if (seekResult is MpvEngineResult.Failure) {
                        add(MpvEngineEvent.Error(seekResult.failure))
                    }
                }
            }
            AndroidMpvConstants.EventVideoReconfig -> Unit
            AndroidMpvConstants.EventSeek -> add(MpvEngineEvent.State(PlayerState.Buffering))
            AndroidMpvConstants.EventPlaybackRestart -> {
                pendingSeek?.let { seek ->
                    pendingSeek = null
                    add(MpvEngineEvent.SeekCompleted(positionFromSeconds(seek.position.position.inWholeMilliseconds / 1000.0)))
                }
                add(MpvEngineEvent.State(if (desiredPaused) PlayerState.Paused else PlayerState.Playing))
            }
            AndroidMpvConstants.EventLogMessage -> logSink.log(event)
            AndroidMpvConstants.EventEndFile -> add(endFileEvent(event))
            AndroidMpvConstants.EventPropertyChange -> propertyEvent(event)?.let(::add)
            AndroidMpvConstants.EventQueueOverflow -> add(
                MpvEngineEvent.Error(
                    MpvEngineFailure(
                        operation = MpvEngineOperation.Initialize,
                        message = "Android libmpv event queue overflowed before the backend could drain it.",
                    ),
                ),
            )
        }
    }

    private fun propertyEvent(event: AndroidMpvNativeEvent): MpvEngineEvent? {
        if (event.dataType != AndroidMpvConstants.DataProperty) return null
        return when (event.propertyName) {
            "time-pos" -> {
                lastPositionSeconds = event.doubleValue
                MpvEngineEvent.Position(positionFromSeconds(event.doubleValue))
            }
            "duration" -> {
                lastDurationSeconds = event.doubleValue
                null
            }
            "pause" -> {
                desiredPaused = event.booleanValue
                if (fileLoaded) {
                    MpvEngineEvent.State(if (event.booleanValue) PlayerState.Paused else PlayerState.Playing)
                } else {
                    null
                }
            }
            "paused-for-cache" -> {
                lastBufferingActive = event.booleanValue
                MpvEngineEvent.Buffering(
                    PlayerBufferingState(
                        isBuffering = event.booleanValue,
                        cachedRanges = readCachedRanges(),
                        downloadRateBytesPerSec = lastCacheSpeedBytesPerSec,
                    ),
                )
            }
            "cache-speed" -> {
                // mpv reports cache-speed as int64 bytes/sec; keep the latest so the next
                // buffering state carries the current download rate for the overlay indicator.
                lastCacheSpeedBytesPerSec = event.longValue
                MpvEngineEvent.Buffering(
                    PlayerBufferingState(
                        isBuffering = lastBufferingActive,
                        // 缓存区间随 cache-speed 的每秒一次通知一并刷新：seekable-ranges 是 NODE
                        // 属性，只能整体读取解析（子路径不可读、无法 observe），借这个既有的秒级
                        // 心跳采样即可，无需为它再开一条轮询。
                        cachedRanges = readCachedRanges(),
                        downloadRateBytesPerSec = lastCacheSpeedBytesPerSec,
                    ),
                )
            }
            "speed" -> {
                val rate = event.doubleValue
                if (rate <= 0.0) {
                    Log.w("Yanamix mpv", "mpv reported non-positive playback speed $rate; ignored")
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
     * 只能整体读为字符串再解析：该属性是 NODE 类型，其子路径经字符串接口一律返回 null，
     * 也因此无法用 observeProperty 订阅，只能在合成缓冲状态时现读。
     *
     * 属性不可用时返回 null → UI 不画缓存段，不臆造空列表（能力缺席即隐藏）。
     */
    private fun readCachedRanges(): List<CachedRange>? {
        val api = nativeApi ?: return null
        if (handle == 0L) return null
        val cacheState = api.getPropertyString(handle, "demuxer-cache-state")
        enforceDiskCacheLimit(api, cacheState)
        return DemuxerCacheStateParser.parseSeekableRanges(cacheState)
    }

    /**
     * 磁盘缓存上限：达到用户设定容量即停止继续落盘。判定与影响范围见 [DiskCacheLimiter]。
     *
     * 只关闭 `cache-on-disk`，不清缓存、不中断播放：已落盘部分仍可 seek（实测确认），
     * 内存缓存继续按前后向上限工作，缓存段照常显示。仅日志留痕，不打扰用户。
     * 恢复时机为下次 load 新媒体（mpv 关闭媒体即删缓存文件，每集是全新预算）。
     */
    private fun enforceDiskCacheLimit(api: AndroidMpvNativeApi, cacheState: String?) {
        val used = DemuxerCacheStateParser.parseFileCacheBytes(cacheState)
        if (!DiskCacheLimiter.shouldDisable(cacheSettings?.diskLimitBytes, used, diskCacheDisabled)) return
        diskCacheDisabled = true
        val result = api.setPropertyString(handle, "cache-on-disk", "no")
        if (result == 0) {
            Log.i(
                "Yanamix mpv",
                "disk cache limit reached ($used B >= ${cacheSettings?.diskLimitBytes} B); stopped writing " +
                    "new data to disk. Already-cached content stays seekable and memory caching continues; " +
                    "the limit resets on the next media load.",
            )
        } else {
            Log.w(
                "Yanamix mpv",
                "disk cache limit reached but mpv rejected cache-on-disk=no; the cache file will keep growing",
            )
        }
    }

    private fun endFileEvent(event: AndroidMpvNativeEvent): MpvEngineEvent {
        fileLoaded = false
        pendingExternalSubtitles = emptyList()
        val reason = when (event.endFileReason) {
            AndroidMpvConstants.EndFileReasonEof -> MpvEndFileReason.Completed
            AndroidMpvConstants.EndFileReasonStop,
            AndroidMpvConstants.EndFileReasonQuit,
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
                    cause = event.error.takeIf { it != 0 }?.let { nativeApi?.errorString(it) ?: "mpv error $it" },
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
            args = arrayOf("loadfile", request.uri, "replace"),
        )
    }

    private fun executeSeekLocked(request: MpvSeekRequest): MpvEngineResult<Unit> {
        pendingSeek = request
        return commandLocked(
            operation = MpvEngineOperation.Seek,
            args = arrayOf(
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
        }.toTypedArray(),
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

    private fun commandLocked(operation: MpvEngineOperation, args: Array<String>): MpvEngineResult<Unit> {
        val api = nativeApi ?: return notInitialized(operation)
        val currentHandle = handle.takeIf { it != 0L } ?: return notInitialized(operation)
        return try {
            val code = api.command(currentHandle, args)
            if (code < 0) nativeFailure(operation, args.firstOrNull() ?: "mpv command", code) else success()
        } catch (error: RuntimeException) {
            failure(operation, "Android libmpv command failed.", error.message)
        }
    }

    private fun commandAsyncLocked(
        operation: MpvEngineOperation,
        replyUserdata: Long,
        args: Array<String>,
    ): MpvEngineResult<Unit> {
        val api = nativeApi ?: return notInitialized(operation)
        val currentHandle = handle.takeIf { it != 0L } ?: return notInitialized(operation)
        return try {
            val code = api.commandAsync(currentHandle, replyUserdata, args)
            if (code < 0) nativeFailure(operation, args.firstOrNull() ?: "mpv async command", code) else success()
        } catch (error: RuntimeException) {
            failure(operation, "Android libmpv async command failed.", error.message)
        }
    }

    private fun setOptionStringLocked(
        operation: MpvEngineOperation,
        name: String,
        value: String,
    ): MpvEngineResult<Unit> {
        val api = nativeApi ?: return notInitialized(operation)
        val currentHandle = handle.takeIf { it != 0L } ?: return notInitialized(operation)
        return try {
            val code = api.setOptionString(currentHandle, name, value)
            if (code < 0) nativeFailure(operation, "set option $name", code) else success()
        } catch (error: RuntimeException) {
            failure(operation, "Android libmpv option $name could not be set.", error.message)
        }
    }

    private fun setPropertyStringLocked(
        operation: MpvEngineOperation,
        name: String,
        value: String,
    ): MpvEngineResult<Unit> {
        val api = nativeApi ?: return notInitialized(operation)
        val currentHandle = handle.takeIf { it != 0L } ?: return notInitialized(operation)
        return try {
            val code = api.setPropertyString(currentHandle, name, value)
            if (code < 0) nativeFailure(operation, "set property $name", code) else success()
        } catch (error: RuntimeException) {
            failure(operation, "Android libmpv property $name could not be set.", error.message)
        }
    }

    private fun initializeCoreLocked(): MpvEngineResult<Unit> {
        if (coreInitialized) return success()
        val api = nativeApi ?: return notInitialized(MpvEngineOperation.Initialize)
        val currentHandle = handle.takeIf { it != 0L } ?: return notInitialized(MpvEngineOperation.Initialize)
        for (property in androidMpvObservedProperties) {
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
        val logCode = api.requestLogMessages(currentHandle, AndroidMpvLogLevel)
        if (logCode < 0) {
            destroyFailedInitializationLocked(api, currentHandle)
            return nativeFailure(
                operation = MpvEngineOperation.Initialize,
                action = "mpv_request_log_messages",
                code = logCode,
            )
        }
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
        eventLoopActive.set(true)
        eventJob = scope.launch { consumeEvents(api, currentHandle) }
        return success()
    }

    private fun requireInitializedLocked(operation: MpvEngineOperation): MpvEngineResult<Unit> =
        if (nativeApi != null && handle != 0L) success() else notInitialized(operation)

    private fun destroyFailedInitializationLocked(api: AndroidMpvNativeApi, currentHandle: Long) {
        try {
            api.terminateDestroy(currentHandle)
        } finally {
            nativeApi = null
            handle = 0L
            coreInitialized = false
            eventLoopActive.set(false)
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
        message = "Android libmpv engine is not initialized.",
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

    private data class AndroidReleasePlan(
        val api: AndroidMpvNativeApi?,
        val handle: Long,
        val surfaceRef: Long,
        val eventJob: Job?,
    )

    private data class ObservedProperty(
        val userdata: Long,
        val name: String,
        val format: Int,
    )

    private companion object {
        const val LoadCommandReplyUserdata = 2001L
        const val AndroidMpvLogLevel = "info"

        val androidMpvObservedProperties = listOf(
            ObservedProperty(1L, "time-pos", AndroidMpvConstants.FormatDouble),
            ObservedProperty(2L, "duration", AndroidMpvConstants.FormatDouble),
            ObservedProperty(3L, "pause", AndroidMpvConstants.FormatFlag),
            ObservedProperty(4L, "paused-for-cache", AndroidMpvConstants.FormatFlag),
            ObservedProperty(5L, "cache-speed", AndroidMpvConstants.FormatInt64),
            ObservedProperty(6L, "speed", AndroidMpvConstants.FormatDouble),
            // 缓存区间不在此 observe：demuxer-cache-state 是 NODE 属性，本层只有字符串通道，
            // 其子路径实测一律返回 null。改为在合成缓冲状态时整体读取并解析（readCachedRanges），
            // 借 cache-speed 的秒级通知作为采样心跳。
        )
    }
}

internal fun androidMpvInitialOptions(): List<Pair<String, String>> = buildList {
    add("config" to "no")
    add("terminal" to "no")
    add("force-window" to "yes")
    add("opengl-es" to "yes")
    add("vo" to "gpu-next")
    add("gpu-api" to "opengl")
    add("gpu-context" to "android")
    add("hwdec" to "mediacodec-copy")
    add("blend-subtitles" to "no")
    add("sub-hdr-peak" to "sdr")
    add("image-subs-hdr-peak" to "sdr")
    // Android libmpv has no runtime font provider (device logs: "can't find selected font provider"),
    // so libass cannot select fonts by name. It does load every font in sub-fonts-dir as an embedded
    // memory font, so we point it at the Android system font directory and name a face that exists
    // there. Without this, OSD text (the stats data layer) and text subtitles render nothing even
    // though their properties are set. If no known system font dir exists the block is skipped.
    androidLibassFont()?.let { font ->
        add("sub-fonts-dir" to font.dir)
        add("sub-font" to font.family)
        add("osd-font" to font.family)
    }
    add("pause" to "yes")
}

private data class AndroidLibassFont(val dir: String, val family: String)

/**
 * 播放缓存选项。未下发配置（null）时返回空列表，保持 mpv/上游默认行为不变。
 *
 * 磁盘缓存必须同时给目录：`demuxer-cache-dir` 留空时 mpv 记录
 * `[lavf] Failed to create file cache` 并**静默**退回内存缓存（实测确认）。
 * Android 须传应用私有缓存目录（由装配层提供）。
 */
internal fun androidMpvCacheOptions(settings: PlayerCacheSettings?): List<Pair<String, String>> {
    if (settings == null) return emptyList()
    return buildList {
        add("demuxer-max-bytes" to settings.forwardBytes.toString())
        add("demuxer-max-back-bytes" to settings.backwardBytes.toString())
        val dir = settings.diskCacheDir
        if (settings.diskLimitBytes != null && dir != null) {
            add("demuxer-cache-dir" to dir)
            add("cache-on-disk" to "yes")
        }
    }
}

// First readable Android system font, paired with the family name embedded in that file so libass can
// select it once the directory is loaded as embedded memory fonts. Returns null when none are present,
// leaving mpv's font behaviour unchanged.
private fun androidLibassFont(): AndroidLibassFont? {
    val systemFonts = "/system/fonts"
    if (!java.io.File(systemFonts).isDirectory) return null
    val family = listOf(
        "Roboto-Regular.ttf" to "Roboto",
        "RobotoStatic-Regular.ttf" to "Roboto",
        "DroidSans.ttf" to "Droid Sans",
        "NotoSans-Regular.ttf" to "Noto Sans",
    ).firstOrNull { (file, _) -> java.io.File(systemFonts, file).canRead() }?.second ?: return null
    return AndroidLibassFont(dir = systemFonts, family = family)
}


internal fun interface AndroidMpvLogSink {
    fun log(message: AndroidMpvNativeEvent)

    companion object {
        val androidLog = AndroidMpvLogSink { message ->
            val text = message.logText?.trimEnd().orEmpty()
            Log.i("Yanamix mpv", "[${message.logLevel}][${message.logPrefix}] $text")
        }
    }
}

package me.paxton.yanamix.videoplayer.backend.mediamp

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerCacheStorage
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 网络速率的**真实网络统计生命周期**验证：受控 localhost HTTP 片源 → 公共
 * `PlayerBufferingState.downloadRateBytesPerSec`，覆盖 D-R1/D-R2/D-R3 要求的边界。
 *
 * 判定方式不用 `player.events.first { ... }`：`events` 是 replay=32 的 SharedFlow，晚订阅或
 * `first {}` 可能命中上一媒体留在 replay 里的事件。这里在**任何动作之前**启动
 * [MediampPlayerEventRecorder]，按「本次动作前记录的条数」确定 Loading / SourceChanged / Stopped /
 * Released 边界下标，再检查该边界之后**全部已观察**的 [PlayerEvent.BufferingChanged]。
 *
 * 每个「本地文件」阶段还要求**本阶段 SourceChanged 之后**至少有一条缓冲快照：SourceChanged 在
 * setMediaData 返回后才发出，因此这条快照证明观察到的是文件媒体的稳定态，而不是装载窗口内的瞬时样本
 * （仅凭 Loading 之后的样本无法排除后者）。
 *
 * 媒体来自环境变量 [FIXTURE_ENV] 指向的本地 MP4（只读使用，不复制、不改写）；缺变量或缺文件时用
 * JUnit `Assume` 显式跳过，不把「未验」记成通过。同一文件既经 HTTP 提供（网络源语义）又直接以
 * `file:` URI 播放（本地文件语义）——**只有真实文件 URI 能证明「本地文件不上报速率」**，
 * `av://lavfi` 会被上游按非 `file` scheme 判成网络源，不能充当该证据。
 *
 * 需要真实 GPU 窗口（MediaMP 0.5 首次 open 依赖 Skiko redrawer，见 [withMediampTestSurface]）。
 */
class MediampNetworkRateLifecycleTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    /**
     * 单例内的多段真实播放：装载（HTTP）→ 原地换源（文件）→ 换回（HTTP）→ 换集（文件）→
     * 重新装载（HTTP，使 stop 前速率确为正）→ 停止。`@Test(timeout)` 是**测试终止预算**，按本类每段
     * 真实 open 的既有 60s 口径叠加，不是产品等待限制。
     */
    @Test(timeout = 300_000)
    fun rateFollowsEveryMediaBoundaryAndClearsBeforeStopped() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        val fixture = requireNetworkRateFixture()
        runBlocking {
            MediampTestHttpMediaServer(fixture, THROTTLED_SERVER_BYTES_PER_SECOND).use { server ->
                val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
                val recorder = MediampPlayerEventRecorder(player, CoroutineScope(Dispatchers.Default))
                try {
                    withMediampTestSurface(player) {
                        val mixed = PlayerMedia(
                            id = "mixed",
                            sources = listOf(
                                PlayerMediaSource(id = "http-source", uri = server.url),
                                PlayerMediaSource(id = "file-source", uri = fixture.toUri().toString()),
                            ),
                        )

                        // ---- 1) 网络源：受控 HTTP 流必须报出正速率（0 是空闲，不是「有速率」）
                        val phaseLoadHttp = recorder.size
                        assertIs<PlayerResult.Success<Unit>>(withTimeout(60_000) { player.load(mixed, null) })
                        player.play()
                        val httpPhase = awaitPhase(
                            recorder = recorder,
                            phaseStart = phaseLoadHttp,
                            description = "the HTTP source to report a positive download rate",
                        ) { observation -> observation.ratesAfterLoading.any { it != null && it > 0L } }
                        assertTrue(
                            httpPhase.ratesAfterLoading.any { it != null && it > 0L },
                            "a throttled HTTP source must report a positive download rate; " +
                                "observed=${httpPhase.ratesAfterLoading}",
                        )
                        assertTrue(
                            httpPhase.ratesAfterLoading.all { it == null || it >= 0L },
                            "the mapped rate must never be negative (the upstream sentinel maps to null); " +
                                "observed=${httpPhase.ratesAfterLoading}",
                        )

                        // ---- 2) 原地换源到本地文件：边界之后一律 null（旧网络值不得残留），且必须观察到
                        //      本阶段 SourceChanged 之后的缓冲快照（文件稳定态，不只是装载窗口内的样本）。
                        val phaseSelectFile = recorder.size
                        assertIs<PlayerResult.Success<Unit>>(player.selectSource("file-source"))
                        val filePhase = awaitPhase(
                            recorder = recorder,
                            phaseStart = phaseSelectFile,
                            description = "buffering snapshots for the local file source",
                        ) { observation ->
                            observation.ratesAfterLoading.count { it == null } >= MIN_SAMPLES_PER_PHASE &&
                                observation.ratesAfterSourceChanged.isNotEmpty()
                        }
                        assertTrue(
                            filePhase.ratesAfterLoading.size >= MIN_SAMPLES_PER_PHASE,
                            "expected at least $MIN_SAMPLES_PER_PHASE buffering snapshots after Loading for the " +
                                "local file; observed=${filePhase.ratesAfterLoading}",
                        )
                        assertTrue(
                            filePhase.ratesAfterSourceChanged.isNotEmpty(),
                            "at least one buffering snapshot must be recorded after this phase's SourceChanged " +
                                "(proves the file media reached steady state, not only a mid-load transient)",
                        )
                        assertTrue(
                            filePhase.ratesAfterLoading.all { it == null },
                            "a local file must not report a download rate, and the previous HTTP rate must not " +
                                "survive the media boundary; observed=${filePhase.ratesAfterLoading}",
                        )

                        // ---- 3) 换回网络源：新媒体的速率必须重新出现（字段不能停在 null）
                        val phaseSelectHttp = recorder.size
                        assertIs<PlayerResult.Success<Unit>>(player.selectSource("http-source"))
                        val httpAgainPhase = awaitPhase(
                            recorder = recorder,
                            phaseStart = phaseSelectHttp,
                            description = "the HTTP source to report a rate again",
                        ) { observation -> observation.ratesAfterLoading.any { it != null } }
                        assertTrue(
                            httpAgainPhase.ratesAfterLoading.any { it != null },
                            "switching back to the network source must report a rate again; " +
                                "observed=${httpAgainPhase.ratesAfterLoading}",
                        )

                        // ---- 4) 换集（新的 PlayerMedia）到本地文件：同样不得残留网络速率
                        val phaseLoadFile = recorder.size
                        assertIs<PlayerResult.Success<Unit>>(
                            withTimeout(60_000) { player.load(fileOnlyMedia(fixture), null) },
                        )
                        val reloadedFilePhase = awaitPhase(
                            recorder = recorder,
                            phaseStart = phaseLoadFile,
                            description = "buffering snapshots after loading the local file as a new media",
                        ) { observation ->
                            observation.ratesAfterLoading.count { it == null } >= MIN_SAMPLES_PER_PHASE &&
                                observation.ratesAfterSourceChanged.isNotEmpty()
                        }
                        assertTrue(
                            reloadedFilePhase.ratesAfterSourceChanged.isNotEmpty(),
                            "at least one buffering snapshot must be recorded after this phase's SourceChanged",
                        )
                        assertTrue(
                            reloadedFilePhase.ratesAfterLoading.all { it == null },
                            "a freshly loaded local file must not inherit the previous media's download rate; " +
                                "observed=${reloadedFilePhase.ratesAfterLoading}",
                        )

                        // ---- 5) 停止前重新装载 HTTP 并**实收正速率**：否则 stop 清空的只是已为 null 的字段，
                        //      无法证明「停止会清掉一个真实存在的正值」。
                        val phaseLoadHttpBeforeStop = recorder.size
                        assertIs<PlayerResult.Success<Unit>>(withTimeout(60_000) { player.load(mixed, null) })
                        val httpBeforeStopPhase = awaitPhase(
                            recorder = recorder,
                            phaseStart = phaseLoadHttpBeforeStop,
                            description = "the HTTP source to report a positive rate right before stopping",
                        ) { observation -> observation.ratesAfterLoading.any { it != null && it > 0L } }
                        assertTrue(
                            httpBeforeStopPhase.ratesAfterLoading.any { it != null && it > 0L },
                            "the player must be downloading a positive rate before stop, otherwise the stop " +
                                "boundary does not test clearing a real value; " +
                                "observed=${httpBeforeStopPhase.ratesAfterLoading}",
                        )

                        // ---- 6) 停止：观察**完整**既有窗口（3s，对应 1s 采样三周期），检查 Stopped 之后
                        //      的所有缓冲快照；若窗口内没有任何 BufferingChanged，如实按「未发事件」报告，
                        //      不把空集说成已验证非空。
                        assertIs<PlayerResult.Success<Unit>>(player.stop())
                        recorder.awaitRecorded(30_000, "the Stopped state change") { events ->
                            events.any { it is PlayerEvent.StateChanged && it.to == PlayerState.Stopped }
                        }
                        val stopWindow = recorder.observeWindow(OBSERVATION_WINDOW_MILLIS)
                        val stoppedIndex = stopWindow.indexOfLast {
                            it is PlayerEvent.StateChanged && it.to == PlayerState.Stopped
                        }
                        val afterStopRates = stopWindow.bufferingRatesAfter(stoppedIndex)
                        assertTrue(
                            afterStopRates.all { it == null },
                            "no download rate may be observed after Stopped; observed=$afterStopRates",
                        )
                        assertTrue(
                            server.errors.isEmpty(),
                            "the test HTTP server must not fail on the server side; errors=${server.errors}",
                        )
                        println(
                            "[network-rate] httpPositive=${httpPhase.ratesAfterLoading.any { it != null && it > 0L }} " +
                                "fileSamples=${filePhase.ratesAfterLoading.size} " +
                                "fileAfterSourceChanged=${filePhase.ratesAfterSourceChanged.size} " +
                                "fileAllNull=${filePhase.ratesAfterLoading.all { it == null }} " +
                                "httpAgainAny=${httpAgainPhase.ratesAfterLoading.any { it != null }} " +
                                "reloadedFileSamples=${reloadedFilePhase.ratesAfterLoading.size} " +
                                "reloadedFileAfterSourceChanged=${reloadedFilePhase.ratesAfterSourceChanged.size} " +
                                "reloadedFileAllNull=${reloadedFilePhase.ratesAfterLoading.all { it == null }} " +
                                "httpBeforeStopPositive=${httpBeforeStopPhase.ratesAfterLoading.any { it != null && it > 0L }} " +
                                "afterStopBufferingEvents=${afterStopRates.size} " +
                                "afterStopAllNull=${afterStopRates.all { it == null }} " +
                                "serverRequests=${server.requests.size} serverErrors=${server.errors.size}",
                        )
                    }
                } finally {
                    recorder.close()
                    withContext(Dispatchers.IO) { player.release() }
                }
            }
        }
    }

    /**
     * D-R2 场景：**真实网络正速率 → release**，验证清空早于 Released 边界。release 会先停订阅并在
     * bufferingMutex 下清空/停用速率（不改变公共状态），再 `mediamp.close()`；因此无论上游何时异步
     * 提交 Released，边界之后都不应再出现带本媒体速率的 `BufferingChanged`。
     *
     * 观察窗口仍取既有 3s；窗口内没有缓冲事件时按「未发事件」如实报告，不宣称验证过非空集合。
     * `@Test(timeout)` 只是测试终止预算。
     */
    @Test(timeout = 240_000)
    fun releaseClearsTheActiveHttpRateBeforeTheReleasedBoundary() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        val fixture = requireNetworkRateFixture()
        runBlocking {
            MediampTestHttpMediaServer(fixture, THROTTLED_SERVER_BYTES_PER_SECOND).use { server ->
                val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
                val recorder = MediampPlayerEventRecorder(player, CoroutineScope(Dispatchers.Default))
                var releasePositiveBefore = false
                try {
                    withMediampTestSurface(player) {
                        val media = PlayerMedia(
                            id = "http-for-release",
                            sources = listOf(PlayerMediaSource(id = "http-source", uri = server.url)),
                        )
                        val phaseLoad = recorder.size
                        assertIs<PlayerResult.Success<Unit>>(withTimeout(60_000) { player.load(media, null) })
                        player.play()
                        val httpPhase = awaitPhase(
                            recorder = recorder,
                            phaseStart = phaseLoad,
                            description = "the HTTP source to report a positive rate before release",
                        ) { observation -> observation.ratesAfterLoading.any { it != null && it > 0L } }
                        releasePositiveBefore = httpPhase.ratesAfterLoading.any { it != null && it > 0L }
                        assertTrue(
                            releasePositiveBefore,
                            "the player must be downloading a positive rate before release, otherwise the release " +
                                "boundary does not test clearing a real value; " +
                                "observed=${httpPhase.ratesAfterLoading}",
                        )
                    }
                    // 释放放在窗口夹具之外（同本类其它用例）：不在窗口挂载期间拆除 native。
                    // 之前观测到的正速率仍需在 release 边界被清掉。
                    val phaseRelease = recorder.size
                    assertIs<PlayerResult.Success<Unit>>(player.release())
                    val releaseWindow = recorder.observeWindow(OBSERVATION_WINDOW_MILLIS)
                    val releasedIndex = releaseWindow.indexOfLast {
                        it is PlayerEvent.StateChanged && it.to == PlayerState.Released
                    }
                    assertTrue(
                        releasedIndex >= 0,
                        "the Released state change must be recorded after release(); " +
                            "observed=${releaseWindow.drop(phaseRelease)}",
                    )
                    val afterReleaseRates = releaseWindow.bufferingRatesAfter(releasedIndex)
                    assertTrue(
                        afterReleaseRates.all { it == null },
                        "no download rate may be observed after Released; observed=$afterReleaseRates",
                    )
                    assertTrue(
                        server.errors.isEmpty(),
                        "the test HTTP server must not fail on the server side; errors=${server.errors}",
                    )
                    println(
                        "[network-rate] releasePositiveBefore=$releasePositiveBefore " +
                            "releasedBoundaryFound=${releasedIndex >= 0} " +
                            "afterReleaseBufferingEvents=${afterReleaseRates.size} " +
                            "afterReleaseAllNull=${afterReleaseRates.all { it == null }} " +
                            "serverRequests=${server.requests.size} serverErrors=${server.errors.size}",
                    )
                } finally {
                    recorder.close()
                    withContext(Dispatchers.IO) { player.release() }
                }
            }
        }
    }

    /**
     * D5 场景一：持续下载 → 缓存填满进入空闲（**真实的 0，不是 null**）→ 回跳后重新出现正速率，
     * 并由服务端请求事实证明这次读取确实由 seek 触发。
     *
     * 两个几何条件都由 [SEEK_SCENARIO_CACHE] 保证，否则「seek 之后还有网络速率可观测」根本不成立：
     * - 预取时长必须小于样片长度。产品默认的 2 分钟会把整段 60s 一次性读进缓存，此后的 seek 全在
     *   内存里完成（实测：服务端只收到 2 条请求，seek 后 rate 恒为 0——那是**正确**结果而不是回归）。
     * - 回跳必须跳出 demuxer 回退缓存与已预取窗口；因此先等播放位置推进到
     *   [SEEK_BACKWARD_SAFE_POSITION_SECONDS] 之后再回跳，目标取 [SEEK_BACKWARD_TARGET_SECONDS]。
     *
     * 这不是对产品默认值的改动，只影响本用例构造的工厂实例。
     */
    @Test(timeout = 240_000)
    fun rateIsZeroWhileTheCacheIsIdleAndPositiveAgainAfterSeek() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        val fixture = requireNetworkRateFixture()
        runBlocking {
            MediampTestHttpMediaServer(fixture, THROTTLED_SERVER_BYTES_PER_SECOND).use { server ->
                val player = withTimeout(60_000) {
                    WindowsMediampMediaPlayerFactory(
                        mainDispatcher = mediampTestMachineDispatcher(),
                        cacheSettings = SEEK_SCENARIO_CACHE,
                    ).createPlayer()
                }
                val recorder = MediampPlayerEventRecorder(player, CoroutineScope(Dispatchers.Default))
                try {
                    withMediampTestSurface(player) {
                        val media = PlayerMedia(
                            id = "seek-scenario",
                            sources = listOf(PlayerMediaSource(id = "http-source", uri = server.url)),
                        )
                        val phaseStart = recorder.size
                        assertIs<PlayerResult.Success<Unit>>(withTimeout(60_000) { player.load(media, null) })
                        player.play()

                        val ratesBeforeIdle = awaitRatesAfterLoadingBoundary(
                            recorder = recorder,
                            phaseStart = phaseStart,
                            description = "the throttled HTTP source to report a positive rate",
                            waitFor = { rates -> rates.any { it != null && it > 0L } },
                        )
                        assertTrue(
                            ratesBeforeIdle.any { it != null && it > 0L },
                            "expected a positive rate while the cache is still filling; observed=$ratesBeforeIdle",
                        )

                        // 缓存填满后 mpv 停止读取：上游把「空闲」发布为真实的 0，映射必须保留 0（不能变 null）。
                        val idleRates = recorder.awaitRecorded(
                            60_000,
                            "the download rate to become exactly 0 while the cache is idle",
                        ) { events ->
                            events.bufferingRatesAfter(
                                requireNotNull(events.loadingBoundaryAfter(phaseStart)) {
                                    "the Loading boundary must already be recorded"
                                },
                            ).any { it == 0L }
                        }
                        val boundary = requireNotNull(idleRates.loadingBoundaryAfter(phaseStart))
                        val observedIdle = idleRates.bufferingRatesAfter(boundary)
                        assertTrue(
                            observedIdle.any { it == 0L },
                            "cache idle must be reported as a real 0 B/s (not null); observed=$observedIdle",
                        )

                        // 先让播放位置推进到远超回退缓存窗口处，再**回跳**到片头附近：此时回跳目标既不在
                        // demuxer 回退缓存（8 MiB≈3.4s）里，也不在已预取的流窗口里，mpv 无法在既有响应内
                        // 丢弃字节前进——必须重新发起网络读取。测试等待的是位置事件（信号驱动），不是固定时长。
                        recorder.awaitRecorded(
                            60_000,
                            "playback to advance past ${SEEK_BACKWARD_SAFE_POSITION_SECONDS}s before seeking back",
                        ) { events ->
                            val boundary = events.loadingBoundaryAfter(phaseStart)
                            boundary != null &&
                                events.bufferingRatesAfter(boundary).any { it == 0L } &&
                                events.firstIndexAfter(boundary) {
                                    it is PlayerEvent.PositionChanged &&
                                        it.position.position.inWholeSeconds >= SEEK_BACKWARD_SAFE_POSITION_SECONDS
                                } != null
                        }
                        val phaseSeek = recorder.size
                        val requestsBeforeSeek = server.requests.size
                        assertIs<PlayerResult.Success<Unit>>(
                            player.seek(PlayerPosition(SEEK_BACKWARD_TARGET_SECONDS.seconds)),
                        )
                        val afterSeek = recorder.awaitRecorded(60_000, "SeekCompleted for the backward seek") {
                            events ->
                            events.firstIndexAfter(phaseSeek) { it is PlayerEvent.SeekCompleted } != null
                        }
                        val seekIndex = requireNotNull(
                            afterSeek.firstIndexAfter(phaseSeek) { it is PlayerEvent.SeekCompleted },
                        ) { "the SeekCompleted event must have been recorded" }
                        val resumed = recorder.awaitRecorded(
                            60_000,
                            "the download rate to become positive again after the seek",
                        ) { events ->
                            events.bufferingRatesAfter(seekIndex).any { it != null && it > 0L }
                        }
                        val resumedRates = resumed.bufferingRatesAfter(seekIndex)
                        assertTrue(
                            resumedRates.any { it != null && it > 0L },
                            "seeking back outside every cache must resume a positive download rate; " +
                                "observed=$resumedRates",
                        )
                        // 速率为正的来源必须是 seek 引起的新网络读取，而不是常规补齐：查服务端请求事实。
                        val newRequests = server.requests.drop(requestsBeforeSeek)
                        assertTrue(
                            newRequests.any { it.startByte < SEEK_SCENARIO_EARLY_REQUEST_LIMIT_BYTES },
                            "the backward seek must have produced a new network request near the start of the " +
                                "sample (start<$SEEK_SCENARIO_EARLY_REQUEST_LIMIT_BYTES); " +
                                "newRequests=$newRequests allRequests=${server.requests}",
                        )
                        assertTrue(
                            server.errors.isEmpty(),
                            "the test HTTP server must not fail on the server side; errors=${server.errors}",
                        )
                        println(
                            "[network-rate] fillingPositive=${ratesBeforeIdle.any { it != null && it > 0L }} " +
                                "idleZeroSamples=${observedIdle.count { it == 0L }} " +
                                "idleNullSamples=${observedIdle.count { it == null }} " +
                                "resumedPositive=${resumedRates.any { it != null && it > 0L }} " +
                                "serverRequests=${server.requests}",
                        )
                    }
                } finally {
                    recorder.close()
                    withContext(Dispatchers.IO) { player.release() }
                }
            }
        }
    }

    private fun fileOnlyMedia(fixture: Path): PlayerMedia = PlayerMedia(
        id = "local-file",
        sources = listOf(PlayerMediaSource(id = "file-source", uri = fixture.toUri().toString())),
    )

    /** 一个媒体阶段的观察结果：完整事件快照 + 本阶段 Loading / SourceChanged 边界下标。 */
    private class PhaseObservation(
        private val events: List<PlayerEvent>,
        private val loadingBoundary: Int,
        private val sourceChanged: Int,
    ) {
        /** Loading 边界之后的全部速率（含 null）。 */
        val ratesAfterLoading: List<Long?> get() = events.bufferingRatesAfter(loadingBoundary)

        /** 本阶段 SourceChanged 之后的全部速率（含 null）。 */
        val ratesAfterSourceChanged: List<Long?> get() = events.bufferingRatesAfter(sourceChanged)
    }

    /**
     * 等到「本次动作之后新出现的 Loading 边界与 SourceChanged 都已出现」且 [waitFor] 成立，返回该时刻
     * 的完整事件快照（含两个边界下标）。等待由事件追加驱动；[waitFor] 只决定何时停止收集，不参与断言。
     */
    private suspend fun awaitPhase(
        recorder: MediampPlayerEventRecorder,
        phaseStart: Int,
        description: String,
        timeoutMillis: Long = 60_000,
        waitFor: (PhaseObservation) -> Boolean,
    ): PhaseObservation {
        val events = try {
            recorder.awaitRecorded(timeoutMillis, description) { recorded ->
                val loadingBoundary = recorded.loadingBoundaryAfter(phaseStart) ?: return@awaitRecorded false
                val sourceChanged = recorded.sourceChangedAfter(phaseStart) ?: return@awaitRecorded false
                waitFor(PhaseObservation(recorded, loadingBoundary, sourceChanged))
            }
        } catch (timeout: AssertionError) {
            throw AssertionError(
                "$timeout; phaseStart=$phaseStart snapshot=${recorder.snapshot()}",
                timeout,
            )
        }
        val loadingBoundary = requireNotNull(events.loadingBoundaryAfter(phaseStart)) {
            "the Loading boundary for \"$description\" was not recorded"
        }
        val sourceChanged = requireNotNull(events.sourceChangedAfter(phaseStart)) {
            "the SourceChanged event for \"$description\" was not recorded"
        }
        return PhaseObservation(events, loadingBoundary, sourceChanged)
    }

    /**
     * 等到「本次动作之后新出现的 Loading 边界」之后已有满足 [waitFor] 的速率样本，并返回该边界之后的
     * 全部速率（含 null）。用于不要求 SourceChanged 后样本的简单正速率阶段。
     */
    private suspend fun awaitRatesAfterLoadingBoundary(
        recorder: MediampPlayerEventRecorder,
        phaseStart: Int,
        description: String,
        timeoutMillis: Long = 60_000,
        waitFor: (List<Long?>) -> Boolean,
    ): List<Long?> {
        val events = try {
            recorder.awaitRecorded(timeoutMillis, description) { recorded ->
                val boundary = recorded.loadingBoundaryAfter(phaseStart) ?: return@awaitRecorded false
                waitFor(recorded.bufferingRatesAfter(boundary))
            }
        } catch (timeout: AssertionError) {
            throw AssertionError(
                "$timeout; phaseStart=$phaseStart snapshot=${recorder.snapshot()}",
                timeout,
            )
        }
        val boundary = requireNotNull(events.loadingBoundaryAfter(phaseStart)) {
            "the Loading boundary for \"$description\" was not recorded"
        }
        return events.bufferingRatesAfter(boundary)
    }

    private fun requireNetworkRateFixture(): Path {
        val raw = System.getenv(FIXTURE_ENV)
        assumeTrue(
            "$FIXTURE_ENV must point to a local MP4 sample (read-only reuse of the shared fixture)",
            !raw.isNullOrBlank(),
        )
        val path = Path.of(raw!!)
        assumeTrue("$FIXTURE_ENV must point to an existing file: $path", Files.isRegularFile(path))
        return path
    }

    private companion object {
        const val FIXTURE_ENV = "YANAMIX_NETWORK_RATE_FIXTURE"

        /**
         * 每连接节流目标。取 6 MiB/s：明显高于样片码率（约 2.4 MiB/s，不饿死播放），又远低于环回带宽，
         * 使「下载仍在进行」可持续数秒以上——正速率与空闲 0 因此都能被 1 秒采样观察到。
         */
        const val THROTTLED_SERVER_BYTES_PER_SECOND = 6L * 1024 * 1024

        /** 每个阶段至少要有这么多次缓冲快照，「之后全部为 null」才不是空断言。 */
        const val MIN_SAMPLES_PER_PHASE = 3

        /** Stopped/Released 之后的观察窗口；只扩大被检查的事件范围，不强制生产新增事件。 */
        const val OBSERVATION_WINDOW_MILLIS = 3_000L

        /** 回跳的目标位置：片头附近，确定在回退缓存与已预取窗口之外（见 [SEEK_SCENARIO_CACHE]）。 */
        const val SEEK_BACKWARD_TARGET_SECONDS = 2L

        /** 回跳前要求播放位置已推进到此处：使目标位置落在回退缓存（8 MiB≈3.4s）之外。 */
        const val SEEK_BACKWARD_SAFE_POSITION_SECONDS = 20L

        /**
         * 「回跳后的请求落在片头区间」的近似字节上限：2s 目标在 19 Mbps / 60s 的样片里约合 4.8 MB，
         * 取 20 MB（≈8s 之前）作为保守判据。样片不是严格 CBR，故只用来排除「仍在后段顺序读取」的情形，
         * 不当作精确的字节↔时间换算。
         */
        const val SEEK_SCENARIO_EARLY_REQUEST_LIMIT_BYTES = 20L * 1024 * 1024

        /**
         * 只用在本用例构造的工厂上：流预取 10s + demuxer 前向 64 MiB / 后向 8 MiB。
         *
         * 预取时长必须**小于**样片长度：产品默认的 2 分钟会把整段 60s 一次性拉进缓存，之后的 seek
         * 全在内存里完成、没有任何网络速率可观测（实测：请求日志只有 2 条，seek 后 rate 恒为 0）。
         * 本用例因此构造较小的预取窗口，使回跳到片头时仍有可观测的重新读取。
         */
        val SEEK_SCENARIO_CACHE = PlayerCacheSettings(
            forwardDuration = 10.seconds,
            storage = PlayerCacheStorage.Memory(
                forwardCapacityBytes = 64L * 1024 * 1024,
                backwardCapacityBytes = 8L * 1024 * 1024,
            ),
            diskCacheDir = null,
        )
    }
}

/**
 * 事件记录器：在**任何动作之前**开始收集 `player.events`，按追加顺序保存全部事件，供测试按
 * 「边界下标之后的全部事件」判定，而不是用 `first {}`——`events` 是 replay=32 的 SharedFlow，
 * `first {}` 可能被上一媒体留在 replay 缓冲区里的事件满足。
 *
 * 收集用 [CoroutineStart.UNDISPATCHED] 启动：协程在 `launch` 返回前就完成了订阅，因此不存在
 * 「订阅建立前的首批事件只能靠 replay 补回」的窗口。
 */
internal class MediampPlayerEventRecorder(
    player: MediaPlayer,
    scope: CoroutineScope,
) {
    private val recorded = CopyOnWriteArrayList<PlayerEvent>()
    private val revisions = MutableStateFlow(0)
    private val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        player.events.collect { event ->
            recorded.add(event)
            revisions.value = recorded.size
        }
    }

    /** 当前已记录条数：调用方在动作前取它当该阶段的起点下标。 */
    val size: Int get() = recorded.size

    /** 已记录事件的快照（并发安全副本），供失败诊断与边界定位使用。 */
    fun snapshot(): List<PlayerEvent> = recorded.toList()

    /**
     * 等到 [predicate] 对当前已记录事件成立，返回那时的快照。谓词由「每次追加触发 + 订阅时立即求值」
     * 驱动（[revisions] 的取值严格递增），不需要轮询；超时即断言失败并附上**完整**已记录事件
     * （不按固定条数截断，避免诊断隐藏真实时序）。
     */
    suspend fun awaitRecorded(
        timeoutMillis: Long,
        description: String,
        predicate: (List<PlayerEvent>) -> Boolean,
    ): List<PlayerEvent> = try {
        withTimeout(timeoutMillis) {
            revisions.first { predicate(recorded) }
            recorded.toList()
        }
    } catch (timeout: TimeoutCancellationException) {
        throw AssertionError(
            "timed out after ${timeoutMillis}ms waiting for $description; recorded ${recorded.size} events: " +
                recorded.toList(),
            timeout,
        )
    }

    /**
     * 固定时长的**观察窗口**：等待 [timeoutMillis] 再返回快照。用在 Stopped/Released 之后——判定的是
     * 「边界之后没有任何非 null 速率」，窗口本身只是扩大被检查的事件范围，不改变断言：事件不到达既不会
     * 让断言通过也不会让它失败，生产也不被要求在此新增事件。
     */
    suspend fun observeWindow(timeoutMillis: Long): List<PlayerEvent> {
        delay(timeoutMillis)
        return recorded.toList()
    }

    suspend fun close() {
        job.cancelAndJoin()
    }
}

/**
 * 从 [fromIndex] 起第一个「进入 [target] 状态」的事件下标；没有则 null。
 *
 * [fromIndex] 是**首个属于本阶段的下标**（调用方用动作前的 `recorder.size` 取值：追加是
 * 从该下标开始的），不是「动作前最后一个事件的下标」——差一就会跳过本阶段自己的边界事件。
 */
internal fun List<PlayerEvent>.loadingBoundaryAfter(fromIndex: Int): Int? = boundaryFrom(
    fromIndex = fromIndex,
    target = PlayerState.Loading,
)

/** 从 [fromIndex] 起第一个 [PlayerEvent.SourceChanged] 的事件下标；没有则 null（语义同 [loadingBoundaryAfter]）。 */
internal fun List<PlayerEvent>.sourceChangedAfter(fromIndex: Int): Int? =
    (fromIndex.coerceAtLeast(0) until size).firstOrNull { this[it] is PlayerEvent.SourceChanged }

private fun List<PlayerEvent>.boundaryFrom(fromIndex: Int, target: PlayerState): Int? =
    (fromIndex.coerceAtLeast(0) until size).firstOrNull { index ->
        (this[index] as? PlayerEvent.StateChanged)?.to == target
    }

/** [index] **之后**（不含该下标）全部缓冲事件里的速率值（含 null）；空列表表示该区间没有可检查的快照。 */
internal fun List<PlayerEvent>.bufferingRatesAfter(index: Int): List<Long?> =
    subList(index + 1, size)
        .filterIsInstance<PlayerEvent.BufferingChanged>()
        .map { it.buffering.downloadRateBytesPerSec }

/**
 * 从 [fromIndex] 起第一个满足 [predicate] 的事件下标；没有则 null（[fromIndex] 的含义同
 * [loadingBoundaryAfter]）。按下标而非 `indexOf(event)` 定位：事件是 data class，等值查找会命中
 * 更早的同值事件。
 */
internal fun List<PlayerEvent>.firstIndexAfter(
    fromIndex: Int,
    predicate: (PlayerEvent) -> Boolean,
): Int? = (fromIndex.coerceAtLeast(0) until size).firstOrNull { predicate(this[it]) }

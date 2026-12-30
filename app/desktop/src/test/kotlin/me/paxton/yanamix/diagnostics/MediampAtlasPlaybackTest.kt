package me.paxton.yanamix.diagnostics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import java.awt.Component
import java.awt.Container
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.security.MessageDigest
import java.util.Properties
import jdk.jfr.Enabled
import jdk.jfr.Event
import jdk.jfr.Name
import jdk.jfr.StackTrace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import me.paxton.yanamix.danmaku.DesktopDanmakuFrameSourceOwner
import me.paxton.yanamix.danmaku.rememberDesktopDanmakuFrameSource
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.ui.DanmakuFrameSource
import me.paxton.yanamix.danmaku.ui.DanmakuHost
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.danmaku.ui.DanmakuTextRendererFrame
import me.paxton.yanamix.danmaku.ui.DanmakuTextRendererProbe
import me.paxton.yanamix.danmaku.ui.LocalDanmakuFrameSource
import me.paxton.yanamix.danmaku.ui.LocalDanmakuWidthPreparationResolver
import androidx.compose.ui.platform.LocalFontFamilyResolver
import me.paxton.yanamix.danmaku.ui.LocalDanmakuTextRendererProbe
import me.paxton.yanamix.player.ForegroundTestWindow
import me.paxton.yanamix.player.PlayerEventRecorder
import me.paxton.yanamix.player.awaitClientCondition
import me.paxton.yanamix.player.changedFraction
import me.paxton.yanamix.player.luminanceStdDev
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.backend.mediamp.MediampVideoSurface
import me.paxton.yanamix.videoplayer.backend.mediamp.mediampMediaPlayerFactory
import me.paxton.yanamix.window.WindowsComposeFullscreenController
import org.jetbrains.skiko.SkiaLayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Name("yanamix.AtlasPlaybackWindow")
@Enabled(true)
@StackTrace(false)
internal class AtlasPlaybackWindowEvent : Event() {
    @JvmField var startNano = 0L
    @JvmField var endNano = 0L
    @JvmField var renderer = ""
}

/** Explicit dedicated Gradle tasks only. Actual synthetic video + production Host, no app/profile/server. */
class MediampAtlasPlaybackTest {
    @Test(timeout = 300_000)
    fun syntheticVideoUsesTheProductionRendererForTheMeasuredWindow() = runBlocking {
        check(System.getProperty("os.name").startsWith("Windows"))
        val directory = Path.of(checkNotNull(System.getProperty("yanamix.atlas.captureDir")))
        val media = Path.of(checkNotNull(System.getProperty("yanamix.atlas.media")))
        val expected = checkNotNull(System.getProperty("yanamix.atlas.expected"))
        val seconds = checkNotNull(System.getProperty("yanamix.atlas.seconds")).toLong()
        val corpus = System.getProperty("yanamix.atlas.corpus", "product")
        val tailTrigger = System.getProperty("yanamix.atlas.tailTrigger", "false").toBooleanStrict()
        require(!tailTrigger || expected == "atlas")
        val coroutineDebug = checkNotNull(System.getProperty("yanamix.atlas.expectedCoroutineDebug"))
        check(coroutineDebug == System.getProperty("kotlinx.coroutines.debug")) { "Capture coroutine debug must be configured before worker startup" }
        require(corpus in setOf("product", "cjk-12-distinct-long-prefix", "cjk-index158"))
        require(seconds > 0 && Files.isRegularFile(media)) { "Provide an existing controlled synthetic video through -Pyanamix.atlas.media" }
        require(Files.isRegularFile(Path.of(checkNotNull(System.getProperty("yanamix.atlas.presentMon"))))) { "Provide the controlled PresentMon executable" }
        require(Files.isRegularFile(Path.of(checkNotNull(System.getProperty("yanamix.atlas.pythonw"))))) { "Provide Windows pythonw.exe for the owned-session helper" }
        if (expected == "atlas") assertNull(System.getProperty("yanamix.experiment.danmakuTextRenderer"))
        Files.createDirectories(directory)
        val event = AtlasPlaybackWindowEvent().also { it.renderer = expected }
        UnifiedCapture.start(directory, installAwt = false).use {
            val state = DanmakuHostState()
            val slot = mutableStateOf<MediaPlayer?>(null)
            val overlay = mutableStateOf(false)
            val done = CompletableDeferred<Unit>()
            val firstDraw = CompletableDeferred<Unit>()
            val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
            val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
            check(threads.isThreadAllocatedMemorySupported && threads.isThreadAllocatedMemoryEnabled && threads.isThreadCpuTimeEnabled)
            var latest: DanmakuTextRendererFrame? = null
            var start = 0L
            var end = 0L
            var firstPulse = 0L
            var firstHostThreadName = ""
            var measured: DanmakuTextRendererFrame? = null
            var processCpuStart = 0L
            var processCpuEnd = 0L
            var workerCpu = 0L
            var workerAllocated = 0L
            var tailArmed = false
            val probe = object : DanmakuTextRendererProbe {
                override fun onFrame(frame: DanmakuTextRendererFrame) {
                    latest = frame
                    if (tailTrigger && !tailArmed && frame.hotPasses > 0) {
                        Class.forName("yanamix.diagnostics.SkikoAgent", true, ClassLoader.getSystemClassLoader())
                            .getMethod("armTailTrigger").invoke(null)
                        tailArmed = true
                    }
                    if (frame.renderer != expected) {
                        val cause = IllegalStateException("Expected production renderer $expected, observed ${frame.renderer}")
                        firstDraw.completeExceptionally(cause); done.completeExceptionally(cause)
                    } else firstDraw.complete(Unit)
                }
                override fun onFailure(cause: Throwable) { firstDraw.completeExceptionally(cause); done.completeExceptionally(cause) }
            }
            var lifetime: DesktopDanmakuFrameSourceOwner? = null
            var fullscreen: WindowsComposeFullscreenController? = null
            val window = withContext(Dispatchers.Swing) {
                val owner = DesktopDanmakuFrameSourceOwner().also { lifetime = it }
                val created = ComposeWindow()
                created.apply {
                    setSize(1280, 800)
                    setContent {
                        val actual = rememberDesktopDanmakuFrameSource(created, mainWindowContainsPlayer = true, owner = owner)
                        val observed = remember(actual) { object : DanmakuFrameSource {
                            override suspend fun withFrameNanos(onFrame: (Long) -> Unit) = actual.withFrameNanos { time ->
                                if (start == 0L) {
                                    firstPulse = time; start = System.nanoTime(); event.startNano = start; event.begin(); processCpuStart = os.processCpuTime
                                    firstHostThreadName = Thread.currentThread().name
                                }
                                onFrame(time)
                                if (!done.isCompleted && time - firstPulse >= seconds * 1_000_000_000L) {
                                    end = System.nanoTime(); event.endNano = end; event.end(); event.commit(); processCpuEnd = os.processCpuTime
                                    measured = latest
                                    latest?.workerThreadId?.takeIf { it > 0 }?.let {
                                        workerCpu = threads.getThreadCpuTime(it)
                                        workerAllocated = threads.getThreadAllocatedBytes(it)
                                    }
                                    done.complete(Unit)
                                }
                            }
                        } }
                        CompositionLocalProvider(
                            LocalDanmakuFrameSource provides observed,
                            LocalDanmakuTextRendererProbe provides probe,
                            LocalDanmakuWidthPreparationResolver provides LocalFontFamilyResolver.current,
                        ) {
                            Box(Modifier.fillMaxSize().background(Color.Black)) {
                                slot.value?.let { player -> MediampVideoSurface(player, Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Auto }) }
                                if (overlay.value) DanmakuHost(state)
                            }
                        }
                    }
                    isVisible = true
                    fullscreen = WindowsComposeFullscreenController(this).also { it.apply(true) }
                }
            }
            val cleanups = LinkedHashMap<String, suspend () -> Unit>()
            cleanups["window"] = { withContext(Dispatchers.Swing) { lifetime?.requestClose { fullscreen?.apply(false); window.dispose() } } }
            var primaryFailure: Throwable? = null
            try {
            val foreground = ForegroundTestWindow.show(window)
            cleanups["foreground"] = { foreground.releaseForegroundPin() }
            val player = mediampMediaPlayerFactory().createPlayer()
            cleanups["player"] = { withContext(Dispatchers.IO) { player.release() } }
            val recorder = PlayerEventRecorder(player)
            cleanups["recorder"] = { recorder.close() }
            var latestPosition = 0L
            var wantsPlay = false
            var firstFrame = false
            var buffering = false
            val feed = launch(Dispatchers.Swing) {
                player.events.collect { e ->
                    when (e) {
                        is PlayerEvent.StateChanged -> wantsPlay = e.to == PlayerState.Playing
                        is PlayerEvent.FirstFrameRendered -> firstFrame = true
                        is PlayerEvent.BufferingChanged -> buffering = e.buffering.isBuffering
                        is PlayerEvent.PositionChanged -> { latestPosition = e.position.position.inWholeMilliseconds; state.syncPosition(latestPosition, 1f) }
                        else -> Unit
                    }
                    state.setPaused(!(wantsPlay && firstFrame && !buffering))
                }
            }
            cleanups["feed"] = { feed.cancelAndJoin() }
            val frames = directory.resolve("frames")
            val watch = frames.fileSystem.newWatchService()
            frames.register(watch, ENTRY_CREATE)
            cleanups["trace"] = {
                try {
                    if (latest != null) while (Files.list(frames).use { files -> files.noneMatch { it.fileName.toString().endsWith(".csv") && !it.fileName.toString().contains(".timeline.") } }) {
                        withContext(Dispatchers.IO) { watch.take().also { it.pollEvents(); it.reset() } }
                    }
                } finally { watch.close() }
            }
            val present = PresentCapture(directory.resolve("presentmon"), directory)
            cleanups["present"] = { present.finish() }
            var worker: Thread? = null
            cleanups["worker"] = { withContext(Dispatchers.IO) { worker?.join() } }
            run {
                withContext(Dispatchers.Swing) { slot.value = player }
                val mark = recorder.mark()
                assertIs<PlayerResult.Success<Unit>>(player.load(PlayerMedia(id = "atlas-controlled", title = "controlled",
                    sources = listOf(PlayerMediaSource(id = "atlas-controlled", uri = media.toUri().toString()))), null))
                assertIs<PlayerResult.Success<Unit>>(player.play())
                recorder.awaitAfter(mark, "actual synthetic first frame") { it is PlayerEvent.FirstFrameRendered }
                val first = foreground.awaitClientCondition("live video before text", budgetMs = 20_000) { it.luminanceStdDev() > 20.0 }
                recorder.awaitAfter(mark, "second synthetic video frame") { it is PlayerEvent.PositionChanged && it.position.position.inWholeMilliseconds >= 1_200L }
                foreground.awaitClientCondition("moving video before text", budgetMs = 20_000) { it.luminanceStdDev() > 20.0 && first.changedFraction(it) > .01 }
                present.start()
                withContext(Dispatchers.Swing) {
                    val indices = if (corpus == "cjk-index158") listOf(158) else (0 until 2_000).toList()
                    val data = indices.map { index ->
                        // Exact historical input rule, routed through the current production Host/atlas.
                        val text = if (corpus == "product") "FRAME 测试弹幕 $index" else {
                            val glyphs = (0 until 12).map { (0x4E00 + (index * 12 + it) % 0x5200).toChar() }.joinToString("")
                            "FRAME $glyphs $index"
                        }
                        Danmaku(id = "product-$index", providerId = "controlled", playTimeMs = index * 100L,
                            color = 0xFFFFFF, text = text, location = DanmakuLocation.ROLLING)
                    }
                    Files.newBufferedWriter(directory.resolve("corpus.csv")).use { writer ->
                        writer.appendLine("index,play_time_ms,string_hash,text")
                        data.forEachIndexed { ordinal, entry -> writer.appendLine("${indices[ordinal]},${entry.playTimeMs},${entry.text.hashCode()},${entry.text}") }
                    }
                    state.repopulate(data, 0L, enterFromRightEdge = true)
                    state.setPaused(false)
                    overlay.value = true
                }
                firstDraw.await(); done.await()
                val snapshot = withContext(Dispatchers.Swing) { checkNotNull(measured) }
                assertEquals(expected, snapshot.renderer)
                if (expected == "atlas") { assertTrue(snapshot.hotPasses > 0 && snapshot.captures > 0); assertTrue(workerCpu >= 0 && workerAllocated > 0) }
                val layerConfiguration = withContext(Dispatchers.Swing) {
                    val layer = checkNotNull(findSkiaLayer(window))
                    layer.renderApi.toString() to layer.properties.gpuResourceCacheLimit
                }
                val actualApi = layerConfiguration.first
                assertEquals("DIRECT3D", actualApi)
                val expectedCacheLimit = System.getProperty("yanamix.atlas.expectedGpuResourceCacheLimit")?.toLong() ?: -1L
                assertEquals(expectedCacheLimit, layerConfiguration.second)
                worker = Thread.getAllStackTraces().keys.firstOrNull { it.id == snapshot.workerThreadId }
                val result = Properties().apply {
                    setProperty("renderer", snapshot.renderer); setProperty("default_renderer", (expected == "atlas").toString())
                    setProperty("tail_trigger_requested", tailTrigger.toString())
                    setProperty("tail_trigger_armed", tailArmed.toString())
                    setProperty("tail_trigger_fired", (tailTrigger && Class.forName(
                        "yanamix.diagnostics.SkikoAgent", true, ClassLoader.getSystemClassLoader(),
                    ).getMethod("tailTriggerFired").invoke(null) == true).toString())
                    setProperty("actual_api", actualApi.toString()); setProperty("start_nano", start.toString()); setProperty("end_nano", end.toString())
                    setProperty("skia_layer_gpu_cache_limit", layerConfiguration.second.toString())
                    setProperty("skiko_gpu_cache_property", System.getProperty("skiko.gpu.resourceCacheLimit") ?: "[unset]")
                    setProperty("seconds", seconds.toString()); setProperty("source", "vblank"); setProperty("video_layer", "Auto")
                    setProperty("coroutine_debug", coroutineDebug)
                    setProperty("cohort_width_prefetch", System.getProperty("yanamix.experiment.danmakuCohortWidthPrefetch", "false"))
                    setProperty("assertions_enabled", MediampAtlasPlaybackTest::class.java.desiredAssertionStatus().toString())
                    setProperty("first_host_thread_name", firstHostThreadName)
                    setProperty("coroutines_source", kotlinx.coroutines.Job::class.java.protectionDomain.codeSource.location.toExternalForm())
                    setProperty("corpus_entries", (if (corpus == "cjk-index158") 1 else 2000).toString()); setProperty("emission_interval_ms", "100")
                    setProperty("corpus", corpus)
                    setProperty("corpus_sha256", MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(directory.resolve("corpus.csv")))
                        .joinToString("") { "%02x".format(it) })
                    setProperty("hot_passes", snapshot.hotPasses.toString()); setProperty("captures", snapshot.captures.toString())
                    setProperty("resident", snapshot.resident.toString()); setProperty("ready", snapshot.ready.toString())
                    setProperty("worker_cpu_nanos", workerCpu.toString()); setProperty("worker_java_allocated_bytes", workerAllocated.toString())
                    setProperty("process_cpu_nanos", (processCpuEnd - processCpuStart).toString())
                }
                Files.newBufferedWriter(directory.resolve("playback.properties")).use { result.store(it, "Controlled production playback") }
            }
            } catch (failure: Throwable) { primaryFailure = failure; throw failure }
            finally {
                var cleanupFailure: Throwable? = null
                withContext(NonCancellable) {
                    for (name in listOf("present", "feed", "recorder", "foreground", "window", "player", "worker", "trace")) {
                        try { cleanups[name]?.invoke() }
                        catch (failure: Throwable) {
                            val previous = primaryFailure ?: cleanupFailure
                            if (previous != null) previous.addSuppressed(failure) else cleanupFailure = failure
                        }
                    }
                }
                if (primaryFailure == null) cleanupFailure?.let { throw it }
            }
        }
        val methodObserver = System.getProperty("yanamix.atlas.methodObserver", "true")
        require(methodObserver == "true" || methodObserver == "false")
        if (methodObserver == "true") {
            assertTrue(!Files.readString(directory.resolve("skiko-agent.log")).contains("FAILED="))
        } else {
            assertTrue(!Files.exists(directory.resolve("skiko-agent.log")), "Observer-off control must not install the method agent")
            assertTrue(ManagementFactory.getRuntimeMXBean().inputArguments.none { it.startsWith("-javaagent:") },
                "Observer-off control must not instrument methods through another agent")
        }
    }

    private class PresentCapture(private val out: Path, private val directory: Path) {
        private var process: Process? = null
        suspend fun start() {
            val helper = directory.resolve("presentmon-sidecar.py")
            checkNotNull(javaClass.getResourceAsStream("/atlas/presentmon_sidecar.py")).use { input -> Files.copy(input, helper) }
            process = withContext(Dispatchers.IO) {
                ProcessBuilder(checkNotNull(System.getProperty("yanamix.atlas.pythonw")), helper.toString(),
                    checkNotNull(System.getProperty("yanamix.atlas.presentMon")), ProcessHandle.current().pid().toString(), out.toString())
                    .redirectErrorStream(true).redirectOutput(directory.resolve("presentmon-helper.log").toFile()).start()
            }
            while (!Files.exists(out.resolve("ready.json"))) {
                check(checkNotNull(process).isAlive) { "Own-session PresentMon helper exited before readiness" }
                delay(100) // Existing capture-wrapper readiness polling, not an operation timeout.
            }
        }
        suspend fun finish() {
            val active = process ?: return
            if (Files.isDirectory(out)) Files.writeString(out.resolve("stop"), "stop this owned session\n")
            check(withContext(Dispatchers.IO) { active.waitFor() } == 0) { "Own-session PresentMon capture failed" }
            check(Files.isRegularFile(out.resolve("presentmon.csv")))
        }
    }

    private fun findSkiaLayer(component: Component): SkiaLayer? {
        if (component is SkiaLayer) return component
        if (component is Container) component.components.forEach { findSkiaLayer(it)?.let { layer -> return layer } }
        return null
    }
}

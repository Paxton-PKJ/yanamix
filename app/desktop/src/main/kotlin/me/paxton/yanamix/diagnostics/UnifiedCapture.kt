package me.paxton.yanamix.diagnostics

import com.sun.jna.ptr.LongByReference
import java.awt.Toolkit
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import jdk.jfr.Configuration
import jdk.jfr.Event
import jdk.jfr.FlightRecorder
import jdk.jfr.Label
import jdk.jfr.Name
import jdk.jfr.Recording
import me.paxton.yanamix.danmaku.DANMAKU_FRAME_SOURCE_FAILURE
import me.paxton.yanamix.danmaku.configuredDanmakuFrameSource
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel

internal const val UNIFIED_CAPTURE_DIR = "yanamix.diagnostics.captureDir"
internal const val UNIFIED_CAPTURE_MODE = "yanamix.diagnostics.captureMode"

internal enum class UnifiedCaptureMode(val setting: String) {
    Full("full"), Light("light");

    companion object {
        fun parse(value: String?): UnifiedCaptureMode = when (value) {
            null, "full" -> Full
            "light" -> Light
            else -> error("Invalid diagnostic capture mode: $value")
        }
    }
}

/** The full trace proved event stackwalking can dominate graph submission.
 * Light keeps explicit frame boundaries and GC, without statistical sampling,
 * per-dispatch bookkeeping, allocation/IO/wait events or any recorded stacks.
 * It remains an instrumented measurement, not a promise of zero overhead.
 */
private fun lightTraceSettings(): Map<String, String> = buildMap {
    FlightRecorder.getFlightRecorder().eventTypes.filter { it.name.startsWith("jdk.") }.forEach {
        put("${it.name}#enabled", "false")
    }
    for (name in listOf("jdk.GarbageCollection", "jdk.GCPhasePause", "jdk.SystemGC", "jdk.SafepointBegin",
        "jdk.SafepointStateSynchronization", "jdk.SafepointEnd", "jdk.ExecuteVMOperation",
        "jdk.ThreadStart", "jdk.ThreadEnd", "jdk.DataLoss")) {
        put("$name#enabled", "true")
        put("$name#stackTrace", "false")
    }
    for (name in listOf("yanamix.UnifiedClock", "yanamix.SkikoSpan", "yanamix.DanmakuCallback",
        "yanamix.PlayerBoundary", "yanamix.AppLog", "yanamix.EngineLog", "yanamix.StallContext",
        "yanamix.UserStutter", "yanamix.DanmakuDisplayPulse", "yanamix.WindowState", "yanamix.DispatcherStep",
        *PROBE_EVENTS.toTypedArray())) {
        put("$name#enabled", "true")
        put("$name#stackTrace", "false")
    }
    put("yanamix.AwtDispatch#enabled", "false")
}

@Name("yanamix.UnifiedClock")
@Label("QPC / nanoTime / UTC bracket around a JFR instant")
internal class UnifiedClockEvent : Event() {
    @JvmField var captureId = ""
    @JvmField var sequence = 0L
    @JvmField var qpcBefore = 0L
    @JvmField var qpcAfter = 0L
    @JvmField var qpcFrequency = 0L
    @JvmField var nanoBefore = 0L
    @JvmField var nanoAfter = 0L
    @JvmField var utcSecond = 0L
    @JvmField var utcNano = 0
}

/** Sampling periods are diagnostic resolution choices, never application budgets.
 * 2ms gives several opportunities within a 120Hz frame; samples remain statistical.
 * Wait/IO thresholds are ZERO so sub-frame waits are not silently filtered out.
 */
internal fun unifiedTraceSettings(mode: UnifiedCaptureMode = UnifiedCaptureMode.Full): Map<String, String> =
    if (mode == UnifiedCaptureMode.Light) lightTraceSettings() else buildMap {
    putAll(Configuration.getConfiguration("profile").settings)
    fun enable(name: String, vararg settings: Pair<String, String>) {
        put("$name#enabled", "true")
        settings.forEach { (key, value) -> put("$name#$key", value) }
    }
    enable("jdk.ExecutionSample", "period" to "2 ms")
    enable("jdk.NativeMethodSample", "period" to "2 ms")
    enable("jdk.ThreadCPULoad", "period" to "100 ms")
    for (name in listOf("jdk.ThreadPark", "jdk.JavaMonitorEnter", "jdk.JavaMonitorWait", "jdk.ThreadSleep",
        "jdk.FileRead", "jdk.FileWrite", "jdk.SocketRead", "jdk.SocketWrite", "jdk.SystemGC")) {
        enable(name, "threshold" to "0 ns", "stackTrace" to "true")
    }
    for (name in listOf("jdk.GarbageCollection", "jdk.GCPhasePause", "jdk.SafepointBegin",
        "jdk.SafepointStateSynchronization", "jdk.SafepointEnd", "jdk.ExecuteVMOperation")) {
        enable(name, "threshold" to "0 ns")
    }
    for (name in listOf("jdk.ThreadStart", "jdk.ThreadEnd", "jdk.DataLoss")) enable(name)
    enable("yanamix.DanmakuDisplayPulse", "stackTrace" to "false")
    enable("yanamix.WindowState", "stackTrace" to "false")
    enable("yanamix.DispatcherStep", "stackTrace" to "false")
    PROBE_EVENTS.forEach { enable(it, "stackTrace" to "false") }
}

/** Atlas texture/first-use, per-frame atlas UI cost, renderer generations and display output identity.
 * Disabled by annotation outside a capture; low-rate except AtlasFrame (one per Host draw). */
internal val PROBE_EVENTS = listOf("yanamix.DanmakuAtlasBuild", "yanamix.DanmakuAtlasFirstDraw",
    "yanamix.DanmakuAtlasFrame", "yanamix.DanmakuAtlasRenderer", "yanamix.DanmakuDisplayOutput", "yanamix.PlaybackScenario")

/** Independent opt-in capture; does not select a collector or change GC flags. */
internal class UnifiedCapture private constructor(
    val directory: Path,
    private val recording: Recording,
    private val receipt: Properties,
    private val queue: DiagnosticEventQueue?,
    private val logger: AppLogger? = null,
) : AutoCloseable {
    val captureId: String = directory.fileName.toString()
    private val qpc = GcQpcLibrary.INSTANCE
    private val frequency = LongByReference().also {
        check(qpc.QueryPerformanceFrequency(it) && it.value > 0) { "QPC frequency unavailable" }
    }.value
    private val sequence = AtomicLong()
    private val sampler = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "yanamix-diagnostic-clock").apply { isDaemon = true }
    }
    private var clockFailure: Throwable? = null
    private var closed = false

    @Synchronized
    internal fun markClock() {
        val event = UnifiedClockEvent()
        event.captureId = captureId
        event.sequence = sequence.incrementAndGet()
        val counter = LongByReference()
        check(qpc.QueryPerformanceCounter(counter)) { "QPC read failed" }
        event.qpcBefore = counter.value
        event.nanoBefore = System.nanoTime()
        // JFR startTime is explicitly INSIDE both monotonic brackets, not at commit below.
        event.begin()
        val utc = Instant.now()
        event.nanoAfter = System.nanoTime()
        check(qpc.QueryPerformanceCounter(counter)) { "QPC read failed" }
        event.qpcAfter = counter.value
        event.qpcFrequency = frequency
        event.utcSecond = utc.epochSecond
        event.utcNano = utc.nano
        event.commit()
    }

    private fun writeReceipt() {
        val temp = directory.resolve("runtime.properties.part")
        Files.newBufferedWriter(temp).use { receipt.store(it, "Private unified diagnostic capture") }
        Files.move(temp, directory.resolve("runtime.properties"), StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        sampler.shutdown()
        // A queued clock callback uses the same monitor and checks closed before running.
        try {
            queue?.uninstall()
            StallTraceContext.mark(StallTraceKind.CaptureClosing)
            markClock()
            recording.stop()
            recording.dump(directory.resolve("capture.jfr"))
            check(clockFailure == null) { "Clock sampler failed: $clockFailure" }
            System.getProperty(PLAYBACK_SCENARIO)?.let { spec ->
                receipt.setProperty("playback_scenario", spec)
                receipt.setProperty("playback_scenario_result", System.getProperty(PLAYBACK_SCENARIO_RESULT) ?: "not_finished")
            }
            System.getProperty(DANMAKU_FRAME_SOURCE_FAILURE)?.let { failure ->
                receipt.setProperty("danmaku_frame_source_failure", failure)
                error("Window frame source failed: $failure")
            }
            receipt.setProperty("state", "completed")
        } catch (failure: Throwable) {
            receipt.setProperty("state", "failed")
            receipt.setProperty("failure", failure.toString())
            throw failure
        } finally {
            recording.close()
            StallTraceContext.deactivate(captureId)
            writeReceipt()
        }
    }

    companion object {
        fun start(directory: Path, installAwt: Boolean = true, logger: AppLogger? = null): UnifiedCapture {
            val mode = UnifiedCaptureMode.parse(System.getProperty(UNIFIED_CAPTURE_MODE))
            check(System.getProperty("os.name").startsWith("Windows")) { "Unified capture requires Windows QPC" }
            check(System.getProperty(GC_CANDIDATE_MODE) == null && System.getProperty(GC_CAPTURE_PROFILE) == null) {
                "Unified capture cannot be combined with the GC experiment"
            }
            val root = directory.toRealPath()
            // The runner owns this fresh UUID directory; never overwrite another capture.
            check(!Files.exists(root.resolve("runtime.properties"))) { "Capture directory already used" }
            val frameDir = root.resolve("frames")
            Files.createDirectory(frameDir)
            check(System.getProperty("yanamix.experiment.danmakuTraceDir") == null &&
                System.getProperty("yanamix.experiment.danmakuCheckpoints") == null) { "Frame probe is owned by unified capture" }
            System.setProperty("yanamix.experiment.danmakuTraceDir", frameDir.toString())
            System.setProperty("yanamix.experiment.danmakuCheckpoints", (mode == UnifiedCaptureMode.Full).toString())
            val settings = unifiedTraceSettings(mode)
            val supported = FlightRecorder.getFlightRecorder().eventTypes.associateBy { it.name }
            // Validate our explicit additions; profile's optional JDK-specific settings stay as shipped.
            for ((key, _) in settings.filterKeys { Configuration.getConfiguration("profile").settings[it] != settings[it] }) {
                val (name, control) = key.split('#', limit = 2)
                // Custom classes may register later; JFR supports named future settings.
                if (name.startsWith("yanamix.")) continue
                val type = checkNotNull(supported[name]) { "Required JFR event unavailable: $name" }
                if (mode == UnifiedCaptureMode.Light && control == "stackTrace" &&
                    type.settingDescriptors.none { it.name == control }) continue
                check(type.settingDescriptors.any { it.name == control }) { "Required JFR setting unavailable: $key" }
            }
            val properties = Properties().apply {
                setProperty("schema", "1")
                setProperty("state", "recording")
                setProperty("capture_profile", mode.setting)
                setProperty("danmaku_frame_source", configuredDanmakuFrameSource())
                setProperty("frame_time_domain", if (configuredDanmakuFrameSource() == "vblank")
                    "System.nanoTime-at-DXGI-VBlank-wait-return" else "Compose-frame-clock")
                setProperty("capture_id", root.fileName.toString())
                setProperty("pid", ProcessHandle.current().pid().toString())
                setProperty("process_start_utc", ProcessHandle.current().info().startInstant().orElseThrow().toString())
                val creation = com.sun.jna.platform.win32.WinBase.FILETIME()
                check(com.sun.jna.platform.win32.Kernel32.INSTANCE.GetProcessTimes(
                    com.sun.jna.platform.win32.Kernel32.INSTANCE.GetCurrentProcess(), creation,
                    com.sun.jna.platform.win32.WinBase.FILETIME(), com.sun.jna.platform.win32.WinBase.FILETIME(),
                    com.sun.jna.platform.win32.WinBase.FILETIME(),
                )) { "Process creation time unavailable" }
                setProperty("process_start_filetime_100ns", ((creation.dwHighDateTime.toLong() shl 32) or
                    (creation.dwLowDateTime.toLong() and 0xffffffffL)).toString())
                setProperty("java_version", System.getProperty("java.runtime.version"))
                setProperty("jvm_arguments", ManagementFactory.getRuntimeMXBean().inputArguments.joinToString("\n"))
                setProperty("awt_enabled", installAwt.toString())
                setProperty("window_state_events_enabled", installAwt.toString())
                setProperty("dispatcher_step_events_enabled", "true")
                setProperty("awt_dispatch_enabled", (installAwt && mode == UnifiedCaptureMode.Full).toString())
                setProperty("frame_checkpoints_enabled", (mode == UnifiedCaptureMode.Full).toString())
                settings.forEach { (key, value) -> setProperty("jfr.$key", value) }
            }
            val recording = Recording()
            var queue: DiagnosticEventQueue? = null
            try {
                recording.name = "Yanamix-unified-${root.fileName}"
                recording.setToDisk(true)
                recording.maxSize = 0L
                recording.maxAge = null
                recording.settings = settings
                recording.enable(UnifiedClockEvent::class.java).withoutStackTrace()
                if (mode == UnifiedCaptureMode.Full) recording.enable(AwtDispatchEvent::class.java).withoutStackTrace()
                else recording.disable(AwtDispatchEvent::class.java)
                recording.enable(UserStutterEvent::class.java).withoutStackTrace()
                recording.enable(StallContextEvent::class.java).withoutStackTrace()
                recording.start()
                if (installAwt) {
                    queue = DiagnosticEventQueue(root.fileName.toString(), traceDispatch = mode == UnifiedCaptureMode.Full)
                    Toolkit.getDefaultToolkit().systemEventQueue.push(queue)
                }
                val capture = UnifiedCapture(root, recording, properties, queue, logger)
                capture.markClock()
                StallTraceContext.activate(capture.captureId)
                StallTraceContext.mark(StallTraceKind.CaptureStarted)
                capture.writeReceipt()
                // 1s is a calibration cadence, not a timeout or data retention limit.
                capture.sampler.scheduleAtFixedRate({
                    synchronized(capture) {
                        if (!capture.closed && capture.clockFailure == null) {
                            try { capture.markClock() } catch (failure: Throwable) {
                                capture.clockFailure = failure
                                capture.logger?.log(
                                    LogLevel.Error,
                                    "UnifiedCapture",
                                    "[Yanamix unified] clock sampler FAILED: $failure",
                                    cause = failure,
                                )
                            }
                        }
                    }
                }, 1, 1, TimeUnit.SECONDS)
                return capture
            } catch (failure: Throwable) {
                queue?.uninstall()
                recording.close()
                throw failure
            }
        }
    }
}

package me.paxton.yanamix.diagnostics

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.Native
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.platform.win32.WinBase.FILETIME
import com.sun.jna.ptr.LongByReference
import com.sun.management.HotSpotDiagnosticMXBean
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.time.Duration
import java.util.Properties
import java.util.UUID
import jdk.jfr.Recording
import kotlin.system.exitProcess
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel

internal const val GC_CANDIDATE_MODE = "yanamix.experiment.explicitGcMode"
internal const val GC_CANDIDATE_WORKTREE = "yanamix.diagnostics.gcCandidateWorktree"

internal interface GcQpcLibrary : StdCallLibrary {
    fun QueryPerformanceCounter(value: LongByReference): Boolean
    fun QueryPerformanceFrequency(value: LongByReference): Boolean

    companion object {
        val INSTANCE: GcQpcLibrary by lazy {
            Native.load("kernel32", GcQpcLibrary::class.java)
        }
    }
}

internal enum class GcCandidateMode(val value: String) {
    Baseline("baseline"), Concurrent("concurrent");

    companion object {
        fun parse(raw: String?): GcCandidateMode? = when (raw?.trim()?.lowercase()) {
            null -> null
            "baseline" -> Baseline
            "concurrent" -> Concurrent
            else -> error("Invalid $GC_CANDIDATE_MODE; expected baseline or concurrent")
        }
    }
}

internal fun requireGcCandidateFlags(mode: GcCandidateMode, flags: Map<String, String>) {
    check(flags["UseG1GC"] == "true") { "GC candidate requires the already selected G1 collector" }
    check(flags["DisableExplicitGC"] == "false") { "GC candidate must retain explicit collection requests" }
    check(flags["ExplicitGCInvokesConcurrent"] == (mode == GcCandidateMode.Concurrent).toString()) {
        "GC candidate mode and effective ExplicitGCInvokesConcurrent disagree"
    }
}

/** Opt-in, low-frequency evidence for the periodic explicit-GC candidate.
 *
 * No frame callbacks, GUI, player or dependency settings are changed. The only
 * candidate JVM flag is injected by the run task's argument provider. This code
 * verifies the effective values before the normal app starts, rather than
 * claiming that the requested flag was necessarily applied.
 */
internal class GcCandidateCapture private constructor(
    val directory: Path,
    val captureId: String,
    private val recording: Recording,
    private val receipt: Properties,
    private val logger: AppLogger? = null,
) : AutoCloseable {
    private var sequence = 0L
    private var closed = false
    private val qpc = GcQpcLibrary.INSTANCE
    private val frequency = LongByReference().also {
        check(qpc.QueryPerformanceFrequency(it)) { "QueryPerformanceFrequency failed" }
        check(it.value > 0) { "Invalid QPC frequency" }
    }.value

    private fun markClock() {
        val point = GcClockPoint().also { it.captureId = captureId; it.sequence = ++sequence }
        val counter = LongByReference()
        check(qpc.QueryPerformanceCounter(counter)) { "QueryPerformanceCounter failed" }
        val before = counter.value
        point.commit() // Instantaneous JFR startTime is bounded by the two QPC reads.
        check(qpc.QueryPerformanceCounter(counter)) { "QueryPerformanceCounter failed" }
        GcClockBracket().also {
            it.captureId = captureId
            it.sequence = sequence
            it.qpcBefore = before
            it.qpcAfter = counter.value
            it.qpcFrequency = frequency
            it.commit()
        }
    }

    private fun writeReceipt(first: Boolean = false) {
        val options = if (first) arrayOf(CREATE_NEW, WRITE) else arrayOf(TRUNCATE_EXISTING, WRITE)
        Files.newBufferedWriter(directory.resolve("receipt.properties"), UTF_8, *options).use {
            receipt.store(it, "Yanamix opt-in GC candidate; private runtime evidence")
        }
    }

    /** Serialize close requests; dump at most once, before JVM shutdown starts. */
    @Synchronized
    override fun close() {
        if (closed) return
        try {
            StallTraceContext.mark(StallTraceKind.CaptureClosing)
            markClock()
            recording.stop()
            recording.dump(directory.resolve("capture.jfr"))
            recording.close()
            receipt.setProperty("state", "completed")
            writeReceipt()
            logger?.log(
                LogLevel.Info,
                "GcCandidateCapture",
                "[Yanamix GC] capture complete: ${directory.resolve("receipt.properties")}",
            )
        } catch (failure: Throwable) {
            receipt.setProperty("state", "failed")
            receipt.setProperty("failure_class", failure.javaClass.name)
            try { writeReceipt() } catch (writeFailure: Throwable) { failure.addSuppressed(writeFailure) }
            try { recording.close() } catch (closeFailure: Throwable) { failure.addSuppressed(closeFailure) }
            throw failure
        } finally {
            StallTraceContext.deactivate(captureId)
            closed = true
        }
    }

    companion object {
        fun startIfRequested(logger: AppLogger? = null): GcCandidateCapture? {
            val rawProfile = System.getProperty(GC_CAPTURE_PROFILE)
            val profile = GcCaptureProfile.parse(rawProfile)
            val mode = GcCandidateMode.parse(System.getProperty(GC_CANDIDATE_MODE))
            if (mode == null) {
                check(rawProfile == null) { "$GC_CAPTURE_PROFILE requires $GC_CANDIDATE_MODE" }
                return null
            }
            val root = System.getProperty(GC_CANDIDATE_WORKTREE)
            check(!root.isNullOrBlank()) { "GC candidate requires the run task's worktree identity" }
            return start(Path.of(root), mode, profile, logger = logger)
        }

        /** The caller's application loop must RETURN rather than call System.exit.
         * JFR has its own concurrent JVM shutdown hook, so recording/dumping in a
         * second shutdown hook races an already-stopped recorder. Own the order:
         * application loop returns -> close/dump -> the original process exit.
         */
        fun runApplication(logger: AppLogger? = null, block: () -> Unit): Nothing {
            checkNotNull(startIfRequested(logger = logger)) { "GC candidate mode is not configured" }.use {
                StallTraceContext.mark(StallTraceKind.AppLoopStarted)
                try {
                    block()
                    StallTraceContext.mark(StallTraceKind.AppLoopReturned)
                } catch (failure: Throwable) {
                    StallTraceContext.mark(StallTraceKind.AppLoopFailed)
                    throw failure
                }
            }
            exitProcess(0)
        }

        fun start(
            worktree: Path,
            mode: GcCandidateMode,
            profile: GcCaptureProfile = GcCaptureProfile.Gc,
            logger: AppLogger? = null,
        ): GcCandidateCapture {
            check(System.getProperty("os.name").startsWith("Windows")) { "GC/PresentMon candidate requires Windows QPC" }
            val bean = checkNotNull(ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java)) {
                "HotSpot GC options unavailable"
            }
            val flags = listOf("UseG1GC", "ExplicitGCInvokesConcurrent", "DisableExplicitGC")
                .associateWith { bean.getVMOption(it).value }
            requireGcCandidateFlags(mode, flags)
            val root = worktree.toRealPath()
            // Validate existing ancestors before creating any subdirectory; a private
            // root junction must never send runtime evidence outside this worktree.
            var parent = root
            for (part in listOf("docs", ".private-archives", "danmaku-gc-candidate")) {
                val next = parent.resolve(part)
                if (Files.exists(next)) {
                    parent = next.toRealPath()
                    check(parent == next.toAbsolutePath().normalize()) { "GC evidence ancestor redirects the private path" }
                    check(Files.isDirectory(parent)) { "GC evidence ancestor is not a directory" }
                } else {
                    parent = Files.createDirectory(next).toRealPath()
                }
            }
            val id = UUID.randomUUID().toString()
            val directory = Files.createDirectory(parent.resolve(id))
            val creation = FILETIME()
            check(Kernel32.INSTANCE.GetProcessTimes(Kernel32.INSTANCE.GetCurrentProcess(), creation, FILETIME(), FILETIME(), FILETIME())) {
                "GetProcessTimes failed"
            }
            val creationTicks = (creation.dwHighDateTime.toLong() shl 32) or (creation.dwLowDateTime.toLong() and 0xffffffffL)
            val properties = Properties().apply {
                setProperty("schema", "1")
                setProperty("state", "recording")
                setProperty("capture_id", id)
                setProperty("process_id", ProcessHandle.current().pid().toString())
                setProperty("process_start_utc", ProcessHandle.current().info().startInstant().orElseThrow().toString())
                setProperty("process_start_filetime_100ns", creationTicks.toString())
                setProperty("mode", mode.value)
                setProperty("profile", profile.value)
                flags.forEach { (name, value) -> setProperty(name, value) }
            }
            val recording = Recording()
            try {
                recording.name = "Yanamix-GC-$id"
                recording.maxSize = 0L
                recording.maxAge = null
                recording.enable("jdk.SystemGC").withThreshold(Duration.ZERO).withStackTrace()
                for (event in listOf("jdk.GarbageCollection", "jdk.GCPhasePause")) {
                    recording.enable(event).withThreshold(Duration.ZERO).withoutStackTrace()
                }
                recording.enable(GcClockPoint::class.java).withThreshold(Duration.ZERO).withoutStackTrace()
                recording.enable(GcClockBracket::class.java).withThreshold(Duration.ZERO).withoutStackTrace()
                if (profile == GcCaptureProfile.Stalls) {
                    properties.setProperty("stall_profile_version", "1")
                    applyStallTraceProfile(recording).forEach { (key, value) ->
                        properties.setProperty("profile_setting.$key", value)
                    }
                }
                val capture = GcCandidateCapture(directory, id, recording, properties, logger)
                capture.writeReceipt(first = true)
                recording.start()
                capture.markClock()
                if (profile == GcCaptureProfile.Stalls) {
                    StallTraceContext.activate(id)
                    StallTraceContext.mark(StallTraceKind.CaptureStarted)
                }
                logger?.log(
                    LogLevel.Info,
                    "GcCandidateCapture",
                    "[Yanamix GC] mode=${mode.value} effective concurrent=${flags["ExplicitGCInvokesConcurrent"]}; receipt: ${directory.resolve("receipt.properties")}",
                )
                if (profile == GcCaptureProfile.Stalls) {
                    logger?.log(
                        LogLevel.Info,
                        "GcCandidateCapture",
                        "[Yanamix stalls] profile=stalls version=1; sampling and wait events active",
                    )
                }
                return capture
            } catch (failure: Throwable) {
                StallTraceContext.deactivate(id)
                properties.setProperty("state", "failed")
                properties.setProperty("failure_class", failure.javaClass.name)
                try {
                    Files.newBufferedWriter(directory.resolve("receipt.properties"), UTF_8).use { properties.store(it, null) }
                } catch (writeFailure: Throwable) { failure.addSuppressed(writeFailure) }
                try { recording.close() } catch (closeFailure: Throwable) { failure.addSuppressed(closeFailure) }
                throw failure
            }
        }
    }
}

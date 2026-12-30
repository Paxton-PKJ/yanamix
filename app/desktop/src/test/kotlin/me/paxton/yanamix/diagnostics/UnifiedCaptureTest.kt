package me.paxton.yanamix.diagnostics

import com.sun.jna.Native
import com.sun.jna.platform.win32.Kernel32
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.UUID
import jdk.jfr.consumer.RecordingFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.desktop.DesktopAppLogger
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.videoplayer.api.diagnostics.DiagnosticPlayerTrace

class UnifiedCaptureTest {
    // File descriptor I/O (for example a process stream) can produce a JFR event
    // with no path. Only the named file under this recording's UUID is evidence.
    private fun matchesFixtureIo(directory: Path, recordedPath: String?): Boolean =
        directory.resolve("fixture-io.txt").toString() == recordedPath

    @Test
    fun pathlessOrOtherRecordingIoDoesNotSatisfyFixtureCheck() {
        val directory = Path.of("recordings", "current").toAbsolutePath()
        val other = directory.resolveSibling("other").resolve("fixture-io.txt")
        assertFalse(matchesFixtureIo(directory, null))
        assertFalse(matchesFixtureIo(directory, other.toString()))
        assertTrue(matchesFixtureIo(directory, directory.resolve("fixture-io.txt").toString()))
    }

    @Test(timeout = 300_000) // Existing controlled-graphics budget, not a capture limit.
    fun realRecordingPreservesClockQueueIoLogsAndPlayerPair() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val directory = recordFixture("full")
        val receipt = Properties().apply { Files.newBufferedReader(directory.resolve("runtime.properties")).use(::load) }
        assertEquals("completed", receipt.getProperty("state"))
        assertEquals("true", receipt.getProperty("awt_enabled"))
        assertEquals("0 ns", receipt.getProperty("jfr.jdk.FileRead#threshold"))
        val events = RecordingFile.readAllEvents(directory.resolve("capture.jfr"))
        val clocks = events.filter { it.eventType.name == "yanamix.UnifiedClock" }
        assertTrue(clocks.size >= 4)
        for (clock in clocks) {
            assertTrue(clock.getLong("qpcAfter") >= clock.getLong("qpcBefore"))
            assertTrue(clock.getLong("nanoAfter") >= clock.getLong("nanoBefore"))
            assertTrue(clock.getLong("qpcFrequency") > 0)
        }
        assertEquals(clocks.map { it.getLong("sequence") }.distinct().size, clocks.size)
        val dispatch = events.filter { it.eventType.name == "yanamix.AwtDispatch" && it.getBoolean("postedObserved") }
        assertTrue(dispatch.isNotEmpty())
        assertTrue(dispatch.all { it.getLong("enteredNano") >= it.getLong("postedNano") &&
            it.getLong("exitedNano") >= it.getLong("enteredNano") && it.thread.osThreadId > 0 })
        for (eventName in listOf("jdk.FileWrite", "jdk.FileRead")) {
            assertTrue(events.any { it.eventType.name == eventName && matchesFixtureIo(directory, it.getString("path")) },
                "Missing $eventName for this recording's fixture-io.txt")
        }
        assertTrue(events.any { it.eventType.name == "jdk.SystemGC" })
        assertTrue(events.any { it.eventType.name == "yanamix.UserStutter" })
        assertTrue(events.any { it.eventType.name == "yanamix.SkikoSpan" &&
            it.getString("stage") == "org/jetbrains/skiko/FrameDispatcher.scheduleFrame()V" &&
            it.getLong("endNano") >= it.getLong("startNano") })
        assertTrue(!Files.readString(directory.resolve("skiko-agent.log")).contains("FAILED="))
        assertTrue(events.any { it.eventType.name == "yanamix.AppLog" && it.getString("message") == "synthetic-app-log" })
        assertTrue(events.any { it.eventType.name == "yanamix.EngineLog" && it.getString("message") == "synthetic-engine-log" })
        val pair = events.filter { it.eventType.name == "yanamix.PlayerBoundary" }
        assertEquals(listOf("begin", "end"), pair.map { it.getString("phase") })
        assertEquals(pair.first().getLong("invocationId"), pair.last().getLong("invocationId"))
        assertTrue(pair.last().getBoolean("completed"))
        assertTrue(events.none { it.eventType.name == "jdk.DataLoss" })
        assertSchedulerCoverage(directory, events)
    }

    @Test(timeout = 300_000)
    fun lightRecordingKeepsFrameClockGcAndF8WithoutSamplingOrStacks() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val directory = recordFixture("light")
        val receipt = Properties().apply { Files.newBufferedReader(directory.resolve("runtime.properties")).use(::load) }
        assertEquals("completed", receipt.getProperty("state"))
        assertEquals("light", receipt.getProperty("capture_profile"))
        assertEquals("false", receipt.getProperty("awt_dispatch_enabled"))
        assertEquals("false", receipt.getProperty("frame_checkpoints_enabled"))
        val excluded = listOf("jdk.ExecutionSample", "jdk.NativeMethodSample", "jdk.ObjectAllocationSample",
            "jdk.FileRead", "jdk.FileWrite", "jdk.SocketRead", "jdk.SocketWrite", "jdk.ThreadPark",
            "jdk.JavaMonitorEnter", "jdk.JavaMonitorWait", "yanamix.AwtDispatch")
        excluded.forEach { assertEquals("false", receipt.getProperty("jfr.$it#enabled"), it) }
        val events = RecordingFile.readAllEvents(directory.resolve("capture.jfr"))
        assertTrue(events.none { it.eventType.name in excluded })
        for (name in listOf("yanamix.UnifiedClock", "yanamix.UserStutter", "yanamix.SkikoSpan",
            "yanamix.AppLog", "yanamix.EngineLog", "yanamix.PlayerBoundary", "jdk.SystemGC", "jdk.GCPhasePause")) {
            assertTrue(events.any { it.eventType.name == name }, "Missing $name")
        }
        assertTrue(events.all { it.stackTrace == null }, "Light recording must not record event stacks")
        assertTrue(events.none { it.eventType.name == "jdk.DataLoss" })
        assertSchedulerCoverage(directory, events)
    }

    private fun assertSchedulerCoverage(directory: Path, events: List<jdk.jfr.consumer.RecordedEvent>) {
        val hash = Files.readString(directory.resolve("fixture-window-identity.txt")).toInt()
        val windows = events.filter { it.eventType.name == "yanamix.WindowState" && it.getInt("windowIdentityHash") == hash }
        assertTrue(windows.any { it.getString("phase") == "after" && it.getBoolean("showing") })
        assertTrue(windows.any { it.getString("phase") == "after" && !it.getBoolean("visible") })
        assertTrue(windows.all { it.getLong("nanoAfter") >= it.getLong("nanoBefore") })
        val steps = events.filter { it.eventType.name == "yanamix.DispatcherStep" }
        for (step in listOf("request_call", "try_send_result", "request_consumed", "resume", "return", "cancel_call")) {
            assertTrue(steps.any { it.getString("step") == step }, "Missing dispatcher step $step")
        }
        assertTrue(steps.any { it.getString("step") == "try_send_result" && it.getString("sendResult") == "accepted" })
        assertTrue(steps.any { it.getString("step") == "return" && it.getBoolean("suspended") })
        val gates = steps.filter { it.getString("step") == "visibility_gate" && it.getInt("windowIdentityHash") == hash }
        assertTrue(gates.any { it.getBoolean("showing") } && gates.any { !it.getBoolean("showing") })
        assertTrue(gates.all { it.getBoolean("showingKnown") && it.getLong("layerId") > 0 && it.thread.osThreadId > 0 })
        val scheduled = events.filter { it.eventType.name == "yanamix.SkikoSpan" &&
            it.getString("stage") == "org/jetbrains/skiko/FrameDispatcher.scheduleFrame()V" }.map { it.getLong("receiverId") }.toSet()
        assertTrue(steps.filter { it.getString("step") == "request_consumed" }.all { it.getLong("ownerId") in scheduled })
    }

    private fun recordFixture(mode: String): Path {
        val directory = Path.of("build/unified-capture-fixtures", UUID.randomUUID().toString()).toAbsolutePath()
        Files.createDirectories(directory)
        val agent = buildAgent(directory)
        val classpath = listOf(UnifiedCapture::class.java, UnifiedCaptureFixture::class.java, Unit::class.java,
            Native::class.java, Kernel32::class.java, DesktopAppLogger::class.java, AppLogger::class.java,
            DiagnosticPlayerTrace::class.java, org.jetbrains.skiko.SkiaLayer::class.java,
            kotlinx.coroutines.ThreadContextElement::class.java).map { Path.of(it.protectionDomain.codeSource.location.toURI()).toString() }
            .plus(generateSequence(javaClass.classLoader) { it.parent }.filterIsInstance<java.net.URLClassLoader>()
                .flatMap { it.getURLs().asSequence() }.filter { it.protocol == "file" }.map { Path.of(it.toURI()).toString() }.toList())
            .plus(System.getProperty("java.class.path").split(File.pathSeparator))
            .distinct().joinToString(File.pathSeparator)
        val builder = ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(), "-Xverify:all",
            "--add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED",
            "--add-exports=java.base/jdk.internal.org.objectweb.asm.commons=ALL-UNNAMED",
            "-javaagent:$agent=$directory", "-cp", classpath,
            UnifiedCaptureFixture::class.java.name, directory.toString(), mode)
            .redirectErrorStream(true).redirectOutput(directory.resolve("fixture.log").toFile())
        for (name in listOf("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) builder.environment().remove(name)
        val process = builder.start()
        val code = try { process.waitFor() } finally {
            // Only this explicitly created synthetic fixture, never the formal user app.
            if (process.isAlive) process.destroyForcibly().waitFor()
        }
        Files.writeString(directory.resolve("exit.txt"), code.toString())
        assertEquals(0, code, Files.readString(directory.resolve("fixture.log")))
        return directory
    }

    private fun buildAgent(directory: Path): Path {
        val bin = Path.of(System.getProperty("java.home"), "bin")
        val classes = Files.createDirectory(directory.resolve("agent-classes"))
        val source = Path.of("../../tools/diagnostics/SkikoAgent.java").toAbsolutePath().normalize()
        val compile = ProcessBuilder(bin.resolve("javac.exe").toString(),
            "--add-exports", "java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED",
            "--add-exports", "java.base/jdk.internal.org.objectweb.asm.commons=ALL-UNNAMED",
            "-d", classes.toString(), source.toString()).redirectErrorStream(true)
            .redirectOutput(directory.resolve("agent-compile.log").toFile()).start().waitFor()
        assertEquals(0, compile, Files.readString(directory.resolve("agent-compile.log")))
        val manifest = directory.resolve("MANIFEST.MF")
        Files.writeString(manifest, "Manifest-Version: 1.0\nPremain-Class: yanamix.diagnostics.SkikoAgent\n\n")
        val agent = directory.resolve("agent.jar")
        val pack = ProcessBuilder(bin.resolve("jar.exe").toString(), "--create", "--file", agent.toString(),
            "--manifest", manifest.toString(), "-C", classes.toString(), ".").redirectErrorStream(true)
            .redirectOutput(directory.resolve("agent-jar.log").toFile()).start().waitFor()
        assertEquals(0, pack, Files.readString(directory.resolve("agent-jar.log")))
        return agent
    }
}

package me.paxton.yanamix.diagnostics

import com.sun.jna.Native
import com.sun.jna.platform.win32.Kernel32
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Properties
import java.util.UUID
import jdk.jfr.consumer.RecordingFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StallTraceCaptureTest {
    @Test
    fun profileValuesAreStrictAndGcRemainsTheDefault() {
        assertEquals(GcCaptureProfile.Gc, GcCaptureProfile.parse(null))
        assertEquals(GcCaptureProfile.Gc, GcCaptureProfile.parse(" GC "))
        assertEquals(GcCaptureProfile.Stalls, GcCaptureProfile.parse(" stalls "))
        for (invalid in listOf("", " ", "true", "profile", "gc,stalls")) {
            assertFailsWith<IllegalStateException> { GcCaptureProfile.parse(invalid) }
        }
    }

    @Test
    fun profileWithoutModeFailsBeforeJfrOrDirectoryIo() = withChild("profile-only") { _, output, code ->
        assertEquals(0, code, output)
        assertTrue(output.contains("STALL_PROFILE_WITHOUT_MODE_REJECTED_BEFORE_JFR"))
    }

    @Test
    fun actualMonitorContentionHasStackAndNormalExitCompletesTheProfile() = withChild("stalls") { evidence, output, code ->
        assertEquals(0, code, output)
        assertTrue(output.contains("STALL_FIXTURE_COMPLETE"))
        val receipt = Properties().apply {
            Files.newBufferedReader(evidence.resolve("receipt.properties")).use { load(it) }
        }
        assertEquals("completed", receipt.getProperty("state"))
        assertEquals("stalls", receipt.getProperty("profile"))
        assertEquals("1", receipt.getProperty("stall_profile_version"))
        assertEquals("true", receipt.getProperty("ExplicitGCInvokesConcurrent"))
        for ((key, value) in stallTraceSettings()) assertEquals(value, receipt.getProperty("profile_setting.$key"))
        val events = RecordingFile.readAllEvents(evidence.resolve("capture.jfr"))
        val monitor = events.first { it.eventType.name == "jdk.JavaMonitorEnter" &&
            it.thread?.javaName == "yanamix-stall-contender" }
        assertTrue(monitor.duration >= Duration.ofMillis(10))
        val stack = assertNotNull(monitor.stackTrace)
        assertTrue(stack.frames.any { it.method.name == "contendWithMonitor" })
        val context = events.filter { it.eventType.name == "yanamix.StallContext" }
        assertEquals(setOf("CaptureStarted", "AppLoopStarted", "WindowFocus", "FullscreenRequested", "AppLoopReturned", "CaptureClosing"),
            context.map { it.getString("kind") }.toSet())
        assertTrue(context.all { it.getString("captureId") == receipt.getProperty("capture_id") })
        assertTrue(context.filter { it.getString("kind") in setOf("WindowFocus", "FullscreenRequested") }.all { it.getBoolean("value") })
        val points = events.filter { it.eventType.name == "yanamix.GcClockPoint" }.sortedBy { it.getLong("sequence") }
        assertEquals(2, points.size)
        assertTrue(context.all { it.startTime >= points.first().startTime && it.startTime <= points.last().startTime })
        val allowed = stallTraceSettings().keys.map { it.substringBefore('#') }.toSet() + setOf(
            "jdk.SystemGC", "jdk.GarbageCollection", "jdk.GCPhasePause", "yanamix.GcClockPoint", "yanamix.GcClockBracket",
            "yanamix.StallContext", "jdk.Metadata", "jdk.CheckPoint")
        assertTrue(events.all { it.eventType.name in allowed }, events.map { it.eventType.name }.distinct().toString())
    }

    private fun withChild(mode: String, verify: (Path, String, Int) -> Unit) {
        val directory = Files.createTempDirectory("yanamix-stall-fixture-")
        val evidence = Path.of("build/stall-trace-fixtures", UUID.randomUUID().toString())
        Files.createDirectories(evidence)
        try {
            val classpath = listOf(GcCandidateCapture::class.java, StallTraceFixture::class.java,
                Unit::class.java, Native::class.java, Kernel32::class.java)
                .map { Path.of(it.protectionDomain.codeSource.location.toURI()).toString() }
                .distinct().joinToString(File.pathSeparator)
            val output = directory.resolve("fixture.log")
            val builder = ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
                "-XX:+ExplicitGCInvokesConcurrent", "-cp", classpath, StallTraceFixture::class.java.name, mode, directory.toString())
                .redirectErrorStream(true).redirectOutput(output.toFile())
            for (name in listOf("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) builder.environment().remove(name)
            val code = builder.start().waitFor()
            Files.copy(output, evidence.resolve("fixture.log"))
            val captures = directory.resolve("docs/.private-archives/danmaku-gc-candidate")
            if (Files.isDirectory(captures)) {
                val capture = Files.list(captures).use { it.toList().single() }
                for (name in listOf("receipt.properties", "capture.jfr")) {
                    if (Files.isRegularFile(capture.resolve(name))) Files.copy(capture.resolve(name), evidence.resolve(name))
                }
            }
            Files.writeString(evidence.resolve("exit.txt"), code.toString())
            verify(evidence, Files.readString(output), code)
        } finally {
            check(directory.toRealPath().startsWith(Path.of(System.getProperty("java.io.tmpdir")).toRealPath()))
            check(directory.fileName.toString().startsWith("yanamix-stall-fixture-"))
            directory.toFile().deleteRecursively()
        }
    }
}

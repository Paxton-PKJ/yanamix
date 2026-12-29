package me.paxton.yanamix.diagnostics

import com.sun.jna.Native
import com.sun.jna.platform.win32.Kernel32
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import jdk.jfr.consumer.RecordingFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GcCandidateCaptureTest {
    @Test
    fun defaultOffDoesNotInitializeJfrOrCreateEvidenceDirectories() {
        val directory = Files.createTempDirectory("yanamix-gc-fixture-")
        try {
            val classpath = listOf(GcCandidateCapture::class.java, GcCandidateFixture::class.java,
                Unit::class.java, Native::class.java, Kernel32::class.java)
                .map { Path.of(it.protectionDomain.codeSource.location.toURI()).toString() }
                .distinct().joinToString(File.pathSeparator)
            val output = directory.resolve("off.log")
            val builder = ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
                "-cp", classpath, GcCandidateFixture::class.java.name, "off", directory.toString())
                .redirectErrorStream(true).redirectOutput(output.toFile())
            for (name in listOf("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) builder.environment().remove(name)
            assertEquals(0, builder.start().waitFor(), Files.readString(output))
            assertTrue(Files.readString(output).contains("GC_FIXTURE_OFF_NO_RECORDING_OR_IO"))
        } finally {
            check(directory.toRealPath().startsWith(Path.of(System.getProperty("java.io.tmpdir")).toRealPath()))
            check(directory.fileName.toString().startsWith("yanamix-gc-fixture-"))
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun absentModeIsOffAndExplicitModesAreStrict() {
        assertNull(GcCandidateMode.parse(null))
        assertEquals(GcCandidateMode.Concurrent, GcCandidateMode.parse(" concurrent "))
        assertEquals(GcCandidateMode.Baseline, GcCandidateMode.parse("BASELINE"))
        for (invalid in listOf("", " ", "on", "disabled", "concurrent,baseline")) {
            assertFailsWith<IllegalStateException> { GcCandidateMode.parse(invalid) }
        }
    }

    @Test
    fun effectiveCollectorAndExplicitFlagsMustMatchTheCandidate() {
        val baseline = mapOf("UseG1GC" to "true", "DisableExplicitGC" to "false", "ExplicitGCInvokesConcurrent" to "false")
        requireGcCandidateFlags(GcCandidateMode.Baseline, baseline)
        val concurrent = baseline + ("ExplicitGCInvokesConcurrent" to "true")
        requireGcCandidateFlags(GcCandidateMode.Concurrent, concurrent)
        assertFailsWith<IllegalStateException> { requireGcCandidateFlags(GcCandidateMode.Concurrent, baseline) }
        assertFailsWith<IllegalStateException> { requireGcCandidateFlags(GcCandidateMode.Baseline, concurrent) }
        assertFailsWith<IllegalStateException> { requireGcCandidateFlags(GcCandidateMode.Concurrent, concurrent + ("UseG1GC" to "false")) }
        assertFailsWith<IllegalStateException> { requireGcCandidateFlags(GcCandidateMode.Concurrent, concurrent + ("DisableExplicitGC" to "true")) }
    }

    @Test
    fun realBaselineExplicitCollectionIsFullAndConcurrentCandidateRetainsTheRequest() {
        check(System.getProperty("os.name").startsWith("Windows")) { "Windows QPC fixture required" }
        for (mode in GcCandidateMode.entries) {
            val directory = Files.createTempDirectory("yanamix-gc-fixture-")
            try {
                val classpath = listOf(GcCandidateCapture::class.java, GcCandidateFixture::class.java,
                    Unit::class.java, Native::class.java, Kernel32::class.java)
                    .map { Path.of(it.protectionDomain.codeSource.location.toURI()).toString() }
                    .distinct().joinToString(File.pathSeparator)
                val command = buildList {
                    add(ProcessHandle.current().info().command().orElseThrow())
                    if (mode == GcCandidateMode.Concurrent) add("-XX:+ExplicitGCInvokesConcurrent")
                    addAll(listOf("-cp", classpath, GcCandidateFixture::class.java.name, mode.value, directory.toString()))
                }
                val output = directory.resolve("fixture.log")
                val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile())
                // Synthetic child owns its JVM policy; do not print or inherit unrelated option env values.
                for (name in listOf("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) builder.environment().remove(name)
                val process = builder.start()
                assertEquals(0, process.waitFor(), Files.readString(output))
                assertTrue(Files.readString(output).contains("GC_FIXTURE_COMPLETE"))
                val privateRoot = directory.resolve("docs/.private-archives/danmaku-gc-candidate")
                val captureDir = Files.list(privateRoot).use { it.toList().single() }
                // Preserve failed shutdowns too, before reading/asserting their receipt.
                val evidenceRoot = Path.of("build/gc-candidate-fixtures", mode.value)
                val evidence = evidenceRoot.resolve(captureDir.fileName)
                Files.createDirectories(evidence)
                for (name in listOf("receipt.properties", "capture.jfr")) {
                    if (Files.isRegularFile(captureDir.resolve(name))) Files.copy(captureDir.resolve(name), evidence.resolve(name))
                }
                Files.copy(output, evidence.resolve("fixture.log"))
                Files.writeString(evidenceRoot.resolve("latest.txt"), captureDir.fileName.toString())
                val receipt = Properties().apply {
                    Files.newBufferedReader(captureDir.resolve("receipt.properties")).use { load(it) }
                }
                assertEquals("completed", receipt.getProperty("state"))
                assertEquals(mode.value, receipt.getProperty("mode"))
                assertEquals((mode == GcCandidateMode.Concurrent).toString(), receipt.getProperty("ExplicitGCInvokesConcurrent"))
                val events = RecordingFile.readAllEvents(captureDir.resolve("capture.jfr"))
                val explicit = events.filter { it.eventType.name == "jdk.SystemGC" }
                assertEquals(1, explicit.size)
                assertEquals(mode == GcCandidateMode.Concurrent, explicit.single().getBoolean("invokedConcurrent"))
                assertNotNull(explicit.single().stackTrace)
                val full = events.filter { it.eventType.name == "jdk.GarbageCollection" &&
                    it.getString("name") == "G1Full" && it.getString("cause") == "System.gc()" }
                assertEquals(mode == GcCandidateMode.Baseline, full.isNotEmpty())
                assertTrue(events.any { it.eventType.name == "jdk.GCPhasePause" })
                val points = events.filter { it.eventType.name == "yanamix.GcClockPoint" }.sortedBy { it.getLong("sequence") }
                val brackets = events.filter { it.eventType.name == "yanamix.GcClockBracket" }.associateBy { it.getLong("sequence") }
                assertEquals(2, points.size)
                assertEquals(2, brackets.size)
                var offsetLow = Long.MIN_VALUE
                var offsetHigh = Long.MAX_VALUE
                for (point in points) {
                    val bracket = brackets.getValue(point.getLong("sequence"))
                    assertEquals(receipt.getProperty("capture_id"), point.getString("captureId"))
                    assertEquals(point.getString("captureId"), bracket.getString("captureId"))
                    val before = bracket.getLong("qpcBefore")
                    val after = bracket.getLong("qpcAfter")
                    assertTrue(after >= before && before > 0)
                    val frequency = bracket.getLong("qpcFrequency")
                    // Integer arithmetic: convert to ns before subtracting the UTC offset.
                    val beforeNs = before / frequency * 1_000_000_000 + before % frequency * 1_000_000_000 / frequency
                    val afterNs = after / frequency * 1_000_000_000 + after % frequency * 1_000_000_000 / frequency
                    val utcNs = point.startTime.epochSecond * 1_000_000_000 + point.startTime.nano
                    offsetLow = maxOf(offsetLow, utcNs - afterNs)
                    offsetHigh = minOf(offsetHigh, utcNs - beforeNs)
                }
                assertTrue(offsetLow <= offsetHigh, "Real JFR point/QPC brackets must have a common offset")
                val allowed = setOf("jdk.SystemGC", "jdk.GarbageCollection", "jdk.GCPhasePause",
                    "yanamix.GcClockPoint", "yanamix.GcClockBracket", "jdk.CheckPoint", "jdk.Metadata")
                assertTrue(events.all { it.eventType.name in allowed }, events.map { it.eventType.name }.distinct().toString())
            } finally {
                check(directory.toRealPath().startsWith(Path.of(System.getProperty("java.io.tmpdir")).toRealPath()))
                check(directory.fileName.toString().startsWith("yanamix-gc-fixture-"))
                directory.toFile().deleteRecursively()
            }
        }
    }
}

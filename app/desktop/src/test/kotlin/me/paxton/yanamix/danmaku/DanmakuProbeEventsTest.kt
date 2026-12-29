package me.paxton.yanamix.danmaku

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.UUID
import jdk.jfr.consumer.RecordedEvent
import jdk.jfr.consumer.RecordingFile
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Real window, real DXGI/DWM and real atlas renderer in a separate capture JVM; synthetic data, no formal app. */
class DanmakuProbeEventsTest {
    @Test(timeout = 300_000) // Existing controlled-graphics termination budget, not a capture limit.
    fun lightCaptureRecordsAtlasTextureDisplayOutputAndDwmPulseFields() {
        check(System.getProperty("os.name").startsWith("Windows"))
        val directory = Path.of("build/danmaku-probe-fixtures", UUID.randomUUID().toString()).toAbsolutePath()
        Files.createDirectories(directory)
        val classpath = (generateSequence(javaClass.classLoader) { it.parent }.filterIsInstance<java.net.URLClassLoader>()
            .flatMap { it.urLs.asSequence() }.filter { it.protocol == "file" }.map { Path.of(it.toURI()).toString() }.toList() +
            System.getProperty("java.class.path").split(File.pathSeparator)).distinct().joinToString(File.pathSeparator)
        val builder = ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(), "-cp", classpath,
            DanmakuProbeEventsFixture::class.java.name, directory.toString())
            .redirectErrorStream(true).redirectOutput(directory.resolve("fixture.log").toFile())
        for (name in listOf("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) builder.environment().remove(name)
        val process = builder.start()
        val code = try { process.waitFor() } finally { if (process.isAlive) process.destroyForcibly().waitFor() }
        assertEquals(0, code, Files.readString(directory.resolve("fixture.log")))
        val receipt = Properties().apply { Files.newBufferedReader(directory.resolve("runtime.properties")).use(::load) }
        assertEquals("completed", receipt.getProperty("state"))
        val events = RecordingFile.readAllEvents(directory.resolve("capture.jfr")).groupBy { it.eventType.name }
        fun named(name: String): List<RecordedEvent> = events[name].orEmpty().also { assertTrue(it.isNotEmpty(), "Missing $name") }

        val qpcFrequency = named("yanamix.UnifiedClock").first().getLong("qpcFrequency")
        val pulses = named("yanamix.DanmakuDisplayPulse").filter { !it.getBoolean("failed") }
        assertTrue(pulses.all { it.getLong("wakeQpc") > 0 && it.getInt("dwmHresult") >= 0 })
        for (pulse in pulses) {
            // DWM's own period and refresh ratio describe the same rate; this checks the packed struct offsets.
            val period = pulse.getLong("dwmQpcRefreshPeriod")
            val numerator = pulse.getInt("dwmRateNumerator")
            val denominator = pulse.getInt("dwmRateDenominator")
            assertTrue(period > 0 && numerator > 0 && denominator > 0)
            val expected = qpcFrequency.toDouble() * denominator / numerator
            assertTrue(abs(period - expected) / expected < 0.01, "period=$period expected=$expected")
            assertTrue(pulse.getLong("dwmQpcVBlank") > 0 && pulse.getLong("dwmRefreshCount") > 0)
        }
        // DWM's refresh counter was observed to restart within one run (135 -> 15) on this mixed 120/165Hz desktop;
        // it is recorded as observed and not treated as a per-output monotonic counter.
        // Output statistics may be unavailable for a windowed output; the HRESULT is kept either way.
        val stats = pulses.filter { it.getInt("outputStatsHresult") >= 0 }
        assertTrue(stats.all { it.getLong("outputSyncQpc") > 0 })
        assertTrue(stats.zipWithNext().all { (a, b) -> b.getInt("outputSyncRefreshCount") >= a.getInt("outputSyncRefreshCount") })
        Files.writeString(directory.resolve("output-statistics.txt"), "available=${stats.size}/${pulses.size} hresults=" +
            pulses.map { it.getInt("outputStatsHresult") }.distinct().joinToString { "0x" + it.toUInt().toString(16) })

        val outputs = named("yanamix.DanmakuDisplayOutput")
        val selected = outputs.filter { it.getBoolean("selected") }
        assertEquals(1, selected.map { it.getLong("monitorId") to it.getInt("outputIndex") }.distinct().size)
        assertTrue(selected.all { it.getString("adapterDescription").isNotBlank() && it.getBoolean("attached") })
        assertTrue(outputs.all { it.getString("adapterDescription").isNotBlank() })

        val builds = named("yanamix.DanmakuAtlasBuild")
        assertTrue(builds.all { it.getLong("endNano") >= it.getLong("startNano") && it.getLong("startNano") >= it.getLong("queuedNano") &&
            it.getLong("queuedNano") > 0 && it.getInt("pages") > 0 && it.getLong("logicalBytes") > 0 })
        val firstDraws = named("yanamix.DanmakuAtlasFirstDraw")
        assertTrue(firstDraws.all { it.getLong("endNano") >= it.getLong("startNano") && it.getInt("pages") > 0 })
        assertEquals(1, firstDraws.count { it.getBoolean("firstOfKind") && !it.getBoolean("colored") }, "One process-first mask draw")
        val frames = named("yanamix.DanmakuAtlasFrame")
        assertTrue(frames.all { it.getLong("endNano") >= it.getLong("beginNano") && it.getLong("matrixNanos") >= 0 })
        assertEquals(firstDraws.size, frames.sumOf { it.getInt("firstDraws") })
        assertTrue(frames.any { it.getInt("hotPasses") > 0 && it.getInt("resident") > 0 && it.getLong("residentBytes") > 0 })
        assertTrue(frames.sumOf { it.getInt("captures") } >= builds.size)
        val renderer = named("yanamix.DanmakuAtlasRenderer").map { it.getString("phase") }
        assertEquals("open", renderer.first())
        assertTrue("close" in renderer)
        assertTrue(events.values.flatten().all { it.stackTrace == null })
    }
}

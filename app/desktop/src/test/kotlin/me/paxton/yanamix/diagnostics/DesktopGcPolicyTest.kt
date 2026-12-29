package me.paxton.yanamix.diagnostics

import com.sun.management.HotSpotDiagnosticMXBean
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.UUID
import jdk.jfr.Recording
import jdk.jfr.consumer.RecordingFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs in the actual Gradle test JVM with the same option list as the desktop launcher. */
class DesktopGcPolicyTest {
    @Test
    fun explicitRequestRunsConcurrentG1AndStillCollects() {
        org.junit.Assume.assumeTrue("Windows launch policy", System.getProperty("os.name").startsWith("Windows"))
        val bean = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java)
        val flags = listOf("UseG1GC", "DisableExplicitGC", "ExplicitGCInvokesConcurrent")
            .associateWith { bean.getVMOption(it).value }
        val directory = Path.of("build/gc-policy-tests", UUID.randomUUID().toString())
        Files.createDirectories(directory)
        val recordingPath = directory.resolve("capture.jfr")
        val requestingThread = Thread.currentThread().id
        Recording().use { recording ->
            for (name in listOf("jdk.SystemGC", "jdk.GarbageCollection", "jdk.GCPhasePause")) {
                recording.enable(name).withThreshold(Duration.ZERO)
            }
            recording.start()
            System.gc()
            recording.stop()
            recording.dump(recordingPath)
        }
        val events = RecordingFile.readAllEvents(recordingPath)
        // Other app tests may have left FrameWatcher's periodic coroutine active in this JVM.
        val explicit = events.filter { it.eventType.name == "jdk.SystemGC" && it.thread?.javaThreadId == requestingThread }
        val collections = events.filter { it.eventType.name == "jdk.GarbageCollection" }
        println("GC_POLICY_FLAGS=$flags EXPLICIT=${explicit.size} COLLECTIONS=" +
            collections.map { it.getString("name") + ":" + it.getString("cause") })
        assertEquals("true", flags["UseG1GC"], "This Windows policy is validated on the existing G1 collector")
        assertEquals("false", flags["DisableExplicitGC"], "Explicit requests must remain enabled")
        assertEquals(1, explicit.size, "The real request must be recorded")
        assertTrue(explicit.single().getBoolean("invokedConcurrent"), "Launcher policy must avoid stop-the-world explicit Full GC")
        assertEquals("true", flags["ExplicitGCInvokesConcurrent"])
        assertTrue(collections.any { it.getString("cause") == "System.gc()" })
        assertTrue(collections.none { it.getString("cause") == "System.gc()" && it.getString("name") == "G1Full" },
            "Explicit requests must not use stop-the-world Full GC")
        assertTrue(events.any { it.eventType.name == "jdk.GCPhasePause" }, "Concurrent collection still has actual pauses")
    }
}

package me.paxton.yanamix.appshell.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.ArrayDeque
import java.nio.file.Files
import java.nio.file.Path

/**
 * 纯 JVM 探针容器测试：不组合 Compose、不开窗口、不触发静态 AWT、不写真实 profile。
 * 覆盖并发入队完整性、快照/导出一致且恰一次、不覆盖历史文件、配置错误显式。
 */
class LibraryStartupProbeTest {
    @Test
    fun concurrentRecordingKeepsEveryEvent() = runBlocking {
        val probe = DesktopLibraryStartupProbe(
            outputDir = Path.of("unused-in-this-test"),
            enabledPropertyValue = "true",
            outputDirPropertyValue = "unused-in-this-test",
            clock = { 123L },
        )
        val workers = 8
        val perWorker = 250

        coroutineScope {
            repeat(workers) { worker ->
                launch(Dispatchers.Default) {
                    repeat(perWorker) { index ->
                        probe.recordSpan("worker-$worker/$index", 1L, 2L)
                        probe.recordFrame(frameTimeNanos = index.toLong())
                    }
                }
            }
        }

        val snapshot = probe.snapshot()
        assertEquals(workers * perWorker, snapshot.spanCount)
        assertEquals(workers * perWorker, snapshot.frameCount)
        assertEquals(workers * perWorker * 2, snapshot.events.size)
        assertEquals(123L, probe.originNanos)
        assertEquals(workers * perWorker, snapshot.frames().size)
        assertEquals(workers * perWorker, snapshot.spans().size)
    }

    @Test
    fun exportMatchesSnapshotAndHappensExactlyOnce() {
        val outputDir = Files.createTempDirectory("library-startup-probe-export")
        try {
            val probe = DesktopLibraryStartupProbe(
                outputDir = outputDir,
                enabledPropertyValue = "true",
                outputDirPropertyValue = outputDir.toString(),
                clock = { 10L },
            )
            probe.marker("process-entry")
            probe.recordSpan("phase/a", 10L, 20L)
            probe.recordFrame(frameTimeNanos = 15L)

            val snapshot = probe.snapshot()
            assertEquals(3, snapshot.events.size)

            val exported = probe.exportOnce()
            assertTrue(Files.exists(exported))
            val text = Files.readString(exported)
            assertTrue(text.contains("\"eventCount\": 3"), text)
            assertTrue(text.contains("\"spanCount\": 2"), text)
            assertTrue(text.contains("\"frameCount\": 1"), text)
            assertTrue(text.contains("\"phase\": \"process-entry\""), text)
            assertTrue(text.contains("\"phase\": \"phase/a\""), text)

            assertFailsWith<IllegalStateException> { probe.exportOnce() }
            assertEquals(1, filesIn(outputDir).size, "第二次导出不得新增或覆盖文件")
        } finally {
            outputDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun separateProbesDoNotOverwriteOldEvidence() {
        val outputDir = Files.createTempDirectory("library-startup-probe-unique")
        try {
            fun newProbe() = DesktopLibraryStartupProbe(
                outputDir = outputDir,
                enabledPropertyValue = "true",
                outputDirPropertyValue = outputDir.toString(),
                clock = { 1L },
            )
            val first = newProbe().exportOnce()
            val second = newProbe().exportOnce()

            assertTrue(Files.exists(first))
            assertTrue(Files.exists(second))
            assertTrue(first != second, "每次导出必须使用唯一文件名")
            assertEquals(2, filesIn(outputDir).size)
        } finally {
            outputDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun exportIncludesActualPropertiesAndKnownGaps() {
        val outputDir = Files.createTempDirectory("library-startup-probe-metadata")
        try {
            val probe = DesktopLibraryStartupProbe(
                outputDir = outputDir,
                enabledPropertyValue = "true",
                outputDirPropertyValue = outputDir.toString(),
                clock = { 7L },
            )
            probe.marker("process-entry")
            val text = Files.readString(probe.exportOnce())

            assertTrue(text.contains(LibraryStartupProbeSchemaVersion))
            assertTrue(text.contains("\"originNanos\": 7"))
            assertTrue(text.contains(LibraryStartupProbeProperties.Enabled))
            assertTrue(text.contains(LibraryStartupProbeProperties.OutputDir))
            assertTrue(text.contains("db-open"))
            assertTrue(text.contains("real image decode / GPU upload"))
            assertTrue(text.contains("theme seed commit"))
            assertTrue(text.contains("input consumption acknowledgement"))
            assertTrue(text.contains("not GPU present"))
        } finally {
            outputDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun enabledWithoutOutputDirectoryFailsExplicitly() {
        val requested = mutableListOf<String>()
        val failure = assertFailsWith<LibraryStartupProbeConfigurationException> {
            resolveDesktopLibraryStartupProbe(
                readProperty = { name ->
                    requested += name
                    if (name == LibraryStartupProbeProperties.Enabled) "true" else null
                },
                clock = { 1L },
            )
        }

        assertTrue(failure.message.orEmpty().contains(LibraryStartupProbeProperties.OutputDir))
        assertEquals(
            listOf(LibraryStartupProbeProperties.Enabled, LibraryStartupProbeProperties.OutputDir),
            requested,
        )
    }

    @Test
    fun disabledPathDoesNotReadOutputProperty() {
        val requested = mutableListOf<String>()
        val probe = resolveDesktopLibraryStartupProbe(
            readProperty = { name ->
                requested += name
                when (name) {
                    LibraryStartupProbeProperties.Enabled -> "false"
                    LibraryStartupProbeProperties.OutputDir -> error("disabled path must not read outputDir")
                    else -> null
                }
            },
            clock = { error("disabled path must not read monotonic clock") },
            wallClockMillis = { error("disabled path must not read wall clock") },
        )

        assertNull(probe)
        assertEquals(listOf(LibraryStartupProbeProperties.Enabled), requested)
    }

    @Test
    fun exportIncludesStartAndEndClockCorrelation() {
        val outputDir = Files.createTempDirectory("library-startup-probe-clock-correlation")
        try {
            val nanos = ArrayDeque(listOf(100L, 140L, 500L, 550L))
            val wallTimes = ArrayDeque(listOf(1_700_000_000_000L, 1_700_000_001_000L))
            val calls = mutableListOf<Pair<String, Long>>()
            val probe = DesktopLibraryStartupProbe(
                outputDir = outputDir,
                enabledPropertyValue = "true",
                outputDirPropertyValue = outputDir.toString(),
                clock = {
                    check(nanos.isNotEmpty()) { "unexpected monotonic clock read" }
                    nanos.removeFirst().also { calls += "nano" to it }
                },
                wallClockMillis = {
                    check(wallTimes.isNotEmpty()) { "unexpected wall clock read" }
                    wallTimes.removeFirst().also { calls += "wall" to it }
                },
            )
            assertEquals(100L, probe.originNanos)

            val text = Files.readString(probe.exportOnce())

            assertTrue(
                text.contains(
                    "\"clockCorrelation\": {\"start\": " +
                        "{\"probeNanosBefore\": 100, \"wallTimeEpochMillis\": 1700000000000, " +
                        "\"probeNanosAfter\": 140}, \"end\": " +
                        "{\"probeNanosBefore\": 500, \"wallTimeEpochMillis\": 1700000001000, " +
                        "\"probeNanosAfter\": 550}}",
                ),
                text,
            )
            assertEquals(
                listOf(
                    "nano" to 100L,
                    "wall" to 1_700_000_000_000L,
                    "nano" to 140L,
                    "nano" to 500L,
                    "wall" to 1_700_000_001_000L,
                    "nano" to 550L,
                ),
                calls,
            )
            assertTrue(nanos.isEmpty(), "all monotonic clock values must be consumed")
            assertTrue(wallTimes.isEmpty(), "all wall clock values must be consumed")
        } finally {
            outputDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun unsetSwitchIsDisabledEvenWhenOutputPropertyExists() {
        val requested = mutableListOf<String>()
        val probe = resolveDesktopLibraryStartupProbe(
            readProperty = { name ->
                requested += name
                if (name == LibraryStartupProbeProperties.OutputDir) {
                    error("unset switch must not read outputDir")
                } else {
                    null
                }
            },
            clock = { 1L },
        )

        assertNull(probe)
        assertEquals(listOf(LibraryStartupProbeProperties.Enabled), requested)
    }

    @Test
    fun enabledResolutionCarriesActualPropertyValues() {
        val outputDir = Files.createTempDirectory("library-startup-probe-config")
        try {
            val probe = resolveDesktopLibraryStartupProbe(
                readProperty = { name ->
                    when (name) {
                        LibraryStartupProbeProperties.Enabled -> "TRUE"
                        LibraryStartupProbeProperties.OutputDir -> outputDir.toString()
                        else -> null
                    }
                },
                clock = { 5L },
            )
            assertNotNull(probe)
            assertEquals(outputDir, probe.outputDir)
            assertEquals(5L, probe.originNanos)
        } finally {
            outputDir.toFile().deleteRecursively()
        }
    }

    private fun filesIn(directory: Path): List<Path> =
        directory.toFile().listFiles()?.map { it.toPath() }.orEmpty()
}

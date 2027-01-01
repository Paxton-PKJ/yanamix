package me.paxton.yanamix.platform.api.logging

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.system.formatLogFileTimestamp

class FileCrashReporterTest {

    @Test
    fun recordCreatesTimestampedCrashFileWithDiagnosticsAndCauseChain() {
        val dir = createTempDirectory("crash-reporter-basic-").toFile()
        try {
            val fixedTimestamp = 1_760_000_000_000L
            val expectedStamp = formatLogFileTimestamp(fixedTimestamp)
            val reporter = FileCrashReporter(
                logsDirectory = dir,
                platformId = "desktop",
                clock = { fixedTimestamp },
                threadNameProvider = { "worker-main" },
            )
            val rootCause = IllegalArgumentException("bad argument value")
            val failure = IllegalStateException("top level failure", rootCause)

            reporter.record(
                error = failure,
                context = mapOf(
                    "source" to "uncaught_exception",
                    "screen" to "Player",
                ),
            )

            val expectedFile = File(dir, "crash-$expectedStamp.txt")
            assertTrue(expectedFile.isFile, "Expected crash report file ${expectedFile.name} to exist")
            val content = expectedFile.readText(Charsets.UTF_8)
            assertTrue("timestamp: $expectedStamp ($fixedTimestamp)" in content)
            assertTrue("platform: desktop" in content)
            assertTrue("thread: worker-main" in content)
            assertTrue("screen=Player" in content)
            assertTrue("source=uncaught_exception" in content)
            assertTrue("exception: java.lang.IllegalStateException" in content)
            assertTrue("message: top level failure" in content)
            assertTrue("cause_chain:" in content)
            assertTrue("#1 java.lang.IllegalArgumentException: bad argument value" in content)
            assertTrue("stack_trace:" in content)
            assertTrue("FileCrashReporterTest" in content)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recordAppendsCollisionSuffixesWithinSameSecond() {
        val dir = createTempDirectory("crash-reporter-collision-").toFile()
        try {
            val fixedTimestamp = 1_760_000_001_000L
            val expectedStamp = formatLogFileTimestamp(fixedTimestamp)
            val reporter = FileCrashReporter(
                logsDirectory = dir,
                platformId = "android",
                clock = { fixedTimestamp },
            )

            reporter.record(IllegalStateException("first"))
            reporter.record(IllegalStateException("second"))
            reporter.record(IllegalStateException("third"))

            val file0 = File(dir, "crash-$expectedStamp.txt")
            val file1 = File(dir, "crash-$expectedStamp-1.txt")
            val file2 = File(dir, "crash-$expectedStamp-2.txt")
            assertTrue(file0.isFile)
            assertTrue(file1.isFile)
            assertTrue(file2.isFile)
            assertTrue("first" in file0.readText(Charsets.UTF_8))
            assertTrue("second" in file1.readText(Charsets.UTF_8))
            assertTrue("third" in file2.readText(Charsets.UTF_8))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recordBoundsOversizedStackTrace() {
        val dir = createTempDirectory("crash-reporter-bounded-").toFile()
        try {
            val fixedTimestamp = 1_760_000_002_000L
            val expectedStamp = formatLogFileTimestamp(fixedTimestamp)
            val maxLines = 8
            val maxChars = 400
            val reporter = FileCrashReporter(
                logsDirectory = dir,
                platformId = "desktop",
                clock = { fixedTimestamp },
                maxStackTraceLines = maxLines,
                maxStackTraceChars = maxChars,
            )
            val deepFailure = IllegalStateException("oversized-" + "x".repeat(200)).apply {
                stackTrace = Array(200) { idx ->
                    StackTraceElement("com.example.DeepClass", "frame$idx", "DeepClass.kt", idx + 1)
                }
            }

            reporter.record(deepFailure)

            val content = File(dir, "crash-$expectedStamp.txt").readText(Charsets.UTF_8)
            val traceSection = content.substringAfter("stack_trace:\n").trimEnd('\n')
            assertTrue(
                traceSection.length <= maxChars,
                "Expected stack trace length <= $maxChars, got ${traceSection.length}",
            )
            assertTrue(
                traceSection.lines().size <= maxLines,
                "Expected stack trace lines <= $maxLines, got ${traceSection.lines().size}",
            )
            assertTrue("truncated" in traceSection, "Expected truncation marker in stack trace")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recordSurvivesUnwritableDirectoryWithoutThrowing() {
        val dir = createTempDirectory("crash-reporter-readonly-").toFile()
        val blockingFile = File(dir, "not-a-directory")
        blockingFile.writeText("occupied")
        val failures = CopyOnWriteArrayList<Pair<String, Throwable>>()
        try {
            val reporter = FileCrashReporter(
                logsDirectory = blockingFile,
                platformId = "desktop",
                onFailure = { message, error -> failures += message to error },
            )

            reporter.record(IllegalStateException("cannot write here"))

            assertEquals(1, failures.size, "Expected write failure to be reported via onFailure")
            assertFalse(blockingFile.isDirectory)

            val readOnlyDir = File(dir, "readonly").apply { mkdirs() }
            if (readOnlyDir.setWritable(false) && !readOnlyDir.canWrite()) {
                try {
                    val readOnlyFailures = CopyOnWriteArrayList<Pair<String, Throwable>>()
                    val readOnlyReporter = FileCrashReporter(
                        logsDirectory = readOnlyDir,
                        platformId = "desktop",
                        onFailure = { message, error -> readOnlyFailures += message to error },
                    )
                    readOnlyReporter.record(IllegalStateException("read-only dir"))
                    assertEquals(1, readOnlyFailures.size)
                } finally {
                    readOnlyDir.setWritable(true)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}

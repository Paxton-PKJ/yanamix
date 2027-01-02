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

    @Test
    fun recordRedactsCredentialsAcrossContextMessageCauseAndStackTrace() {
        val dir = createTempDirectory("crash-reporter-redact-").toFile()
        try {
            val fixedTimestamp = 1_760_000_003_000L
            val expectedStamp = formatLogFileTimestamp(fixedTimestamp)
            val reporter = FileCrashReporter(
                logsDirectory = dir,
                platformId = "desktop",
                clock = { fixedTimestamp },
                threadNameProvider = { "worker-https://host/play?token=sampleThreadTok" },
            )

            val suppressed = RuntimeException("Cookie: session=sampleCookie; X-Emby-Token: sampleSuppressed")
            val cause = java.io.IOException("Upstream rejected Authorization: Bearer sampleB")
            val failure = IllegalStateException(
                "Playback failed for https://demoUser:sampleUserPass@host/play?api_key=sampleA&item=42",
                cause,
            ).apply {
                addSuppressed(suppressed)
                stackTrace = arrayOf(
                    StackTraceElement("me.paxton.yanamix.player.PlaybackEngine", "openStream", "PlaybackEngine.kt", 128),
                    StackTraceElement("me.paxton.yanamix.player.PlaybackController", "start", "PlaybackController.kt", 64),
                )
            }

            reporter.record(
                error = failure,
                context = mapOf(
                    "screen" to "Player",
                    "api_key" to "sampleCtxKey",
                    "Authorization" to "Bearer sampleCtxAuth",
                    "request_url" to "https://host/play?api_key=sampleCtxUrl&item=42",
                ),
            )

            val crashFile = File(dir, "crash-$expectedStamp.txt")
            assertTrue(crashFile.isFile, "Expected crash file ${crashFile.name} to exist")
            val content = crashFile.readText(Charsets.UTF_8)

            val syntheticSecrets = listOf(
                "sampleA",
                "sampleB",
                "sampleCookie",
                "sampleSuppressed",
                "sampleUserPass",
                "sampleCtxKey",
                "sampleCtxAuth",
                "sampleCtxUrl",
                "sampleThreadTok",
            )
            for (secret in syntheticSecrets) {
                assertFalse(secret in content, "Synthetic secret '$secret' must not appear in crash report:\n$content")
            }

            // Verify redaction markers and preserved non-sensitive diagnostics.
            assertTrue("screen=Player" in content)
            assertTrue("api_key=${LogRedactor.REDACTED}" in content)
            assertTrue("Authorization=${LogRedactor.REDACTED}" in content)
            assertTrue("request_url=https://host/play?api_key=${LogRedactor.REDACTED}" in content)
            assertTrue("&item=42" in content)
            assertTrue("exception: java.lang.IllegalStateException" in content)
            assertTrue("message: Playback failed for https://${LogRedactor.REDACTED}@host/play?api_key=${LogRedactor.REDACTED}" in content)
            assertTrue("#1 java.io.IOException: Upstream rejected Authorization: ${LogRedactor.REDACTED}" in content)
            assertTrue("at me.paxton.yanamix.player.PlaybackEngine.openStream(PlaybackEngine.kt:128)" in content)
            assertTrue("at me.paxton.yanamix.player.PlaybackController.start(PlaybackController.kt:64)" in content)
            assertTrue("Caused by: java.io.IOException: Upstream rejected Authorization: ${LogRedactor.REDACTED}" in content)
            assertTrue("Suppressed: java.lang.RuntimeException: Cookie: ${LogRedactor.REDACTED}" in content)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recordPrunesOldestCrashReportsByFileCountWithoutTouchingAppOrMpvLogs() {
        val dir = createTempDirectory("crash-reporter-file-cap-").toFile()
        try {
            val appLog = File(dir, "app-log-20270101-100000.txt").apply { writeText("app-log") }
            val mpvLog = File(dir, "mpv-log-20270101-100000.txt").apply { writeText("mpv-log") }

            var now = 1_760_000_010_000L
            val reporter = FileCrashReporter(
                logsDirectory = dir,
                platformId = "desktop",
                clock = { now },
                maxRetentionFiles = 3,
                maxRetentionBytes = 10L * 1024L * 1024L,
            )

            repeat(5) { index ->
                now += 1_000L
                reporter.record(IllegalStateException("crash-$index"))
                // Ensure distinct mtimes even on coarse filesystems.
                dir.listFiles()
                    ?.filter { it.name.startsWith("crash-") }
                    ?.maxByOrNull { it.name }
                    ?.setLastModified(now)
            }

            val remainingCrashes = dir.listFiles()
                ?.filter { it.name.startsWith("crash-") && it.name.endsWith(".txt") }
                ?.sortedBy { it.name }
                .orEmpty()
            assertEquals(3, remainingCrashes.size, "Expected crash files capped at 3, got ${remainingCrashes.map { it.name }}")
            val contents = remainingCrashes.map { it.readText(Charsets.UTF_8) }
            assertFalse(contents.any { "crash-0" in it }, "Oldest crash-0 should be pruned")
            assertFalse(contents.any { "crash-1" in it }, "Second oldest crash-1 should be pruned")
            assertTrue(contents.any { "crash-2" in it })
            assertTrue(contents.any { "crash-3" in it })
            assertTrue(contents.any { "crash-4" in it })
            assertTrue(appLog.isFile, "app-log-*.txt must remain untouched")
            assertTrue(mpvLog.isFile, "mpv-log-*.txt must remain untouched")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recordPrunesOldestCrashReportsByTotalByteCapWhileKeepingNewestReport() {
        val dir = createTempDirectory("crash-reporter-byte-cap-").toFile()
        try {
            val appLog = File(dir, "app-log-20270101-100000.txt").apply { writeText("app-log-data") }
            val mpvLog = File(dir, "mpv-log-20270101-100000.txt").apply { writeText("mpv-log-data") }

            var now = 1_760_000_020_000L
            // Measure size of a single report first so we can set a tight 2-file byte budget.
            val probeReporter = FileCrashReporter(
                logsDirectory = dir,
                platformId = "desktop",
                clock = { now },
                maxRetentionFiles = 10,
                maxRetentionBytes = 10L * 1024L * 1024L,
            )
            probeReporter.record(IllegalStateException("crash-0"))
            val firstFile = dir.listFiles()!!.single { it.name.startsWith("crash-") }
            firstFile.setLastModified(now)
            val singleReportBytes = firstFile.length()

            val byteBudget = singleReportBytes * 2 + 16L
            val cappedReporter = FileCrashReporter(
                logsDirectory = dir,
                platformId = "desktop",
                clock = { now },
                maxRetentionFiles = 10,
                maxRetentionBytes = byteBudget,
            )

            for (index in 1..4) {
                now += 1_000L
                cappedReporter.record(IllegalStateException("crash-$index"))
                dir.listFiles()
                    ?.filter { it.name.startsWith("crash-") }
                    ?.maxByOrNull { it.name }
                    ?.setLastModified(now)
            }

            val remainingCrashes = dir.listFiles()
                ?.filter { it.name.startsWith("crash-") && it.name.endsWith(".txt") }
                .orEmpty()
            val totalCrashBytes = remainingCrashes.sumOf { it.length() }
            assertTrue(
                totalCrashBytes <= byteBudget,
                "Expected total crash bytes ($totalCrashBytes) <= budget ($byteBudget)",
            )
            assertTrue(remainingCrashes.any { "crash-4" in it.readText(Charsets.UTF_8) }, "Newest crash must be kept")
            assertTrue(appLog.isFile, "app-log-*.txt must remain untouched")
            assertTrue(mpvLog.isFile, "mpv-log-*.txt must remain untouched")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun stackTraceFormatterRedactsHomePathsAndAllAuthSchemesEvenWhenAlreadyRedactedIsTrue() {
        val cause = java.io.IOException(
            "Failed reading C:\\Users\\Alice\\cache and /home/bob/data with Basic basicSecret123 Digest digestSecret456",
        ).apply {
            stackTrace = arrayOf(
                StackTraceElement("me.paxton.yanamix.player.PlaybackEngine", "readCache", "PlaybackEngine.kt", 42),
            )
        }
        val error = IllegalStateException(
            "Playback failed at /Users/carol/Movies/ep1.mkv Bearer bearerSecret789 X-MediaBrowser-Token: mbSecret000",
            cause,
        ).apply {
            stackTrace = arrayOf(
                StackTraceElement("me.paxton.yanamix.player.PlaybackEngine", "openStream", "PlaybackEngine.kt", 128),
            )
        }

        for (alreadyRedacted in listOf(false, true)) {
            val formatted = StackTraceFormatter.formatBounded(
                throwable = error,
                alreadyRedacted = alreadyRedacted,
            )
            for (secret in listOf("Alice", "bob", "carol", "basicSecret123", "digestSecret456", "bearerSecret789", "mbSecret000")) {
                assertFalse(
                    secret in formatted,
                    "Expected '$secret' to be redacted (alreadyRedacted=$alreadyRedacted):\n$formatted",
                )
            }
            assertTrue("C:\\Users\\${LogRedactor.REDACTED}\\cache" in formatted)
            assertTrue("/home/${LogRedactor.REDACTED}/data" in formatted)
            assertTrue("/Users/${LogRedactor.REDACTED}/Movies/ep1.mkv" in formatted)
            assertTrue("Basic ${LogRedactor.REDACTED}" in formatted)
            assertTrue("Digest ${LogRedactor.REDACTED}" in formatted)
            assertTrue("Bearer ${LogRedactor.REDACTED}" in formatted)
            assertTrue("X-MediaBrowser-Token: ${LogRedactor.REDACTED}" in formatted)
        }
    }
}

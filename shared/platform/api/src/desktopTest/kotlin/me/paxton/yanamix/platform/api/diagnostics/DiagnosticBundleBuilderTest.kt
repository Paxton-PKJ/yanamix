package me.paxton.yanamix.platform.api.diagnostics

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogEntryLineCodec
import me.paxton.yanamix.platform.api.logging.LogLevel

class DiagnosticBundleBuilderTest {
    @Test
    fun buildsValidRedactedZipWithManifestAppLogsAndMpvLogs() = runTest {
        val tempRoot = Files.createTempDirectory("yanamix-diag-bundle-test").toFile()
        try {
            val logsDir = File(tempRoot, "logs").apply { mkdirs() }
            val appLog = File(logsDir, "app-log-20270101-100000.txt")
            val entry = LogEntry(
                timestamp = 1_700_000_000_000L,
                level = LogLevel.Error,
                tag = "Http",
                message = "Request https://user:pass123@media.local/video?api_key=SECRET_API_KEY from C:\\Users\\Alice\\cache",
                throwableMessage = "IOException: upstream failure at /home/bob/data",
                context = LogContext(
                    operation = "Open /Users/carol/Movies/ep1.mkv",
                    extras = mapOf(
                        "X-Emby-Token" to "SECRET_EMBY_TOKEN",
                        "X-MediaBrowser-Token" to "SECRET_MB_TOKEN",
                    ),
                ),
                stackTrace = buildString {
                    appendLine("java.io.IOException: GET https://media.local/stream?api_key=STACK_SYNTH_KEY&token=STACK_SYNTH_TOKEN")
                    appendLine("\tat me.paxton.yanamix.datasource.EmbyClient.open(EmbyClient.kt:120)")
                    append("\tat me.paxton.yanamix.player.PlaybackSession.prepare(PlaybackSession.kt:64)")
                },
            )
            appLog.writeText(LogEntryLineCodec.encode(entry) + "\n", StandardCharsets.UTF_8)

            val mpvLog = File(logsDir, "mpv-log-20270101-100500.txt")
            mpvLog.writeText(
                buildString {
                    appendLine("10:05:00.000 [INFO] ffmpeg: Opening https://media.local/stream?token=MPV_SECRET_TOKEN at /Users/dave/video.mkv")
                    appendLine("10:05:01.000 [INFO] ffmpeg: Opening rtsp://host/stream?auth=sampleA&ticket=sampleB")
                },
                StandardCharsets.UTF_8,
            )

            // Non-log files must be ignored by inspectLogsDirectory and buildZip.
            File(logsDir, "unrelated.bin").writeBytes(byteArrayOf(1, 2, 3, 4))

            val stats = DiagnosticBundleBuilder.inspectLogsDirectory(FileRef(logsDir.absolutePath))
            assertEquals(2, stats.fileCount)
            assertEquals(appLog.length() + mpvLog.length(), stats.totalBytes)

            val outputZip = File(tempRoot, "out/yanamix-diagnostics.zip")
            val artifact = DiagnosticBundleBuilder.buildZip(
                request = DiagnosticBundleRequest(
                    logsDirectory = FileRef(logsDir.absolutePath),
                    manifestInfo = DiagnosticManifestInfo(
                        platformType = "Desktop",
                        appVersion = "1.2.3-test",
                        networkState = "Online / WIFI",
                        playerBackend = "MediaMP",
                        activeLogLevel = "Verbose",
                        diagnosticVerboseOverride = true,
                    ),
                ),
                outputZipFile = outputZip,
            )

            assertTrue(artifact.zipFile.isFile)
            assertTrue(artifact.zipFile.length() > 0L)

            ZipFile(artifact.zipFile).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toSet()
                assertTrue("manifest.txt" in names)
                assertTrue("logs/app-log-20270101-100000.txt" in names)
                assertTrue("logs/mpv-log-20270101-100500.txt" in names)
                assertFalse("unrelated.bin" in names)

                val manifestContent = zip.getInputStream(zip.getEntry("manifest.txt"))
                    .bufferedReader(StandardCharsets.UTF_8)
                    .readText()
                assertTrue(manifestContent.contains("platform: Desktop"))
                assertTrue(manifestContent.contains("appVersion: 1.2.3-test"))
                assertTrue(manifestContent.contains("activeLogLevel: Verbose"))
                assertTrue(manifestContent.contains("diagnosticVerboseOverride: true"))

                val zippedAppLog = zip.getInputStream(zip.getEntry("logs/app-log-20270101-100000.txt"))
                    .bufferedReader(StandardCharsets.UTF_8)
                    .readText()
                assertFalse(zippedAppLog.contains("SECRET_API_KEY"))
                assertFalse(zippedAppLog.contains("SECRET_EMBY_TOKEN"))
                assertFalse(zippedAppLog.contains("SECRET_MB_TOKEN"))
                assertFalse(zippedAppLog.contains("user:pass123"))
                assertFalse(zippedAppLog.contains("Alice"))
                assertFalse(zippedAppLog.contains("bob"))
                assertFalse(zippedAppLog.contains("carol"))
                assertFalse(zippedAppLog.contains("STACK_SYNTH_KEY"))
                assertFalse(zippedAppLog.contains("STACK_SYNTH_TOKEN"))

                val decodedAppEntry = requireNotNull(LogEntryLineCodec.decode(zippedAppLog.trim()))
                assertTrue(decodedAppEntry.message.contains("C:\\Users\\${LogRedactor.REDACTED}\\cache"))
                assertTrue(decodedAppEntry.throwableMessage.orEmpty().contains("/home/${LogRedactor.REDACTED}/data"))
                assertTrue(decodedAppEntry.context?.operation.orEmpty().contains("/Users/${LogRedactor.REDACTED}/Movies/ep1.mkv"))
                val zippedStackTrace = requireNotNull(decodedAppEntry.stackTrace)
                assertFalse(zippedStackTrace.contains("STACK_SYNTH_KEY"))
                assertFalse(zippedStackTrace.contains("STACK_SYNTH_TOKEN"))
                assertTrue(
                    zippedStackTrace.contains(
                        "https://media.local/stream?api_key=${LogRedactor.REDACTED}&token=${LogRedactor.REDACTED}",
                    ),
                )
                assertTrue(zippedStackTrace.contains("at me.paxton.yanamix.datasource.EmbyClient.open(EmbyClient.kt:120)"))
                assertTrue(zippedStackTrace.contains("at me.paxton.yanamix.player.PlaybackSession.prepare(PlaybackSession.kt:64)"))

                val zippedMpvLog = zip.getInputStream(zip.getEntry("logs/mpv-log-20270101-100500.txt"))
                    .bufferedReader(StandardCharsets.UTF_8)
                    .readText()
                assertFalse(zippedMpvLog.contains("MPV_SECRET_TOKEN"))
                assertFalse(zippedMpvLog.contains("dave"))
                assertFalse(zippedMpvLog.contains("sampleA"))
                assertFalse(zippedMpvLog.contains("sampleB"))
                assertTrue(zippedMpvLog.contains("/Users/${LogRedactor.REDACTED}/video.mkv"))
                assertTrue(
                    zippedMpvLog.contains("rtsp://host/stream?auth=${LogRedactor.REDACTED}&ticket=${LogRedactor.REDACTED}"),
                )
                assertFalse(zippedMpvLog.contains("${LogRedactor.REDACTED}${LogRedactor.REDACTED}"))
                assertTrue(zippedMpvLog.contains(LogRedactor.REDACTED))
            }

            assertNotNull(artifact.summaryText)
            assertTrue(artifact.summaryText.contains("Platform: Desktop"))
            assertTrue(artifact.summaryText.contains("Crashes: 0 (0 bytes)"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun inspectsPackagesRedactsAndClearsCrashReportsSeparatelyFromLogs() = runTest {
        val tempRoot = Files.createTempDirectory("yanamix-diag-crashes-test").toFile()
        try {
            val logsDir = File(tempRoot, "logs").apply { mkdirs() }
            val appLog = File(logsDir, "app-log-20270101-100000.txt").apply {
                writeText("app-log-line\n", StandardCharsets.UTF_8)
            }
            val mpvLog = File(logsDir, "mpv-log-20270101-100100.txt").apply {
                writeText("mpv-log-line\n", StandardCharsets.UTF_8)
            }
            val crash1 = File(logsDir, "crash-20270101-100200.txt").apply {
                writeText(
                    buildString {
                        appendLine("=== Yanamix Crash Report ===")
                        appendLine("platform: android-tv")
                        appendLine("message: GET https://user:secretPass@media.local/play?api_key=CRASH_SECRET_KEY")
                        appendLine("Authorization: Bearer CRASH_BEARER_SECRET")
                    },
                    StandardCharsets.UTF_8,
                )
            }
            val crash2 = File(logsDir, "crash-20270101-100300.txt").apply {
                writeText(
                    "=== Yanamix Crash Report ===\nplatform: android-tv\nmessage: fatal crash\n",
                    StandardCharsets.UTF_8,
                )
            }

            val stats = DiagnosticBundleBuilder.inspectLogsDirectory(FileRef(logsDir.absolutePath))
            assertEquals(2, stats.fileCount)
            assertEquals(1, stats.appLogFileCount)
            assertEquals(1, stats.mpvLogFileCount)
            assertEquals(appLog.length() + mpvLog.length(), stats.totalBytes)
            assertEquals(2, stats.crashReportCount)
            assertEquals(crash1.length() + crash2.length(), stats.crashReportBytes)

            val outputZip = File(tempRoot, "out/yanamix-diagnostics-crashes.zip")
            val artifact = DiagnosticBundleBuilder.buildZip(
                request = DiagnosticBundleRequest(
                    logsDirectory = FileRef(logsDir.absolutePath),
                    manifestInfo = DiagnosticManifestInfo(
                        platformType = "Android TV",
                        appVersion = "1.2.3-test",
                    ),
                ),
                outputZipFile = outputZip,
            )

            ZipFile(artifact.zipFile).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toSet()
                assertTrue("manifest.txt" in names)
                assertTrue("logs/${appLog.name}" in names)
                assertTrue("logs/${mpvLog.name}" in names)
                assertTrue("crashes/${crash1.name}" in names)
                assertTrue("crashes/${crash2.name}" in names)
                assertFalse("logs/${crash1.name}" in names)

                val manifestContent = zip.getInputStream(zip.getEntry("manifest.txt"))
                    .bufferedReader(StandardCharsets.UTF_8)
                    .readText()
                assertTrue(manifestContent.contains("appLogFiles: 1"))
                assertTrue(manifestContent.contains("mpvLogSnapshots: 1"))
                assertTrue(manifestContent.contains("crashReports: 2"))
                assertTrue(manifestContent.contains("totalCrashBytes: ${crash1.length() + crash2.length()}"))
                assertTrue(manifestContent.contains("  - crashes/${crash1.name}"))
                assertTrue(manifestContent.contains("  - crashes/${crash2.name}"))

                val zippedCrash1 = zip.getInputStream(zip.getEntry("crashes/${crash1.name}"))
                    .bufferedReader(StandardCharsets.UTF_8)
                    .readText()
                assertFalse(zippedCrash1.contains("secretPass"))
                assertFalse(zippedCrash1.contains("CRASH_SECRET_KEY"))
                assertFalse(zippedCrash1.contains("CRASH_BEARER_SECRET"))
                assertTrue(zippedCrash1.contains("api_key=${LogRedactor.REDACTED}"))
                assertTrue(zippedCrash1.contains("Authorization: ${LogRedactor.REDACTED}"))
            }

            assertTrue(artifact.summaryText.contains("Logs: 1 app, 1 mpv"))
            assertTrue(artifact.summaryText.contains("Crashes: 2 (${crash1.length() + crash2.length()} bytes)"))

            val clearResult = DiagnosticBundleBuilder.clearCrashReports(FileRef(logsDir.absolutePath))
            assertEquals(2, clearResult.deletedCount)
            assertEquals(0, clearResult.failedCount)
            assertFalse(crash1.exists())
            assertFalse(crash2.exists())
            assertTrue(appLog.isFile, "clearCrashReports must not delete app-log-*.txt")
            assertTrue(mpvLog.isFile, "clearCrashReports must not delete mpv-log-*.txt")

            val afterClearStats = DiagnosticBundleBuilder.inspectLogsDirectory(FileRef(logsDir.absolutePath))
            assertEquals(2, afterClearStats.fileCount)
            assertEquals(0, afterClearStats.crashReportCount)
            assertEquals(0L, afterClearStats.crashReportBytes)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

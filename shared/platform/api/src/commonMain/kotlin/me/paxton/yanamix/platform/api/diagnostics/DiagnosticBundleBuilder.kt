package me.paxton.yanamix.platform.api.diagnostics

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.system.formatLocalTimeOfDay
import me.paxton.yanamix.platform.api.system.formatLogFileTimestamp

/**
 * Summary of persisted log files and crash reports in
 * [me.paxton.yanamix.platform.api.file.AppDirectories.logs].
 */
data class LogsDirectoryStats(
    val fileCount: Int = 0,
    val totalBytes: Long = 0L,
    val appLogFileCount: Int = 0,
    val mpvLogFileCount: Int = 0,
    val crashReportCount: Int = 0,
    val crashReportBytes: Long = 0L,
)

/**
 * Outcome of clearing saved `crash-*.txt` files from the logs directory.
 */
data class ClearCrashReportsResult(
    val deletedCount: Int = 0,
    val failedCount: Int = 0,
)

/**
 * Metadata written into `manifest.txt` inside a diagnostic ZIP bundle.
 */
data class DiagnosticManifestInfo(
    val platformType: String,
    val appVersion: String = "",
    val networkState: String = "",
    val playerBackend: String = "",
    val osName: String = System.getProperty("os.name").orEmpty(),
    val osVersion: String = System.getProperty("os.version").orEmpty(),
)

/**
 * Input parameters for generating and exporting a redacted diagnostic bundle.
 */
data class DiagnosticBundleRequest(
    val logsDirectory: FileRef,
    val manifestInfo: DiagnosticManifestInfo,
    val timestampMillis: Long = System.currentTimeMillis(),
    /** Optional additional redacted text files to include in the ZIP (zipEntryPath -> content). */
    val extraEntries: Map<String, String> = emptyMap(),
)

/**
 * Result of assembling a redacted diagnostic ZIP bundle on disk.
 */
data class DiagnosticBundleArtifact(
    val zipFile: File,
    val manifestText: String,
    val summaryText: String,
    val includedFiles: List<String>,
)

/**
 * Typed failure classification for diagnostic bundle export operations.
 *
 * Keeps raw exception messages and local file system paths out of user-facing UI while preserving
 * full exception details on [DiagnosticExportResult.Failed.cause] for structured logging.
 */
enum class DiagnosticExportErrorCode {
    LogFlushFailed,
    ExportDirectoryUnavailable,
    ShareHandlerUnavailable,
    ExportFailed,
}

/**
 * Thrown when a diagnostic export staging or destination directory cannot be created.
 */
class DiagnosticExportDirectoryException(
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * Outcome of a platform-specific diagnostic bundle export.
 */
sealed interface DiagnosticExportResult {
    /** Android mobile: staged ZIP and launched the system share sheet. */
    data class Shared(
        val bundlePath: FileRef,
        val summaryText: String,
    ) : DiagnosticExportResult

    /**
     * Desktop or Android TV: saved ZIP to local storage.
     *
     * @param revealedDirectory True if the platform opened the containing folder (Desktop).
     * @param showLocationDialog True when the UI should display a D-pad-focusable dialog with
     *   the saved path and a "Copy redacted summary" action (Android TV).
     */
    data class Saved(
        val bundlePath: FileRef,
        val revealedDirectory: Boolean,
        val summaryText: String,
        val showLocationDialog: Boolean,
    ) : DiagnosticExportResult

    data class Failed(
        val code: DiagnosticExportErrorCode,
        val cause: Throwable? = null,
    ) : DiagnosticExportResult
}

/**
 * Platform export abstraction for redacted diagnostic bundles.
 *
 * Implementations:
 * - Android mobile: stages ZIP and shares via `FileProvider` + `Intent.ACTION_SEND`.
 * - Android TV: saves ZIP to Documents storage without share intents and returns `Saved(showLocationDialog = true)`.
 * - Desktop: saves ZIP and reveals its folder via `revealDirectory`.
 */
interface DiagnosticBundleExporter {
    suspend fun export(request: DiagnosticBundleRequest): DiagnosticExportResult
}

object DiagnosticBundleBuilder {
    const val APP_LOG_PREFIX: String = "app-log-"
    const val MPV_LOG_PREFIX: String = "mpv-log-"
    const val CRASH_REPORT_PREFIX: String = "crash-"
    const val LOG_FILE_SUFFIX: String = ".txt"
    const val MANIFEST_ENTRY_NAME: String = "manifest.txt"

    fun isManagedLogFile(file: File): Boolean {
        if (!file.isFile) return false
        val name = file.name
        return name.endsWith(LOG_FILE_SUFFIX) &&
            (name.startsWith(APP_LOG_PREFIX) || name.startsWith(MPV_LOG_PREFIX))
    }

    fun isCrashReportFile(file: File): Boolean {
        if (!file.isFile) return false
        val name = file.name
        return name.endsWith(LOG_FILE_SUFFIX) && name.startsWith(CRASH_REPORT_PREFIX)
    }

    /**
     * Inspects [logsDirectory] on [Dispatchers.IO] and returns the separate counts and total byte
     * sizes of persisted log files (`app-log-*.txt`, `mpv-log-*.txt`) and saved crash reports
     * (`crash-*.txt`).
     */
    suspend fun inspectLogsDirectory(logsDirectory: FileRef): LogsDirectoryStats =
        withContext(Dispatchers.IO) {
            val dir = File(logsDirectory.value)
            if (!dir.isDirectory) return@withContext LogsDirectoryStats()
            val allFiles = dir.listFiles().orEmpty()
            val managedLogFiles = allFiles.filter(::isManagedLogFile)
            val appLogFiles = managedLogFiles.filter { it.name.startsWith(APP_LOG_PREFIX) }
            val mpvLogFiles = managedLogFiles.filter { it.name.startsWith(MPV_LOG_PREFIX) }
            val crashReportFiles = allFiles.filter(::isCrashReportFile)
            LogsDirectoryStats(
                fileCount = managedLogFiles.size,
                totalBytes = managedLogFiles.sumOf { it.length().coerceAtLeast(0L) },
                appLogFileCount = appLogFiles.size,
                mpvLogFileCount = mpvLogFiles.size,
                crashReportCount = crashReportFiles.size,
                crashReportBytes = crashReportFiles.sumOf { it.length().coerceAtLeast(0L) },
            )
        }

    /**
     * Deletes saved `crash-*.txt` files in [logsDirectory] on [Dispatchers.IO], leaving
     * `app-log-*.txt`, `mpv-log-*.txt`, and any other files untouched.
     */
    suspend fun clearCrashReports(logsDirectory: FileRef): ClearCrashReportsResult =
        withContext(Dispatchers.IO) {
            val dir = File(logsDirectory.value)
            if (!dir.isDirectory) return@withContext ClearCrashReportsResult()
            val crashFiles = dir.listFiles()?.filter(::isCrashReportFile).orEmpty()
            var deleted = 0
            var failed = 0
            for (crashFile in crashFiles) {
                if (crashFile.delete() || !crashFile.exists()) {
                    deleted += 1
                } else {
                    failed += 1
                }
            }
            ClearCrashReportsResult(deletedCount = deleted, failedCount = failed)
        }

    /**
     * Builds a default bundle file name such as `yanamix-diagnostics-20270101-010628.zip`.
     */
    fun defaultBundleFileName(timestampMillis: Long = System.currentTimeMillis()): String =
        "yanamix-diagnostics-${formatLogFileTimestamp(timestampMillis)}.zip"

    /**
     * Packages `manifest.txt`, redacted `app-log-*.txt` files, redacted `mpv-log-*.txt` snapshots,
     * redacted `crash-*.txt` reports under `crashes/`, and any [DiagnosticBundleRequest.extraEntries]
     * into [outputZipFile] using standard `java.util.zip.ZipOutputStream` on [Dispatchers.IO].
     */
    suspend fun buildZip(
        request: DiagnosticBundleRequest,
        outputZipFile: File,
    ): DiagnosticBundleArtifact = withContext(Dispatchers.IO) {
        val parent = outputZipFile.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw DiagnosticExportDirectoryException("Cannot create export directory")
        }

        val logsDir = File(request.logsDirectory.value)
        val allDirFiles = if (logsDir.isDirectory) logsDir.listFiles().orEmpty().toList() else emptyList()
        val newestFirst = compareByDescending<File> { it.lastModified() }.thenByDescending { it.name }
        val managedFiles = allDirFiles
            .filter(::isManagedLogFile)
            .sortedWith(newestFirst)
        val crashReportFiles = allDirFiles
            .filter(::isCrashReportFile)
            .sortedWith(newestFirst)

        val appLogFiles = managedFiles.filter { it.name.startsWith(APP_LOG_PREFIX) }
        val mpvLogFiles = managedFiles.filter { it.name.startsWith(MPV_LOG_PREFIX) }
        val includedFiles = buildList {
            add(MANIFEST_ENTRY_NAME)
            appLogFiles.forEach { add("logs/${it.name}") }
            mpvLogFiles.forEach { add("logs/${it.name}") }
            crashReportFiles.forEach { add("crashes/${it.name}") }
            request.extraEntries.keys.sorted().forEach { add(it) }
        }

        val totalLogBytes = managedFiles.sumOf { it.length().coerceAtLeast(0L) }
        val totalCrashBytes = crashReportFiles.sumOf { it.length().coerceAtLeast(0L) }
        val manifestText = buildManifestText(
            request = request,
            appLogCount = appLogFiles.size,
            mpvLogCount = mpvLogFiles.size,
            crashReportCount = crashReportFiles.size,
            totalLogBytes = totalLogBytes,
            totalCrashBytes = totalCrashBytes,
            includedFiles = includedFiles,
        )
        val summaryText = buildCompactRedactedSummary(
            request = request,
            appLogFiles = appLogFiles,
            mpvLogFiles = mpvLogFiles,
            crashReportFiles = crashReportFiles,
            totalLogBytes = totalLogBytes,
            totalCrashBytes = totalCrashBytes,
        )

        val tempFile = File(outputZipFile.parentFile, "${outputZipFile.name}.tmp")
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { zip ->
                writeUtf8Entry(zip, MANIFEST_ENTRY_NAME, manifestText)

                for (logFile in appLogFiles) {
                    writeRedactedFileEntry(
                        zip = zip,
                        entryName = "logs/${logFile.name}",
                        sourceFile = logFile,
                        isPersistedAppLog = true,
                    )
                }

                for (mpvFile in mpvLogFiles) {
                    writeRedactedFileEntry(
                        zip = zip,
                        entryName = "logs/${mpvFile.name}",
                        sourceFile = mpvFile,
                        isPersistedAppLog = false,
                    )
                }

                for (crashFile in crashReportFiles) {
                    writeRedactedFileEntry(
                        zip = zip,
                        entryName = "crashes/${crashFile.name}",
                        sourceFile = crashFile,
                        isPersistedAppLog = false,
                    )
                }

                for ((entryName, rawContent) in request.extraEntries.entries.sortedBy { it.key }) {
                    val sanitizedName = entryName.trimStart('/')
                    if (sanitizedName.isNotEmpty() && sanitizedName != MANIFEST_ENTRY_NAME) {
                        writeUtf8Entry(zip, sanitizedName, LogRedactor.redactText(rawContent))
                    }
                }
            }

            if (outputZipFile.exists()) {
                outputZipFile.delete()
            }
            if (!tempFile.renameTo(outputZipFile)) {
                tempFile.copyTo(outputZipFile, overwrite = true)
                tempFile.delete()
            }
        } catch (cancellation: CancellationException) {
            tempFile.delete()
            throw cancellation
        } catch (error: Throwable) {
            tempFile.delete()
            throw error
        }

        DiagnosticBundleArtifact(
            zipFile = outputZipFile,
            manifestText = manifestText,
            summaryText = summaryText,
            includedFiles = includedFiles,
        )
    }

    private fun writeUtf8Entry(zip: ZipOutputStream, entryName: String, content: String) {
        zip.putNextEntry(ZipEntry(entryName))
        zip.write(content.toByteArray(StandardCharsets.UTF_8))
        zip.closeEntry()
    }

    private fun writeRedactedFileEntry(
        zip: ZipOutputStream,
        entryName: String,
        sourceFile: File,
        isPersistedAppLog: Boolean,
    ) {
        zip.putNextEntry(ZipEntry(entryName))
        sourceFile.bufferedReader(StandardCharsets.UTF_8).use { reader ->
            var line = reader.readLine()
            while (line != null) {
                val redactedLine = if (isPersistedAppLog) {
                    LogRedactor.redactPersistedLogLine(line)
                } else {
                    LogRedactor.redactText(line)
                }
                zip.write(redactedLine.toByteArray(StandardCharsets.UTF_8))
                zip.write('\n'.code)
                line = reader.readLine()
            }
        }
        zip.closeEntry()
    }

    private fun buildManifestText(
        request: DiagnosticBundleRequest,
        appLogCount: Int,
        mpvLogCount: Int,
        crashReportCount: Int,
        totalLogBytes: Long,
        totalCrashBytes: Long,
        includedFiles: List<String>,
    ): String {
        val info = request.manifestInfo
        val timestampLabel = formatLogFileTimestamp(request.timestampMillis)
        val localTime = formatLocalTimeOfDay(request.timestampMillis).orEmpty()
        return buildString {
            appendLine("Yanamix Diagnostic Bundle Manifest")
            appendLine("==================================")
            appendLine("generatedAt: $timestampLabel ($localTime, epochMs=${request.timestampMillis})")
            appendLine("platform: ${LogRedactor.redactText(info.platformType)}")
            if (info.appVersion.isNotBlank()) {
                appendLine("appVersion: ${LogRedactor.redactText(info.appVersion)}")
            }
            if (info.playerBackend.isNotBlank()) {
                appendLine("playerBackend: ${LogRedactor.redactText(info.playerBackend)}")
            }
            if (info.networkState.isNotBlank()) {
                appendLine("networkState: ${LogRedactor.redactText(info.networkState)}")
            }
            if (info.osName.isNotBlank()) {
                appendLine("os: ${LogRedactor.redactText(info.osName)} ${LogRedactor.redactText(info.osVersion)}".trim())
            }
            appendLine("appLogFiles: $appLogCount")
            appendLine("mpvLogSnapshots: $mpvLogCount")
            appendLine("crashReports: $crashReportCount")
            appendLine("totalLogBytes: $totalLogBytes")
            appendLine("totalCrashBytes: $totalCrashBytes")
            appendLine("redaction: enabled")
            appendLine()
            appendLine("includedFiles:")
            includedFiles.forEach { appendLine("  - $it") }
        }
    }

    private fun buildCompactRedactedSummary(
        request: DiagnosticBundleRequest,
        appLogFiles: List<File>,
        mpvLogFiles: List<File>,
        crashReportFiles: List<File>,
        totalLogBytes: Long,
        totalCrashBytes: Long,
    ): String {
        val info = request.manifestInfo
        val timestampLabel = formatLogFileTimestamp(request.timestampMillis)
        val latestTailLines = appLogFiles.firstOrNull()?.let { latest ->
            runCatching {
                val tail = ArrayDeque<String>(20)
                latest.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        if (line.isBlank()) continue
                        if (tail.size >= 20) tail.removeFirst()
                        tail.addLast(LogRedactor.redactPersistedLogLine(line))
                    }
                }
                tail.toList()
            }.getOrDefault(emptyList())
        }.orEmpty()

        return buildString {
            appendLine("Yanamix Diagnostic Summary ($timestampLabel)")
            appendLine("Platform: ${LogRedactor.redactText(info.platformType)}")
            if (info.appVersion.isNotBlank()) {
                appendLine("Version: ${LogRedactor.redactText(info.appVersion)}")
            }
            if (info.playerBackend.isNotBlank()) {
                appendLine("Player: ${LogRedactor.redactText(info.playerBackend)}")
            }
            if (info.networkState.isNotBlank()) {
                appendLine("Network: ${LogRedactor.redactText(info.networkState)}")
            }
            appendLine("Logs: ${appLogFiles.size} app, ${mpvLogFiles.size} mpv ($totalLogBytes bytes)")
            appendLine("Crashes: ${crashReportFiles.size} ($totalCrashBytes bytes)")
            if (latestTailLines.isNotEmpty()) {
                appendLine("Recent entries (redacted):")
                latestTailLines.forEach { appendLine(it) }
            }
        }
    }
}

package me.paxton.yanamix.platform.desktop

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleBuilder
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleExporter
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleRequest
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportDirectoryException
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportErrorCode
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportResult
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.file.revealDirectory

/**
 * Desktop diagnostic bundle exporter: writes the redacted ZIP archive to the downloads directory
 * (falling back to `logs/exports` if downloads cannot be created) and reveals its containing folder.
 */
class DesktopDiagnosticBundleExporter(
    private val fileSystem: AppFileSystem,
    private val revealFolder: (FileRef) -> Boolean = ::revealDirectory,
) : DiagnosticBundleExporter {

    override suspend fun export(request: DiagnosticBundleRequest): DiagnosticExportResult =
        withContext(Dispatchers.IO) {
            try {
                val targetDir = resolveExportDirectory(
                    primaryDir = File(fileSystem.directories.downloads.value),
                    fallbackDir = File(request.logsDirectory.value, "exports"),
                )
                val zipFile = resolveUniqueZipFile(
                    directory = targetDir,
                    baseFileName = DiagnosticBundleBuilder.defaultBundleFileName(request.timestampMillis),
                )
                val artifact = DiagnosticBundleBuilder.buildZip(
                    request = request,
                    outputZipFile = zipFile,
                )
                val revealed = runCatching {
                    revealFolder(FileRef(artifact.zipFile.parentFile.absolutePath))
                }.getOrDefault(false)
                DiagnosticExportResult.Saved(
                    bundlePath = FileRef(artifact.zipFile.absolutePath),
                    revealedDirectory = revealed,
                    summaryText = artifact.summaryText,
                    showLocationDialog = false,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (directoryError: DiagnosticExportDirectoryException) {
                DiagnosticExportResult.Failed(
                    code = DiagnosticExportErrorCode.ExportDirectoryUnavailable,
                    cause = directoryError,
                )
            } catch (error: Throwable) {
                DiagnosticExportResult.Failed(
                    code = DiagnosticExportErrorCode.ExportFailed,
                    cause = error,
                )
            }
        }

    internal companion object {
        fun resolveExportDirectory(primaryDir: File, fallbackDir: File): File {
            if (primaryDir.isDirectory || primaryDir.mkdirs()) {
                return primaryDir
            }
            if (fallbackDir.isDirectory || fallbackDir.mkdirs()) {
                return fallbackDir
            }
            throw DiagnosticExportDirectoryException("Cannot create desktop export directory")
        }

        fun resolveUniqueZipFile(directory: File, baseFileName: String): File {
            val primary = File(directory, baseFileName)
            if (!primary.exists()) return primary
            val stem = baseFileName.removeSuffix(".zip")
            var suffix = 1
            while (true) {
                val candidate = File(directory, "$stem-$suffix.zip")
                if (!candidate.exists()) return candidate
                suffix++
            }
        }
    }
}

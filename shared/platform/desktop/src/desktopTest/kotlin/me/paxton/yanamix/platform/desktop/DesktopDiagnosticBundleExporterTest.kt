package me.paxton.yanamix.platform.desktop

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleRequest
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportErrorCode
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportResult
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticManifestInfo
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef

class DesktopDiagnosticBundleExporterTest {
    @Test
    fun exportsRedactedZipToDownloadsDirectoryAndRevealsDirectory() = runTest {
        val tempRoot = Files.createTempDirectory("yanamix-desktop-exporter-test").toFile()
        try {
            val logsDir = File(tempRoot, "logs").apply { mkdirs() }
            val downloadsDir = File(tempRoot, "downloads")
            File(logsDir, "app-log-20270101-120000.txt").writeText(
                "2027-01-01 12:00:00 INFO Tag Authorization: Bearer desktop-secret-jwt\n",
                StandardCharsets.UTF_8,
            )

            val fakeFileSystem = object : AppFileSystem {
                override val directories = AppDirectories(
                    cache = FileRef(File(tempRoot, "cache").absolutePath),
                    settings = FileRef(File(tempRoot, "settings").absolutePath),
                    downloads = FileRef(downloadsDir.absolutePath),
                    database = FileRef(File(tempRoot, "database").absolutePath),
                    fonts = FileRef(File(tempRoot, "fonts").absolutePath),
                    logs = FileRef(logsDir.absolutePath),
                )

                override suspend fun exists(file: FileRef): Boolean = File(file.value).exists()
                override suspend fun readBytes(file: FileRef): ByteArray = File(file.value).readBytes()
                override suspend fun writeBytes(file: FileRef, bytes: ByteArray) = File(file.value).writeBytes(bytes)
                override suspend fun delete(file: FileRef) { File(file.value).delete() }
                override suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef) { File(directory.value).deleteRecursively() }
                override suspend fun createDirectories(directory: FileRef) { File(directory.value).mkdirs() }
                override suspend fun moveAtomically(source: FileRef, target: FileRef) { File(source.value).renameTo(File(target.value)) }
            }

            var revealedDir: FileRef? = null
            val exporter = DesktopDiagnosticBundleExporter(
                fileSystem = fakeFileSystem,
                revealFolder = { dir ->
                    revealedDir = dir
                    true
                },
            )

            val result = exporter.export(
                DiagnosticBundleRequest(
                    logsDirectory = FileRef(logsDir.absolutePath),
                    manifestInfo = DiagnosticManifestInfo(platformType = "Desktop"),
                ),
            )

            val saved = assertIs<DiagnosticExportResult.Saved>(result)
            assertTrue(saved.revealedDirectory)
            assertFalse(saved.showLocationDialog)
            assertEquals(FileRef(downloadsDir.absolutePath), revealedDir)

            val zipFile = File(saved.bundlePath.value)
            assertTrue(zipFile.isFile)
            ZipFile(zipFile).use { zip ->
                val content = zip.getInputStream(zip.getEntry("logs/app-log-20270101-120000.txt"))
                    .bufferedReader(StandardCharsets.UTF_8)
                    .readText()
                assertFalse(content.contains("desktop-secret-jwt"))
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun returnsExportDirectoryUnavailableWithoutLeakingAbsolutePathWhenDirectoriesBlocked() = runTest {
        val tempRoot = Files.createTempDirectory("yanamix-desktop-exporter-dir-fail").toFile()
        try {
            val logsDir = File(tempRoot, "logs").apply { mkdirs() }
            // Create regular files at both downloads and logs/exports paths so mkdirs() fails on all platforms (including Windows).
            val blockedDownloads = File(tempRoot, "downloads-file").apply { writeText("not-a-dir") }
            val blockedFallback = File(logsDir, "exports").apply { writeText("not-a-dir") }

            val fakeFileSystem = object : AppFileSystem {
                override val directories = AppDirectories(
                    cache = FileRef(File(tempRoot, "cache").absolutePath),
                    settings = FileRef(File(tempRoot, "settings").absolutePath),
                    downloads = FileRef(blockedDownloads.absolutePath),
                    database = FileRef(File(tempRoot, "database").absolutePath),
                    fonts = FileRef(File(tempRoot, "fonts").absolutePath),
                    logs = FileRef(logsDir.absolutePath),
                )

                override suspend fun exists(file: FileRef): Boolean = File(file.value).exists()
                override suspend fun readBytes(file: FileRef): ByteArray = File(file.value).readBytes()
                override suspend fun writeBytes(file: FileRef, bytes: ByteArray) = File(file.value).writeBytes(bytes)
                override suspend fun delete(file: FileRef) { File(file.value).delete() }
                override suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef) { File(directory.value).deleteRecursively() }
                override suspend fun createDirectories(directory: FileRef) { File(directory.value).mkdirs() }
                override suspend fun moveAtomically(source: FileRef, target: FileRef) { File(source.value).renameTo(File(target.value)) }
            }

            val exporter = DesktopDiagnosticBundleExporter(
                fileSystem = fakeFileSystem,
                revealFolder = { false },
            )

            val result = exporter.export(
                DiagnosticBundleRequest(
                    logsDirectory = FileRef(logsDir.absolutePath),
                    manifestInfo = DiagnosticManifestInfo(platformType = "Desktop"),
                ),
            )

            val failed = assertIs<DiagnosticExportResult.Failed>(result)
            assertEquals(DiagnosticExportErrorCode.ExportDirectoryUnavailable, failed.code)
            val cause = kotlin.test.assertNotNull(failed.cause)
            assertFalse(
                cause.message.orEmpty().contains(blockedDownloads.absolutePath),
                "Cause message must not embed local absolute path: ${cause.message}",
            )
            assertFalse(
                cause.message.orEmpty().contains(blockedFallback.absolutePath),
                "Cause message must not embed fallback absolute path: ${cause.message}",
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun returnsExportFailedWithCauseWhenFileSystemThrows() = runTest {
        val tempRoot = Files.createTempDirectory("yanamix-desktop-exporter-fail").toFile()
        try {
            val logsDir = File(tempRoot, "logs").apply { mkdirs() }

            val throwingFileSystem = object : AppFileSystem {
                override val directories: AppDirectories
                    get() = throw IllegalStateException("file system unavailable")

                override suspend fun exists(file: FileRef): Boolean = false
                override suspend fun readBytes(file: FileRef): ByteArray = ByteArray(0)
                override suspend fun writeBytes(file: FileRef, bytes: ByteArray) = Unit
                override suspend fun delete(file: FileRef) = Unit
                override suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef) = Unit
                override suspend fun createDirectories(directory: FileRef) = Unit
                override suspend fun moveAtomically(source: FileRef, target: FileRef) = Unit
            }

            val exporter = DesktopDiagnosticBundleExporter(
                fileSystem = throwingFileSystem,
                revealFolder = { false },
            )

            val result = exporter.export(
                DiagnosticBundleRequest(
                    logsDirectory = FileRef(logsDir.absolutePath),
                    manifestInfo = DiagnosticManifestInfo(platformType = "Desktop"),
                ),
            )

            val failed = assertIs<DiagnosticExportResult.Failed>(result)
            assertEquals(DiagnosticExportErrorCode.ExportFailed, failed.code)
            assertEquals("file system unavailable", failed.cause?.message)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

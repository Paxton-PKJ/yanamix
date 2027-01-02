package me.paxton.yanamix.platform.android

import android.content.ActivityNotFoundException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.platform.api.diagnostics.BoundedFileRetentionPolicy
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleRequest
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportErrorCode
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportResult
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticManifestInfo
import me.paxton.yanamix.platform.api.file.FileRef

class AndroidDiagnosticBundleExporterTest {
    @Test
    fun androidTvExporterSavesRedactedZipToDocumentsFallbackWithoutShareIntents() = runBlocking {
        val tempRoot = Files.createTempDirectory("yanamix-tv-exporter-test").toFile()
        try {
            val logsDir = File(tempRoot, "logs").apply { mkdirs() }
            val stagingDir = File(tempRoot, "staging").apply { mkdirs() }
            val documentsOutDir = File(tempRoot, "Documents/Yanamix").apply { mkdirs() }

            File(logsDir, "app-log-20270101-140000.txt").writeText(
                "X-Emby-Token: tv-secret-token-98765\n",
                StandardCharsets.UTF_8,
            )

            var writtenFileName: String? = null
            val tvExporter = AndroidTvDiagnosticBundleExporter(
                stagingDirectoryProvider = { stagingDir },
                documentsWriter = object : AndroidTvDocumentsWriter {
                    override fun writeToDocuments(stagedZipFile: File, fileName: String): String {
                        writtenFileName = fileName
                        val target = File(documentsOutDir, fileName)
                        stagedZipFile.copyTo(target, overwrite = true)
                        return target.absolutePath
                    }
                },
            )

            val result = tvExporter.export(
                DiagnosticBundleRequest(
                    logsDirectory = FileRef(logsDir.absolutePath),
                    manifestInfo = DiagnosticManifestInfo(
                        platformType = "Android TV",
                        appVersion = "1.0.0-tv",
                    ),
                ),
            )

            val saved = assertIs<DiagnosticExportResult.Saved>(result)
            assertTrue(saved.showLocationDialog, "Android TV must show D-pad location dialog instead of share sheet")
            assertFalse(saved.revealedDirectory)
            assertTrue(writtenFileName?.endsWith(".zip") == true)

            val savedZip = File(saved.bundlePath.value)
            assertTrue(savedZip.isFile)
            ZipFile(savedZip).use { zip ->
                assertTrue(zip.getEntry("manifest.txt") != null)
                val logEntry = zip.getEntry("logs/app-log-20270101-140000.txt")
                assertTrue(logEntry != null)
                val logText = zip.getInputStream(logEntry).bufferedReader(StandardCharsets.UTF_8).readText()
                assertFalse(logText.contains("tv-secret-token-98765"))
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun androidMobileExporterMapsActivityNotFoundToShareHandlerUnavailable(): Unit = runBlocking {
        val tempRoot = Files.createTempDirectory("yanamix-mobile-exporter-share").toFile()
        try {
            val logsDir = File(tempRoot, "logs").apply { mkdirs() }
            val stagingDir = File(tempRoot, "staging").apply { mkdirs() }

            val mobileExporter = AndroidMobileDiagnosticBundleExporter(
                cacheDirectoryProvider = { stagingDir },
                prepareShareHandle = { throw ActivityNotFoundException("no share handler installed") },
                launchShareIntent = { _, _ -> },
                ioDispatcher = Dispatchers.Unconfined,
                mainDispatcher = Dispatchers.Unconfined,
            )

            val result = mobileExporter.export(
                DiagnosticBundleRequest(
                    logsDirectory = FileRef(logsDir.absolutePath),
                    manifestInfo = DiagnosticManifestInfo(platformType = "Android"),
                ),
            )

            val failed = assertIs<DiagnosticExportResult.Failed>(result)
            assertEquals(DiagnosticExportErrorCode.ShareHandlerUnavailable, failed.code)
            assertIs<ActivityNotFoundException>(failed.cause)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun androidMobileExporterMapsBlockedDirectoryToExportDirectoryUnavailable(): Unit = runBlocking {
        val tempRoot = Files.createTempDirectory("yanamix-mobile-exporter-dir").toFile()
        try {
            val logsDir = File(tempRoot, "logs").apply { mkdirs() }
            val blockedStaging = File(tempRoot, "staging-file").apply { writeText("not-a-dir") }

            val mobileExporter = AndroidMobileDiagnosticBundleExporter(
                cacheDirectoryProvider = { blockedStaging },
                prepareShareHandle = { error("should not reach prepareShareHandle") },
                launchShareIntent = { _, _ -> },
                ioDispatcher = Dispatchers.Unconfined,
                mainDispatcher = Dispatchers.Unconfined,
            )

            val result = mobileExporter.export(
                DiagnosticBundleRequest(
                    logsDirectory = FileRef(logsDir.absolutePath),
                    manifestInfo = DiagnosticManifestInfo(platformType = "Android"),
                ),
            )

            val failed = assertIs<DiagnosticExportResult.Failed>(result)
            assertEquals(DiagnosticExportErrorCode.ExportDirectoryUnavailable, failed.code)
            assertNotNull(failed.cause)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun androidTvExporterMapsWriterFailureToExportFailedWithCause(): Unit = runBlocking {
        val tempRoot = Files.createTempDirectory("yanamix-tv-exporter-fail").toFile()
        try {
            val logsDir = File(tempRoot, "logs").apply { mkdirs() }
            val stagingDir = File(tempRoot, "staging").apply { mkdirs() }

            val tvExporter = AndroidTvDiagnosticBundleExporter(
                stagingDirectoryProvider = { stagingDir },
                documentsWriter = object : AndroidTvDocumentsWriter {
                    override fun writeToDocuments(stagedZipFile: File, fileName: String): String {
                        throw IllegalStateException("MediaStore insert failed")
                    }
                },
            )

            val result = tvExporter.export(
                DiagnosticBundleRequest(
                    logsDirectory = FileRef(logsDir.absolutePath),
                    manifestInfo = DiagnosticManifestInfo(platformType = "Android TV"),
                ),
            )

            val failed = assertIs<DiagnosticExportResult.Failed>(result)
            assertEquals(DiagnosticExportErrorCode.ExportFailed, failed.code)
            assertEquals("MediaStore insert failed", failed.cause?.message)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun androidMobileExporterPrunesOlderArchivesAndStaleTmpFilesWhileKeepingNewlySharedZip() = runBlocking {
        val tempRoot = Files.createTempDirectory("yanamix-mobile-exporter-test").toFile()
        try {
            val logsDir = File(tempRoot, "logs").apply { mkdirs() }
            val stagingDir = File(tempRoot, "diagnostic-exports").apply { mkdirs() }
            File(logsDir, "app-log-20270101-140000.txt").writeText("hello mobile log\n", StandardCharsets.UTF_8)

            val oldArchives = (1..3).map { idx ->
                File(stagingDir, "yanamix-diagnostics-20260101-00000$idx.zip").apply {
                    writeBytes(ByteArray(256) { idx.toByte() })
                    setLastModified(idx * 10_000L)
                }
            }
            val staleTmp = File(stagingDir, "yanamix-diagnostics-20260101-000000.zip.tmp").apply {
                writeText("stale partial archive", StandardCharsets.UTF_8)
                setLastModified(1_000L)
            }
            val unrelatedFile = File(stagingDir, "keep-notes.txt").apply {
                writeText("unrelated", StandardCharsets.UTF_8)
                setLastModified(500L)
            }

            var sharedHandle: Any? = null
            var sharedName: String? = null
            val failures = mutableListOf<Pair<String, Throwable>>()
            val mobileExporter = AndroidMobileDiagnosticBundleExporter(
                cacheDirectoryProvider = { stagingDir },
                prepareShareHandle = { file -> "content://test/${file.name}" },
                launchShareIntent = { handle, fileName ->
                    sharedHandle = handle
                    sharedName = fileName
                },
                retentionPolicy = BoundedFileRetentionPolicy(maxFiles = 2, maxTotalBytes = 1024L * 1024L),
                ioDispatcher = Dispatchers.Unconfined,
                mainDispatcher = Dispatchers.Unconfined,
                onFailure = { message, error -> failures += message to error },
            )

            val result = mobileExporter.export(
                DiagnosticBundleRequest(
                    logsDirectory = FileRef(logsDir.absolutePath),
                    manifestInfo = DiagnosticManifestInfo(
                        platformType = "Android Mobile",
                        appVersion = "1.0.0-mobile",
                    ),
                    timestampMillis = 1_700_000_000_000L,
                ),
            )

            val shared = assertIs<DiagnosticExportResult.Shared>(result)
            val createdZip = File(shared.bundlePath.value)
            assertTrue(createdZip.isFile, "Newly staged ZIP must remain intact for the active share sheet")
            assertEquals("content://test/${createdZip.name}", sharedHandle)
            assertEquals(createdZip.name, sharedName)

            assertFalse(staleTmp.exists(), "Stale .tmp files in staging dir must be pruned")
            assertFalse(oldArchives[0].exists(), "Oldest archive #1 must be pruned")
            assertFalse(oldArchives[1].exists(), "Oldest archive #2 must be pruned")
            assertTrue(oldArchives[2].exists(), "Most recent prior archive #3 should remain within maxFiles=2")
            assertTrue(unrelatedFile.exists(), "Unrelated files must not be deleted")
            assertTrue(failures.isEmpty(), "Expected no retention failures, got $failures")
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun androidTvMediaStoreDeletesPendingRowReportsFailureAndFallsBackWhenOpenOutputStreamReturnsNull() {
        val tempRoot = Files.createTempDirectory("yanamix-tv-mediastore-null-stream-test").toFile()
        try {
            val stagedZip = File(tempRoot, "staged.zip").apply { writeText("zip-bytes", StandardCharsets.UTF_8) }
            val fallbackDir = File(tempRoot, "fallback-docs")
            val deletedHandles = mutableListOf<Any>()
            val failures = mutableListOf<Pair<String, Throwable>>()

            val writer = PlatformAndroidTvDocumentsWriter(
                mediaStoreClient = object : AndroidTvMediaStoreClient {
                    override val relativeDocumentsPath: String = "Documents/Yanamix"
                    override fun insertPendingZip(fileName: String): Any = "media-row-1"
                    override fun openOutputStream(handle: Any): OutputStream? = null
                    override fun markNotPending(handle: Any): Int = error("markNotPending should not run")
                    override fun delete(handle: Any): Int {
                        deletedHandles += handle
                        return 1
                    }
                },
                fallbackDirectoryProvider = { fallbackDir },
                sdkInt = 29,
                onFailure = { message, error -> failures += message to error },
            )

            val savedPath = writer.writeToDocuments(stagedZip, "yanamix-diagnostics-20270101-140000.zip")

            assertEquals(listOf<Any>("media-row-1"), deletedHandles, "Inserted MediaStore row must be deleted")
            assertEquals(1, failures.size, "Null openOutputStream must be reported via onFailure")
            assertTrue(failures.single().first.contains("openOutputStream returned null"))

            val fallbackFile = File(savedPath)
            assertTrue(fallbackFile.isFile)
            assertEquals(fallbackDir.absolutePath, fallbackFile.parentFile?.absolutePath)
            assertEquals("zip-bytes", fallbackFile.readText(StandardCharsets.UTF_8))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun androidTvMediaStoreDeletesPendingRowReportsFailureAndFallsBackWhenCopyOrUpdateThrows() {
        val tempRoot = Files.createTempDirectory("yanamix-tv-mediastore-throw-test").toFile()
        try {
            val stagedZip = File(tempRoot, "staged.zip").apply { writeText("zip-bytes", StandardCharsets.UTF_8) }
            val fallbackDir = File(tempRoot, "fallback-docs")
            val deletedHandles = mutableListOf<Any>()
            val failures = mutableListOf<Pair<String, Throwable>>()

            val writerOnCopyError = PlatformAndroidTvDocumentsWriter(
                mediaStoreClient = object : AndroidTvMediaStoreClient {
                    override val relativeDocumentsPath: String = "Documents/Yanamix"
                    override fun insertPendingZip(fileName: String): Any = "media-row-copy"
                    override fun openOutputStream(handle: Any): OutputStream = object : OutputStream() {
                        override fun write(b: Int) {
                            throw IOException("disk full")
                        }
                    }
                    override fun markNotPending(handle: Any): Int = error("markNotPending should not run")
                    override fun delete(handle: Any): Int {
                        deletedHandles += handle
                        return 1
                    }
                },
                fallbackDirectoryProvider = { fallbackDir },
                sdkInt = 30,
                onFailure = { message, error -> failures += message to error },
            )

            val savedCopyFallback = writerOnCopyError.writeToDocuments(stagedZip, "bundle-a.zip")
            assertEquals(listOf<Any>("media-row-copy"), deletedHandles)
            assertEquals(1, failures.size)
            assertTrue(failures.single().second is IOException)
            assertTrue(File(savedCopyFallback).isFile)

            deletedHandles.clear()
            failures.clear()

            val writerOnUpdateError = PlatformAndroidTvDocumentsWriter(
                mediaStoreClient = object : AndroidTvMediaStoreClient {
                    override val relativeDocumentsPath: String = "Documents/Yanamix"
                    override fun insertPendingZip(fileName: String): Any = "media-row-update"
                    override fun openOutputStream(handle: Any): OutputStream = ByteArrayOutputStream()
                    override fun markNotPending(handle: Any): Int {
                        throw SecurityException("IS_PENDING update rejected")
                    }
                    override fun delete(handle: Any): Int {
                        deletedHandles += handle
                        return 1
                    }
                },
                fallbackDirectoryProvider = { fallbackDir },
                sdkInt = 34,
                onFailure = { message, error -> failures += message to error },
            )

            val savedUpdateFallback = writerOnUpdateError.writeToDocuments(stagedZip, "bundle-b.zip")
            assertEquals(listOf<Any>("media-row-update"), deletedHandles)
            assertEquals(1, failures.size)
            assertTrue(failures.single().second is SecurityException)
            assertTrue(File(savedUpdateFallback).isFile)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun androidTvDocumentsWriterSkipsMediaStoreBelowApi29() {
        val tempRoot = Files.createTempDirectory("yanamix-tv-api28-test").toFile()
        try {
            val stagedZip = File(tempRoot, "staged.zip").apply { writeText("legacy-zip", StandardCharsets.UTF_8) }
            val fallbackDir = File(tempRoot, "fallback-docs")
            var mediaStoreCalled = false
            val failures = mutableListOf<Pair<String, Throwable>>()

            val writer = PlatformAndroidTvDocumentsWriter(
                mediaStoreClient = object : AndroidTvMediaStoreClient {
                    override val relativeDocumentsPath: String = "Documents/Yanamix"
                    override fun insertPendingZip(fileName: String): Any {
                        mediaStoreCalled = true
                        return "unexpected"
                    }
                    override fun openOutputStream(handle: Any): OutputStream? = null
                    override fun markNotPending(handle: Any): Int = 0
                    override fun delete(handle: Any): Int = 0
                },
                fallbackDirectoryProvider = { fallbackDir },
                sdkInt = 28,
                onFailure = { message, error -> failures += message to error },
            )

            val savedPath = writer.writeToDocuments(stagedZip, "bundle-api28.zip")
            assertFalse(mediaStoreCalled, "API 24-28 must bypass MediaStore and write directly to fallback dir")
            assertTrue(failures.isEmpty())
            assertEquals("legacy-zip", File(savedPath).readText(StandardCharsets.UTF_8))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

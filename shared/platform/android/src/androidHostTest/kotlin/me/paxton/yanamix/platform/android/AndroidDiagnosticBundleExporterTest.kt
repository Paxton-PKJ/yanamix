package me.paxton.yanamix.platform.android

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleRequest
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
}

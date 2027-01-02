package me.paxton.yanamix.platform.android

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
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
import me.paxton.yanamix.platform.api.file.FileRef

internal const val ANDROID_DIAGNOSTIC_EXPORT_CACHE_DIR = "diagnostic-exports"
internal const val ANDROID_FILE_PROVIDER_SUFFIX = ".fileprovider"
internal const val ANDROID_TV_DOCUMENTS_SUBDIR = "Yanamix"

/**
 * Android mobile diagnostic bundle exporter:
 * stages a redacted ZIP inside `cacheDir/diagnostic-exports/` and launches the system share sheet
 * via `FileProvider` + `Intent.ACTION_SEND`.
 */
class AndroidMobileDiagnosticBundleExporter internal constructor(
    private val cacheDirectoryProvider: () -> File,
    private val uriForFile: (File) -> Uri,
    private val launchShareIntent: (Uri, String) -> Unit,
) : DiagnosticBundleExporter {

    constructor(context: Context) : this(
        cacheDirectoryProvider = { File(context.applicationContext.cacheDir, ANDROID_DIAGNOSTIC_EXPORT_CACHE_DIR) },
        uriForFile = { file ->
            val appContext = context.applicationContext
            FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}$ANDROID_FILE_PROVIDER_SUFFIX",
                file,
            )
        },
        launchShareIntent = { uri, fileName ->
            val appContext = context.applicationContext
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, fileName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, fileName).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            appContext.startActivity(chooser)
        },
    )

    override suspend fun export(request: DiagnosticBundleRequest): DiagnosticExportResult =
        withContext(Dispatchers.IO) {
            try {
                val stagingDir = cacheDirectoryProvider()
                val fileName = DiagnosticBundleBuilder.defaultBundleFileName(request.timestampMillis)
                val zipFile = resolveUniqueZipFile(stagingDir, fileName)
                val artifact = DiagnosticBundleBuilder.buildZip(
                    request = request,
                    outputZipFile = zipFile,
                )
                val uri = uriForFile(artifact.zipFile)
                withContext(Dispatchers.Main) {
                    launchShareIntent(uri, artifact.zipFile.name)
                }
                DiagnosticExportResult.Shared(
                    bundlePath = FileRef(artifact.zipFile.absolutePath),
                    summaryText = artifact.summaryText,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (directoryError: DiagnosticExportDirectoryException) {
                DiagnosticExportResult.Failed(
                    code = DiagnosticExportErrorCode.ExportDirectoryUnavailable,
                    cause = directoryError,
                )
            } catch (notFound: ActivityNotFoundException) {
                DiagnosticExportResult.Failed(
                    code = DiagnosticExportErrorCode.ShareHandlerUnavailable,
                    cause = notFound,
                )
            } catch (error: Throwable) {
                DiagnosticExportResult.Failed(
                    code = DiagnosticExportErrorCode.ExportFailed,
                    cause = error,
                )
            }
        }
}

/**
 * Target storage adapter for [AndroidTvDiagnosticBundleExporter], injectable for host unit tests.
 */
internal interface AndroidTvDocumentsWriter {
    /**
     * Writes [stagedZipFile] into Documents storage under [fileName] and returns the user-visible
     * saved path string. Never invokes touch-only share intents and never requests legacy
     * `WRITE_EXTERNAL_STORAGE`.
     */
    fun writeToDocuments(stagedZipFile: File, fileName: String): String
}

private class PlatformAndroidTvDocumentsWriter(
    private val context: Context,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : AndroidTvDocumentsWriter {
    private val appContext = context.applicationContext

    override fun writeToDocuments(stagedZipFile: File, fileName: String): String {
        if (sdkInt >= Build.VERSION_CODES.Q) {
            val mediaStorePath = writeViaMediaStore(stagedZipFile, fileName)
            if (mediaStorePath != null) {
                return mediaStorePath
            }
        }
        // API 24-28 (and API 29+ fallback when MediaStore is unavailable on restricted TV profiles):
        // write to app-specific external Documents directory, which requires NO WRITE_EXTERNAL_STORAGE permission.
        val externalDocsDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
            ?.let { File(it, ANDROID_TV_DOCUMENTS_SUBDIR) }
            ?: File(appContext.filesDir, "exports")
        if (!externalDocsDir.isDirectory && !externalDocsDir.mkdirs() && !externalDocsDir.isDirectory) {
            throw DiagnosticExportDirectoryException("Cannot create TV Documents export directory")
        }
        val targetFile = resolveUniqueZipFile(externalDocsDir, fileName)
        stagedZipFile.copyTo(targetFile, overwrite = true)
        return targetFile.absolutePath
    }

    private fun writeViaMediaStore(stagedZipFile: File, fileName: String): String? = runCatching {
        val resolver = appContext.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOCUMENTS}/$ANDROID_TV_DOCUMENTS_SUBDIR"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val collection = MediaStore.Files.getContentUri("external")
        val uri = resolver.insert(collection, values) ?: return@runCatching null
        try {
            resolver.openOutputStream(uri)?.use { out ->
                stagedZipFile.inputStream().use { input ->
                    input.copyTo(out)
                }
            } ?: return@runCatching null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val complete = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, complete, null, null)
            }
            "$relativePath/$fileName"
        } catch (error: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }.getOrNull()
}

/**
 * Android TV diagnostic bundle exporter:
 * saves the redacted ZIP to Documents storage without invoking touch-only share sheets or
 * requesting `WRITE_EXTERNAL_STORAGE`, returning `Saved(showLocationDialog = true)` so the UI
 * presents a D-pad-focusable dialog with the saved path and a "Copy redacted summary" button.
 */
class AndroidTvDiagnosticBundleExporter internal constructor(
    private val stagingDirectoryProvider: () -> File,
    private val documentsWriter: AndroidTvDocumentsWriter,
) : DiagnosticBundleExporter {

    constructor(context: Context) : this(
        stagingDirectoryProvider = { File(context.applicationContext.cacheDir, ANDROID_DIAGNOSTIC_EXPORT_CACHE_DIR) },
        documentsWriter = PlatformAndroidTvDocumentsWriter(context.applicationContext),
    )

    override suspend fun export(request: DiagnosticBundleRequest): DiagnosticExportResult =
        withContext(Dispatchers.IO) {
            var stagedZip: File? = null
            try {
                val stagingDir = stagingDirectoryProvider()
                val fileName = DiagnosticBundleBuilder.defaultBundleFileName(request.timestampMillis)
                val zipFile = resolveUniqueZipFile(stagingDir, fileName)
                stagedZip = zipFile
                val artifact = DiagnosticBundleBuilder.buildZip(
                    request = request,
                    outputZipFile = zipFile,
                )
                val savedPath = documentsWriter.writeToDocuments(
                    stagedZipFile = artifact.zipFile,
                    fileName = artifact.zipFile.name,
                )
                DiagnosticExportResult.Saved(
                    bundlePath = FileRef(savedPath),
                    revealedDirectory = false,
                    summaryText = artifact.summaryText,
                    showLocationDialog = true,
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
            } finally {
                stagedZip?.delete()
            }
        }
}

private fun resolveUniqueZipFile(directory: File, baseFileName: String): File {
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
        throw DiagnosticExportDirectoryException("Cannot create export directory")
    }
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

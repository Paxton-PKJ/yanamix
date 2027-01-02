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
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.diagnostics.BoundedFileRetention
import me.paxton.yanamix.platform.api.diagnostics.BoundedFileRetentionPolicy
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleBuilder
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleExporter
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleRequest
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportDirectoryException
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportErrorCode
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportResult
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.reportDiagnosticStorageFailureToStderr

internal const val ANDROID_DIAGNOSTIC_EXPORT_CACHE_DIR = "diagnostic-exports"
internal const val ANDROID_FILE_PROVIDER_SUFFIX = ".fileprovider"
internal const val ANDROID_TV_DOCUMENTS_SUBDIR = "Yanamix"

private const val DIAGNOSTIC_EXPORT_ZIP_PREFIX = "yanamix-diagnostics-"
private const val DIAGNOSTIC_EXPORT_ZIP_SUFFIX = ".zip"
private const val DIAGNOSTIC_EXPORT_TEMP_SUFFIX = ".tmp"

/**
 * Android mobile diagnostic bundle exporter:
 * stages a redacted ZIP inside `cacheDir/diagnostic-exports/` and launches the system share sheet
 * via `FileProvider` + `Intent.ACTION_SEND`.
 *
 * Older staged archives and stale `.tmp` files are pruned through [BoundedFileRetention] while
 * keeping the newly created archive intact for the asynchronous share-sheet receiver.
 */
class AndroidMobileDiagnosticBundleExporter internal constructor(
    private val cacheDirectoryProvider: () -> File,
    private val prepareShareHandle: (File) -> Any,
    private val launchShareIntent: (Any, String) -> Unit,
    private val retentionPolicy: BoundedFileRetentionPolicy = DEFAULT_RETENTION_POLICY,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val onFailure: (String, Throwable) -> Unit = ::reportAndroidDiagnosticExportFailureToStderr,
) : DiagnosticBundleExporter {

    constructor(context: Context) : this(
        cacheDirectoryProvider = { File(context.applicationContext.cacheDir, ANDROID_DIAGNOSTIC_EXPORT_CACHE_DIR) },
        prepareShareHandle = { file ->
            val appContext = context.applicationContext
            FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}$ANDROID_FILE_PROVIDER_SUFFIX",
                file,
            )
        },
        launchShareIntent = { handle, fileName ->
            val uri = handle as Uri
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
        withContext(ioDispatcher) {
            try {
                val stagingDir = cacheDirectoryProvider()
                val fileName = DiagnosticBundleBuilder.defaultBundleFileName(request.timestampMillis)
                val zipFile = resolveUniqueZipFile(stagingDir, fileName)
                val artifact = DiagnosticBundleBuilder.buildZip(
                    request = request,
                    outputZipFile = zipFile,
                )
                pruneStagingDirectory(
                    stagingDir = stagingDir,
                    protectedZipFile = artifact.zipFile,
                )
                val shareHandle = prepareShareHandle(artifact.zipFile)
                withContext(mainDispatcher) {
                    launchShareIntent(shareHandle, artifact.zipFile.name)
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

    private fun pruneStagingDirectory(
        stagingDir: File,
        protectedZipFile: File,
    ) {
        BoundedFileRetention.prune(
            directory = stagingDir,
            policy = BoundedFileRetentionPolicy(maxFiles = 0, maxTotalBytes = 0L),
            matches = { file -> file.name.endsWith(DIAGNOSTIC_EXPORT_TEMP_SUFFIX) },
            protectedFile = protectedZipFile,
            onFailure = onFailure,
        )
        BoundedFileRetention.prune(
            directory = stagingDir,
            policy = retentionPolicy,
            matches = ::isManagedDiagnosticExportZip,
            protectedFile = protectedZipFile,
            onFailure = onFailure,
        )
    }

    companion object {
        /**
         * Retains the active shared ZIP plus up to 4 recent archives (capped at 50 MiB total) so
         * external Android share-sheet consumers can read recent exports asynchronously without
         * unbounded `cacheDir/diagnostic-exports/` growth.
         */
        const val DEFAULT_MAX_RETENTION_FILES = 5
        const val DEFAULT_MAX_RETENTION_BYTES = 50L * 1024L * 1024L

        val DEFAULT_RETENTION_POLICY: BoundedFileRetentionPolicy = BoundedFileRetentionPolicy(
            maxFiles = DEFAULT_MAX_RETENTION_FILES,
            maxTotalBytes = DEFAULT_MAX_RETENTION_BYTES,
        )

        private fun isManagedDiagnosticExportZip(file: File): Boolean =
            file.isFile &&
                file.name.startsWith(DIAGNOSTIC_EXPORT_ZIP_PREFIX) &&
                file.name.endsWith(DIAGNOSTIC_EXPORT_ZIP_SUFFIX)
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

/**
 * MediaStore abstraction for [PlatformAndroidTvDocumentsWriter], injectable for JVM host tests.
 */
internal interface AndroidTvMediaStoreClient {
    val relativeDocumentsPath: String
    fun insertPendingZip(fileName: String): Any?
    fun openOutputStream(handle: Any): OutputStream?
    fun markNotPending(handle: Any): Int
    fun delete(handle: Any): Int
}

private class ContentResolverMediaStoreClient(
    private val appContext: Context,
) : AndroidTvMediaStoreClient {
    override val relativeDocumentsPath: String =
        "${Environment.DIRECTORY_DOCUMENTS}/$ANDROID_TV_DOCUMENTS_SUBDIR"

    override fun insertPendingZip(fileName: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDocumentsPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val collection = MediaStore.Files.getContentUri("external")
        return appContext.contentResolver.insert(collection, values)
    }

    override fun openOutputStream(handle: Any): OutputStream? =
        appContext.contentResolver.openOutputStream(handle as Uri)

    override fun markNotPending(handle: Any): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        val complete = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }
        return appContext.contentResolver.update(handle as Uri, complete, null, null)
    }

    override fun delete(handle: Any): Int =
        appContext.contentResolver.delete(handle as Uri, null, null)
}

internal class PlatformAndroidTvDocumentsWriter internal constructor(
    private val mediaStoreClient: AndroidTvMediaStoreClient,
    private val fallbackDirectoryProvider: () -> File,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    private val onFailure: (String, Throwable) -> Unit = ::reportAndroidDiagnosticExportFailureToStderr,
) : AndroidTvDocumentsWriter {

    constructor(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
        onFailure: (String, Throwable) -> Unit = ::reportAndroidDiagnosticExportFailureToStderr,
    ) : this(
        mediaStoreClient = ContentResolverMediaStoreClient(context.applicationContext),
        fallbackDirectoryProvider = {
            val appContext = context.applicationContext
            appContext.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                ?.let { File(it, ANDROID_TV_DOCUMENTS_SUBDIR) }
                ?: File(appContext.filesDir, "exports")
        },
        sdkInt = sdkInt,
        onFailure = onFailure,
    )

    override fun writeToDocuments(stagedZipFile: File, fileName: String): String {
        if (sdkInt >= Build.VERSION_CODES.Q) {
            val mediaStorePath = writeViaMediaStore(stagedZipFile, fileName)
            if (mediaStorePath != null) {
                return mediaStorePath
            }
        }
        // API 24-28 (and API 29+ fallback when MediaStore is unavailable on restricted TV profiles):
        // write to app-specific external Documents directory, which requires NO WRITE_EXTERNAL_STORAGE permission.
        val externalDocsDir = fallbackDirectoryProvider()
        if (!externalDocsDir.isDirectory && !externalDocsDir.mkdirs() && !externalDocsDir.isDirectory) {
            throw DiagnosticExportDirectoryException("Cannot create TV Documents export directory")
        }
        val targetFile = resolveUniqueZipFile(externalDocsDir, fileName)
        stagedZipFile.copyTo(targetFile, overwrite = true)
        return targetFile.absolutePath
    }

    internal fun writeViaMediaStore(stagedZipFile: File, fileName: String): String? {
        val handle = try {
            mediaStoreClient.insertPendingZip(fileName)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            onFailure("Failed to insert MediaStore entry for $fileName", error)
            return null
        }
        if (handle == null) {
            onFailure(
                "MediaStore insert returned null for $fileName",
                IllegalStateException("MediaStore insert returned null for $fileName"),
            )
            return null
        }

        var completed = false
        try {
            val outputStream = mediaStoreClient.openOutputStream(handle)
            if (outputStream == null) {
                onFailure(
                    "MediaStore openOutputStream returned null for $fileName",
                    IllegalStateException("MediaStore openOutputStream returned null for $fileName"),
                )
                return null
            }
            outputStream.use { out ->
                stagedZipFile.inputStream().use { input ->
                    input.copyTo(out)
                }
            }
            mediaStoreClient.markNotPending(handle)
            completed = true
            return "${mediaStoreClient.relativeDocumentsPath}/$fileName"
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            onFailure("Failed to write diagnostic bundle via MediaStore for $fileName", error)
            return null
        } finally {
            if (!completed) {
                try {
                    mediaStoreClient.delete(handle)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (deleteError: Throwable) {
                    onFailure("Failed to delete pending MediaStore entry for $fileName", deleteError)
                }
            }
        }
    }
}

private fun reportAndroidDiagnosticExportFailureToStderr(message: String, error: Throwable) {
    reportDiagnosticStorageFailureToStderr("AndroidDiagnosticExport", message, error)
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

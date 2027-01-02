package me.paxton.yanamix.platform.api.diagnostics

import java.io.File
import kotlinx.coroutines.CancellationException
import me.paxton.yanamix.platform.api.logging.reportDiagnosticStorageFailureToStderr

/**
 * Bounded file-count and total-byte retention limits enforced by [BoundedFileRetention.prune].
 *
 * Zero limits (`0`) are permitted so callers can also purge stale temporary artifacts through the
 * same failure-reporting and protected-file pipeline.
 */
data class BoundedFileRetentionPolicy(
    val maxFiles: Int,
    val maxTotalBytes: Long,
) {
    init {
        require(maxFiles >= 0) { "maxFiles must be non-negative, got $maxFiles" }
        require(maxTotalBytes >= 0L) { "maxTotalBytes must be non-negative, got $maxTotalBytes" }
    }
}

/**
 * Outcome of a single [BoundedFileRetention.prune] pass.
 */
data class BoundedFileRetentionResult(
    val remainingFiles: Int,
    val remainingBytes: Long,
    val deletedFiles: Int,
    val failedDeletions: Int,
)

/**
 * Shared bounded file-retention helper for diagnostic logs and staged export artifacts.
 *
 * Enumerates regular files in a directory that satisfy `matches`, orders them oldest-first,
 * and deletes candidates until both [BoundedFileRetentionPolicy.maxFiles] and
 * [BoundedFileRetentionPolicy.maxTotalBytes] are satisfied. Unmatched files, subdirectories,
 * and an optional `protectedFile` (such as an actively written log or newly shared ZIP) are
 * never deleted. Deletion failures are reported explicitly through `onFailure`.
 */
object BoundedFileRetention {
    val OLDEST_FIRST_COMPARATOR: Comparator<File> = compareBy<File>(
        { it.lastModified() },
        { it.name },
    )

    fun prune(
        directory: File,
        policy: BoundedFileRetentionPolicy,
        matches: (File) -> Boolean,
        protectedFile: File? = null,
        comparator: Comparator<File> = OLDEST_FIRST_COMPARATOR,
        deleteFile: (File) -> Boolean = { file -> file.delete() || !file.exists() },
        onFailure: (String, Throwable) -> Unit = { message, error ->
            reportDiagnosticStorageFailureToStderr("BoundedFileRetention", message, error)
        },
    ): BoundedFileRetentionResult {
        try {
            if (!directory.isDirectory) {
                return BoundedFileRetentionResult(
                    remainingFiles = 0,
                    remainingBytes = 0L,
                    deletedFiles = 0,
                    failedDeletions = 0,
                )
            }
            val managedFiles = directory.listFiles()
                ?.filter { file -> file.isFile && matches(file) }
                ?.sortedWith(comparator)
                ?: return BoundedFileRetentionResult(
                    remainingFiles = 0,
                    remainingBytes = 0L,
                    deletedFiles = 0,
                    failedDeletions = 0,
                )

            var remainingFiles = managedFiles.size
            var remainingBytes = managedFiles.sumOf { it.length().coerceAtLeast(0L) }
            var deletedFiles = 0
            var failedDeletions = 0
            val protectedAbsolute = protectedFile?.absoluteFile

            for (candidate in managedFiles) {
                if (remainingFiles <= policy.maxFiles && remainingBytes <= policy.maxTotalBytes) {
                    break
                }
                if (protectedAbsolute != null && candidate.absoluteFile == protectedAbsolute) {
                    continue
                }
                val candidateBytes = candidate.length().coerceAtLeast(0L)
                val deleted = try {
                    deleteFile(candidate)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    failedDeletions += 1
                    onFailure("Failed to delete expired file: ${candidate.absolutePath}", error)
                    continue
                }
                if (deleted) {
                    remainingFiles -= 1
                    remainingBytes = (remainingBytes - candidateBytes).coerceAtLeast(0L)
                    deletedFiles += 1
                } else {
                    failedDeletions += 1
                    onFailure(
                        "Failed to delete expired file: ${candidate.absolutePath}",
                        IllegalStateException("failed to delete expired file: ${candidate.name}"),
                    )
                }
            }

            return BoundedFileRetentionResult(
                remainingFiles = remainingFiles,
                remainingBytes = remainingBytes,
                deletedFiles = deletedFiles,
                failedDeletions = failedDeletions,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            onFailure("Failed to prune retained files in ${directory.absolutePath}", error)
            return BoundedFileRetentionResult(
                remainingFiles = 0,
                remainingBytes = 0L,
                deletedFiles = 0,
                failedDeletions = 0,
            )
        }
    }
}

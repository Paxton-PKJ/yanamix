package me.paxton.yanamix.platform.api.file

import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.CopyOption
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel

/**
 * Atomically replaces [target] by staging content into a unique temporary file in the same parent
 * directory, flushing and syncing with [FileChannel.force] (`true`), and moving it into place.
 *
 * Staging in the target's parent directory keeps source and destination on the same filesystem
 * volume so `Files.move` performs a same-volume rename instead of a cross-volume copy.
 *
 * ## Windows NTFS transient target-lock retry
 * On Windows NTFS, `MoveFileEx(..., MOVEFILE_REPLACE_EXISTING)` can transiently fail with
 * `ERROR_ACCESS_DENIED` ([AccessDeniedException]) or `ERROR_SHARING_VIOLATION` /
 * `ERROR_LOCK_VIOLATION` ([FileSystemException]) when antivirus, Windows Search indexer, or a
 * concurrent reader briefly holds a handle on the target file. To avoid surfacing spurious write
 * failures while still failing promptly on real permission errors, retries are bounded to
 * [retryDelaysMs] (default: 4 retries totaling 185 ms) and only enabled when [isWindows] is `true`.
 * The normal success path performs zero sleeps or retries.
 */
class AtomicFileWriter(
    private val createTempFile: (parentDir: Path, prefix: String, suffix: String) -> Path = Files::createTempFile,
    private val writeAndSync: (tempPath: Path, write: (OutputStream) -> Unit) -> Unit = ::defaultWriteAndSync,
    private val moveFile: (source: Path, target: Path, options: Array<out CopyOption>) -> Path = { source, target, options ->
        Files.move(source, target, *options)
    },
    private val sleep: (millis: Long) -> Unit = Thread::sleep,
    private val isWindows: Boolean = isWindowsOs(),
    private val retryDelaysMs: LongArray = DEFAULT_WINDOWS_MOVE_RETRY_DELAYS_MS,
    private val logger: AppLogger? = null,
) {
    fun write(target: File, write: (OutputStream) -> Unit) {
        val targetPath = target.absoluteFile.toPath().normalize()
        val parentDir = targetPath.parent
            ?: throw IOException("Target path has no parent directory: $targetPath")
        if (!Files.isDirectory(parentDir)) {
            Files.createDirectories(parentDir)
        }
        val fileName = targetPath.fileName?.toString().orEmpty().ifEmpty { "file" }
        val tempPath = createTempFile(parentDir, ".$fileName.", ".tmp")
        var moved = false
        var primaryFailure: Throwable? = null
        try {
            writeAndSync(tempPath, write)
            moveWithFallbackAndRetry(tempPath, targetPath)
            moved = true
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tempPath)
                } catch (cleanupFailure: Throwable) {
                    if (primaryFailure != null) {
                        primaryFailure.addSuppressed(cleanupFailure)
                    } else {
                        logger?.log(
                            level = LogLevel.Warning,
                            tag = "AtomicFileWriter",
                            message = "Could not delete temporary file ${tempPath.toAbsolutePath()}: ${cleanupFailure.message}",
                            cause = cleanupFailure,
                        )
                    }
                }
            }
        }
    }

    fun writeBytes(target: File, bytes: ByteArray) {
        write(target) { output ->
            output.write(bytes)
        }
    }

    /**
     * Moves an existing [source] file or directory to [target] on the same volume using
     * [moveWithFallbackAndRetry], without rewriting content or calling [FileChannel.force].
     */
    fun move(source: File, target: File) {
        val sourcePath = source.absoluteFile.toPath().normalize()
        val targetPath = target.absoluteFile.toPath().normalize()
        val parentDir = targetPath.parent
            ?: throw IOException("Target path has no parent directory: $targetPath")
        if (!Files.isDirectory(parentDir)) {
            Files.createDirectories(parentDir)
        }
        moveWithFallbackAndRetry(sourcePath, targetPath)
    }

    private fun moveWithFallbackAndRetry(tempPath: Path, targetPath: Path) {
        var useAtomicMove = true
        var attempt = 0
        while (true) {
            try {
                val options: Array<CopyOption> = if (useAtomicMove) {
                    arrayOf(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } else {
                    arrayOf(StandardCopyOption.REPLACE_EXISTING)
                }
                moveFile(tempPath, targetPath, options)
                return
            } catch (_: AtomicMoveNotSupportedException) {
                if (!useAtomicMove) {
                    throw IOException("Non-atomic move unexpectedly threw AtomicMoveNotSupportedException")
                }
                useAtomicMove = false
            } catch (error: IOException) {
                if (!isTransientWindowsMoveLockFailure(error, isWindows) || attempt >= retryDelaysMs.size) {
                    throw error
                }
                val delayMs = retryDelaysMs[attempt++]
                try {
                    sleep(delayMs)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    error.addSuppressed(interrupted)
                    throw error
                }
            }
        }
    }

    companion object {
        /**
         * Bounded backoff schedule (10 ms, 25 ms, 50 ms, 100 ms; 185 ms max total wait) for
         * transient Windows NTFS target-lock errors during `Files.move`.
         */
        val DEFAULT_WINDOWS_MOVE_RETRY_DELAYS_MS: LongArray = longArrayOf(10L, 25L, 50L, 100L)

        val Default: AtomicFileWriter = AtomicFileWriter()
    }
}

fun writeFileAtomically(target: File, write: (OutputStream) -> Unit) {
    AtomicFileWriter.Default.write(target, write)
}

fun writeBytesAtomically(target: File, bytes: ByteArray) {
    AtomicFileWriter.Default.writeBytes(target, bytes)
}

private fun defaultWriteAndSync(tempPath: Path, write: (OutputStream) -> Unit) {
    FileChannel.open(
        tempPath,
        StandardOpenOption.WRITE,
        StandardOpenOption.TRUNCATE_EXISTING,
    ).use { channel ->
        val buffered = BufferedOutputStream(Channels.newOutputStream(channel))
        write(buffered)
        buffered.flush()
        channel.force(true)
    }
}

internal fun isTransientWindowsMoveLockFailure(
    error: IOException,
    isWindows: Boolean,
): Boolean {
    if (!isWindows) return false
    return when (error) {
        is AccessDeniedException -> true
        is NoSuchFileException,
        is FileAlreadyExistsException,
        is AtomicMoveNotSupportedException,
        is DirectoryNotEmptyException,
        is NotDirectoryException -> false
        is FileSystemException -> true
        else -> false
    }
}

private fun isWindowsOs(): Boolean =
    System.getProperty("os.name").orEmpty().lowercase().contains("win")

package me.paxton.yanamix.platform.api.file

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shared JVM file operations; each platform retains ownership of its directories and initialization. */
abstract class JvmAppFileSystem(
    private val atomicFileWriter: AtomicFileWriter = AtomicFileWriter.Default,
) : AppFileSystem {
    override suspend fun exists(file: FileRef): Boolean = withContext(Dispatchers.IO) {
        file.toFile().exists()
    }

    override suspend fun readBytes(file: FileRef): ByteArray = withContext(Dispatchers.IO) {
        file.toFile().readBytes()
    }

    override suspend fun writeBytes(file: FileRef, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val target = file.toFile()
        target.parentFile?.ensureDirectory()
        atomicFileWriter.writeBytes(target, bytes)
    }

    override suspend fun delete(file: FileRef) = withContext(Dispatchers.IO) {
        val target = file.toFile()
        if (target.exists()) {
            check(target.delete()) { "Failed to delete ${target.absolutePath}" }
        }
    }

    override suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef) = withContext(Dispatchers.IO) {
        val root = allowedRoot.toFile().canonicalFile
        val target = directory.toFile().canonicalFile
        check(target != root && target.toPath().startsWith(root.toPath())) {
            "Refusing to recursively delete ${target.absolutePath} outside ${root.absolutePath}"
        }
        if (target.exists()) {
            check(target.deleteRecursively()) { "Failed to recursively delete ${target.absolutePath}" }
        }
    }

    override suspend fun createDirectories(directory: FileRef) = withContext(Dispatchers.IO) {
        directory.toFile().ensureDirectory()
    }

    override suspend fun moveAtomically(source: FileRef, target: FileRef) = withContext(Dispatchers.IO) {
        val targetFile = target.toFile()
        targetFile.parentFile?.ensureDirectory()
        atomicFileWriter.move(source.toFile(), targetFile)
    }
}

private fun FileRef.toFile(): File = File(value)

private fun File.ensureDirectory() {
    if (isDirectory) return
    if (exists()) {
        check(isDirectory) { "Path is not a directory: $absolutePath" }
    }
    if (!mkdirs() && !isDirectory) {
        check(!exists()) { "Path is not a directory: $absolutePath" }
        error("Failed to create directory: $absolutePath")
    }
}

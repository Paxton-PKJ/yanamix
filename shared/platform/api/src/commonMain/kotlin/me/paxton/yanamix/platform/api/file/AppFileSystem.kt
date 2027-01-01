package me.paxton.yanamix.platform.api.file

interface AppFileSystem {
    val directories: AppDirectories

    suspend fun exists(file: FileRef): Boolean

    suspend fun readBytes(file: FileRef): ByteArray

    suspend fun writeBytes(file: FileRef, bytes: ByteArray)

    suspend fun delete(file: FileRef)

    /**
     * Recursively deletes [directory] only after resolving both paths and proving that the target is a
     * strict descendant of [allowedRoot]. Implementations must reject the root itself and every escaped path.
     */
    suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef)

    suspend fun createDirectories(directory: FileRef)

    /**
     * Moves [source] (file or directory) to [target] on the same filesystem volume, atomically
     * replacing [target] when supported by the underlying platform. Creates [target]'s parent
     * directory if needed.
     */
    suspend fun moveAtomically(source: FileRef, target: FileRef)
}

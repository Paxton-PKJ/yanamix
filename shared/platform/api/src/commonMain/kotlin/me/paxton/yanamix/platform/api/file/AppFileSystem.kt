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
}

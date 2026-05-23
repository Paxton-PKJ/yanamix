package me.paxton.yanamix.platform.api.file

interface AppFileSystem {
    val directories: AppDirectories

    suspend fun exists(file: FileRef): Boolean

    suspend fun readBytes(file: FileRef): ByteArray

    suspend fun writeBytes(file: FileRef, bytes: ByteArray)

    suspend fun delete(file: FileRef)

    suspend fun createDirectories(directory: FileRef)
}

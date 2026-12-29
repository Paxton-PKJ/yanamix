package me.paxton.yanamix.appshell

import me.paxton.yanamix.platform.api.file.AppDirectories
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

internal fun sqlDatabaseSizeBytes(
    fileSystem: FileSystem,
    directories: AppDirectories,
): Long = listOf(
    "yanamix_cache.db",
    "yanamix_cache.db-wal",
    "yanamix_cache.db-shm",
).sumOf { fileName ->
    fileSystem.metadataOrNull("${directories.database.value}/$fileName".toPath())?.size ?: 0L
}

internal fun directorySizeBytes(
    fileSystem: FileSystem,
    directory: Path?,
): Long {
    if (directory == null || !fileSystem.exists(directory)) return 0L
    return fileSystem.listRecursively(directory).sumOf { path ->
        val metadata = fileSystem.metadata(path)
        if (metadata.isRegularFile) metadata.size ?: error("Missing file size: $path") else 0L
    }
}

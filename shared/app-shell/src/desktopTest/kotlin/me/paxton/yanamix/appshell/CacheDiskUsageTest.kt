package me.paxton.yanamix.appshell

import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.FileRef
import okio.FileSystem
import okio.Path.Companion.toPath

class CacheDiskUsageTest {
    @Test
    fun sqlDatabaseMeasurementUsesPersistentDatabaseDirectory() {
        val root = createTempDirectory("yanamix-cache-usage")
        val cacheDirectory = Files.createDirectory(root.resolve("cache"))
        val databaseDirectory = Files.createDirectory(root.resolve("database"))
        Files.write(cacheDirectory.resolve("yanamix_cache.db"), ByteArray(99))
        Files.write(databaseDirectory.resolve("yanamix_cache.db"), ByteArray(3))
        Files.write(databaseDirectory.resolve("yanamix_cache.db-wal"), ByteArray(5))
        Files.write(databaseDirectory.resolve("yanamix_cache.db-shm"), ByteArray(7))
        val directories = AppDirectories(
            cache = FileRef(cacheDirectory.toString()),
            database = FileRef(databaseDirectory.toString()),
            settings = FileRef(root.resolve("settings").toString()),
            downloads = FileRef(root.resolve("downloads").toString()),
            fonts = FileRef(root.resolve("fonts").toString()),
            logs = FileRef(root.resolve("logs").toString()),
        )

        assertEquals(15L, sqlDatabaseSizeBytes(FileSystem.SYSTEM, directories))
    }

    @Test
    fun directoryMeasurementCountsNestedFilesAndExplicitlyAbsentLayers() {
        val root = createTempDirectory("yanamix-directory-usage")
        val directory = Files.createDirectories(root.resolve("nested/deeper"))
        Files.write(root.resolve("first.bin"), ByteArray(11))
        Files.write(directory.resolve("second.bin"), ByteArray(13))

        assertEquals(24L, directorySizeBytes(FileSystem.SYSTEM, root.toString().toPath()))
        assertEquals(0L, directorySizeBytes(FileSystem.SYSTEM, null))
    }
}

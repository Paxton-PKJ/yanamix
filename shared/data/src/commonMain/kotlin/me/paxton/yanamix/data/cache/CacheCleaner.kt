package me.paxton.yanamix.data.cache

import kotlinx.coroutines.CancellationException

interface CacheMaintenance {
    fun clearAll(): CacheClearResult

    fun measure(): CacheSizeMeasurement
}

enum class CacheComponent {
    SQL_DATABASE,
    IMAGE_MEMORY,
    IMAGE_DISK,
    IMAGE_FAILURE_STATE,
}

data class CacheClearResult(
    val clearedComponents: Set<CacheComponent>,
)

data class CacheSizeMeasurement(
    val sqlDatabaseBytes: Long,
    val imageDiskBytes: Long,
) {
    val totalBytes: Long = sqlDatabaseBytes + imageDiskBytes
}

class CacheClearException(
    val failures: Map<CacheComponent, Throwable>,
) : IllegalStateException(
    failures.entries.joinToString(
        prefix = "Cache clear failed: ",
        separator = "; ",
    ) { (component, error) -> "$component: ${error.message ?: error}" },
    failures.values.firstOrNull(),
)

class CacheCleaner(
    private val sqlCacheLifecycle: SqlCacheLifecycle,
    private val sqlCacheSizeBytes: () -> Long,
    private val imageDiskCacheSizeBytes: () -> Long,
    private val clearImageMemoryCache: () -> Unit,
    private val clearImageDiskCache: () -> Unit,
    private val clearFailedImageState: () -> Unit,
) : CacheMaintenance {
    override fun clearAll(): CacheClearResult {
        val cleared = mutableSetOf<CacheComponent>()
        val failures = linkedMapOf<CacheComponent, Throwable>()

        fun clear(component: CacheComponent, operation: () -> Unit) {
            try {
                operation()
                cleared += component
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                failures[component] = error
            }
        }

        clear(CacheComponent.SQL_DATABASE, sqlCacheLifecycle::clearAll)
        clear(CacheComponent.IMAGE_MEMORY, clearImageMemoryCache)
        clear(CacheComponent.IMAGE_DISK, clearImageDiskCache)
        clear(CacheComponent.IMAGE_FAILURE_STATE, clearFailedImageState)

        if (failures.isNotEmpty()) throw CacheClearException(failures)
        return CacheClearResult(clearedComponents = cleared.toSet())
    }

    override fun measure(): CacheSizeMeasurement = CacheSizeMeasurement(
        sqlDatabaseBytes = sqlCacheSizeBytes(),
        imageDiskBytes = imageDiskCacheSizeBytes(),
    )
}

package me.paxton.yanamix.data.cache

import kotlinx.coroutines.CancellationException

class CacheCleaner(
    private val sqlCacheLifecycle: SqlCacheLifecycle,
    private val sqlCacheSizeBytes: suspend () -> Long,
    private val imageDiskCacheSizeBytes: suspend () -> Long,
    private val playerDiskCacheSizeBytes: suspend () -> Long,
    private val serverCardDetailsCacheSizeBytes: suspend () -> Long,
    private val danmakuFontSizeBytes: suspend () -> Long,
    private val iconPackSizeBytes: suspend () -> Long,
    private val clearImageMemoryCache: () -> Unit,
    private val clearImageDiskCache: () -> Unit,
    private val clearFailedImageState: () -> Unit,
) : CacheMaintenance {
    override suspend fun clearAll(): CacheClearResult {
        val cleared = mutableSetOf<CacheComponent>()
        val failures = linkedMapOf<CacheComponent, Throwable>()

        suspend fun clear(component: CacheComponent, operation: suspend () -> Unit) {
            try {
                operation()
                cleared += component
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                failures[component] = error
            }
        }

        clear(CacheComponent.SQL_DATABASE) { sqlCacheLifecycle.clearAll() }
        clear(CacheComponent.IMAGE_MEMORY) { clearImageMemoryCache() }
        clear(CacheComponent.IMAGE_DISK) { clearImageDiskCache() }
        clear(CacheComponent.IMAGE_FAILURE_STATE) { clearFailedImageState() }

        if (failures.isNotEmpty()) throw CacheClearException(failures)
        return CacheClearResult(clearedComponents = cleared.toSet())
    }

    override suspend fun measure(): CacheSizeMeasurement = CacheSizeMeasurement(
        clearable = ClearableCacheSizeMeasurement(
            sqlDatabaseBytes = sqlCacheSizeBytes(),
            imageDiskBytes = imageDiskCacheSizeBytes(),
            playerDiskBytes = playerDiskCacheSizeBytes(),
            serverCardDetailsBytes = serverCardDetailsCacheSizeBytes(),
        ),
        userContent = UserContentSizeMeasurement(
            danmakuFontBytes = danmakuFontSizeBytes(),
            iconPackBytes = iconPackSizeBytes(),
        ),
    )
}

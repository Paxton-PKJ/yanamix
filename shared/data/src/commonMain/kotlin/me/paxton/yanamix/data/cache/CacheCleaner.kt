package me.paxton.yanamix.data.cache

import kotlinx.coroutines.CancellationException

interface CacheMaintenance {
    /**
     * 清空全部可清理缓存。**是挂起函数**：SQL 数据库那一部分在一个事务里删掉十几张表，
     * 必须能离开调用方线程（ADR-0051 v1.2）。调用方 `SettingsStateHolder.clearCache` 本来就在
     * `withContext(ioDispatcher)` 内调用它，故签名变化不改变界面语义。
     */
    suspend fun clearAll(): CacheClearResult

    suspend fun measure(): CacheSizeMeasurement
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
    val clearable: ClearableCacheSizeMeasurement,
    val userContent: UserContentSizeMeasurement,
) {
    val totalBytes: Long = clearable.totalBytes + userContent.totalBytes

    companion object {
        val Empty = CacheSizeMeasurement(
            clearable = ClearableCacheSizeMeasurement(
                sqlDatabaseBytes = 0L,
                imageDiskBytes = 0L,
                playerDiskBytes = 0L,
                serverCardDetailsBytes = 0L,
            ),
            userContent = UserContentSizeMeasurement(
                danmakuFontBytes = 0L,
                iconPackBytes = 0L,
            ),
        )
    }
}

data class ClearableCacheSizeMeasurement(
    val sqlDatabaseBytes: Long,
    val imageDiskBytes: Long,
    val playerDiskBytes: Long,
    val serverCardDetailsBytes: Long,
) {
    val totalBytes: Long = sqlDatabaseBytes + imageDiskBytes + playerDiskBytes + serverCardDetailsBytes
    val currentClearActionBytes: Long = sqlDatabaseBytes + imageDiskBytes
}

data class UserContentSizeMeasurement(
    val danmakuFontBytes: Long,
    val iconPackBytes: Long,
) {
    val totalBytes: Long = danmakuFontBytes + iconPackBytes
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

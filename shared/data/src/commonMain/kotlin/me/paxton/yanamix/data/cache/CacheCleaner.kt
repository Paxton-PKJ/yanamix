package me.paxton.yanamix.data.cache

class CacheCleaner(
    private val sqlCache: YanamixCache,
    private val imageCacheSizeBytes: () -> Long,
    private val clearImageCache: () -> Unit,
) {
    fun clearAll() {
        sqlCache.transaction {
            sqlCache.cachedLibraryQueries.deleteAll()
            sqlCache.cachedGenreQueries.deleteAll()
            sqlCache.cachedMediaItemQueries.deleteAll()
            sqlCache.cachedMediaImageQueries.deleteAll()
            sqlCache.cachedQueryResultQueries.deleteAll()
            sqlCache.cacheMetadataQueries.deleteAll()
            sqlCache.itemLibraryAttributionQueries.deleteAll()
        }
        clearImageCache()
    }

    fun totalSizeBytes(): Long {
        val imageCacheSize = imageCacheSizeBytes()
        val dbRecordCount = sqlCache.cachedMediaItemQueries.countAll().executeAsOne() +
            sqlCache.cachedMediaImageQueries.countAll().executeAsOne() +
            sqlCache.cachedLibraryQueries.countAll().executeAsOne() +
            sqlCache.cachedGenreQueries.countAll().executeAsOne()
        val estimatedDbSize = dbRecordCount * 200L
        return imageCacheSize + estimatedDbSize
    }
}

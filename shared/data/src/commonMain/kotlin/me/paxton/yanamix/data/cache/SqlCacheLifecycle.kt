package me.paxton.yanamix.data.cache

import me.paxton.yanamix.domain.id.ServerId

/** Owns SQLDelight cache-table lifecycle without touching account, token, server, or settings data. */
class SqlCacheLifecycle(
    private val sqlCache: YanamixCache,
) {
    fun invalidateServer(serverId: ServerId) {
        sqlCache.transaction {
            sqlCache.cachedLibraryQueries.deleteByServer(serverId.value)
            sqlCache.cachedGenreQueries.deleteByServer(serverId.value)
            sqlCache.cachedMediaItemQueries.deleteByServer(serverId.value)
            sqlCache.cachedMediaImageQueries.deleteByServer(serverId.value)
            sqlCache.cachedQueryResultQueries.deleteByServer(serverId.value)
            sqlCache.cacheMetadataQueries.deleteByServer(serverId.value)
            sqlCache.itemLibraryAttributionQueries.deleteByServer(serverId.value)
        }
    }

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
    }
}

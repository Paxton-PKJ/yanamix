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
            // 详情快照（ADR-0056）。**必须在此清**：它不被任何查询快照引用，故不参与 ADR-0045 §3 的
            // reference-safe cleanup；漏掉这一行，退出服务器后 payload 里的观看进度 / 收藏态会留在磁盘上。
            sqlCache.cachedMediaDetailQueries.deleteByServer(serverId.value)
            // 播放信息文件固有部分（ADR-0057）。同为「不被查询快照引用」的表，必须在此显式清。
            sqlCache.cachedPlaybackTracksQueries.deleteByServer(serverId.value)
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
            // 详情快照（ADR-0056）。同 invalidateServer：不参与引用清理，必须在此显式清空。
            sqlCache.cachedMediaDetailQueries.deleteAll()
            sqlCache.cachedPlaybackTracksQueries.deleteAll()
        }
    }
}

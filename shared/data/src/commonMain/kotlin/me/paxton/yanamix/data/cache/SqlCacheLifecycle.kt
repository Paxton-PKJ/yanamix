package me.paxton.yanamix.data.cache

import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

/** Owns SQLDelight cache-table lifecycle without touching account, token, server, or settings data. */
class SqlCacheLifecycle(
    private val sqlCache: YanamixCache,
) {
    fun invalidateServer(serverId: ServerId) {
        sqlCache.transaction {
            sqlCache.cachedLibraryQueries.deleteByServer(serverId.value)
            sqlCache.cachedGenreQueries.deleteByServer(serverId.value)
            sqlCache.cachedMediaItemQueries.deleteByServer(serverId.value)
            sqlCache.cachedMediaItemContributionQueries.deleteByServer(serverId.value)
            sqlCache.cachedMediaUserStateQueries.deleteByServer(serverId.value)
            sqlCache.cachedMediaImageQueries.deleteByServer(serverId.value)
            sqlCache.cachedQueryResultQueries.deleteByServer(serverId.value)
            sqlCache.cacheMetadataQueries.deleteByServer(serverId.value)
            sqlCache.itemLibraryAttributionQueries.deleteByServer(serverId.value)
            // 详情快照（ADR-0056）。**必须在此清**：它不被任何查询快照引用，故不参与 ADR-0045 §3 的
            // reference-safe cleanup；漏掉这一行，退出服务器后 payload 里的观看进度 / 收藏态会留在磁盘上。
            sqlCache.cachedMediaDetailQueries.deleteByServer(serverId.value)
            // 播放信息文件固有部分（ADR-0057）。同为「不被查询快照引用」的表，必须在此显式清。
            sqlCache.cachedPlaybackTracksQueries.deleteByServer(serverId.value)
            // 人物详情与人物列表快照（ADR-0059）。同类：人物列表的成员在 blob 里、不进
            // CachedQueryResult，故两张表都不参与引用清理，漏了就是退出服务器后人物简介 /
            // 头像 URL 留在磁盘上。
            sqlCache.cachedPersonDetailQueries.deleteByServer(serverId.value)
            sqlCache.cachedPersonListQueries.deleteByServer(serverId.value)
            sqlCache.cachedMediaItemContributionQueries.deleteUnreferencedCommits()
        }
    }

    fun invalidateUser(serverId: ServerId, userId: UserId) {
        sqlCache.transaction {
            sqlCache.cachedLibraryQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cachedGenreQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cachedMediaItemQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cachedMediaItemContributionQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cachedMediaUserStateQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cachedMediaImageQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cachedQueryResultQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cacheMetadataQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.itemLibraryAttributionQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cachedMediaDetailQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cachedPlaybackTracksQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cachedPersonDetailQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cachedPersonListQueries.deleteByUser(serverId.value, userId.value)
            sqlCache.cachedMediaItemContributionQueries.deleteUnreferencedCommits()
        }
    }

    fun clearAll() {
        sqlCache.transaction {
            sqlCache.cachedLibraryQueries.deleteAll()
            sqlCache.cachedGenreQueries.deleteAll()
            sqlCache.cachedMediaItemQueries.deleteAll()
            sqlCache.cachedMediaItemContributionQueries.deleteAll()
            sqlCache.cachedMediaUserStateQueries.deleteAll()
            sqlCache.cachedMediaImageQueries.deleteAll()
            sqlCache.cachedQueryResultQueries.deleteAll()
            sqlCache.cacheMetadataQueries.deleteAll()
            sqlCache.itemLibraryAttributionQueries.deleteAll()
            // 详情快照（ADR-0056）。同 invalidateServer：不参与引用清理，必须在此显式清空。
            sqlCache.cachedMediaDetailQueries.deleteAll()
            sqlCache.cachedPlaybackTracksQueries.deleteAll()
            // 人物详情与人物列表快照（ADR-0059）。同上。
            sqlCache.cachedPersonDetailQueries.deleteAll()
            sqlCache.cachedPersonListQueries.deleteAll()
            sqlCache.cachedMediaItemContributionQueries.deleteAllCommits()
        }
    }
}

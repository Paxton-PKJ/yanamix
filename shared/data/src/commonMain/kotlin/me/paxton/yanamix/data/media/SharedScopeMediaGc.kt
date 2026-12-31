package me.paxton.yanamix.data.media

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.SqlDriver
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.MediaSummaryBatchSize
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

/**
 * 三张媒体材料表共享一次保护根集合。调用方必须已经持有目标写入的外层事务。
 * 本组件不接入DI，不负责image/commit GC，也不新增事务、线程切换或挂起点。
 * 异常必须穿过拥有者事务；调用方不得吞掉异常后继续提交部分结果。
 */
internal class SharedScopeMediaGc(driver: SqlDriver) : TransacterImpl(driver) {
    fun deleteUnreferencedMediaRows(
        scope: CacheScope,
        detailProtectedMediaIds: List<String> = emptyList(),
        timing: CacheCommitTiming? = null,
    ) {
        check(driver.currentTransaction() != null) {
            when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese -> "共享保护根清理必须在已有数据库事务内执行。"
                else -> "Shared-root cleanup requires an existing database transaction."
            }
        }
        val serverId = scope.serverId.value
        val userId = scope.userId.value
        execute(CREATE_ROOTS)
        executeFillDatabaseRoots(
            serverId = serverId,
            userId = userId,
            detailPayloadVersion = CachedMediaDetailPayload.VERSION,
            personDetailPayloadVersion = CachedPersonDetailPayload.VERSION,
        )
        if (detailProtectedMediaIds.isNotEmpty()) {
            // 仅保留给单元测试显式传入额外保护根时的按批兜底（每批不超过 MediaSummaryBatchSize = 900），
            // 生产路径已通过 FILL_DATABASE_ROOTS 直接在 SQLite 内 UNION CachedMediaDetailRef 与 CachedPersonDetailRef。
            // 只对已存在的相同 media_id 不插入；不使用通用 OR IGNORE 吞其他约束错误。
            detailProtectedMediaIds.distinct().chunked(MediaSummaryBatchSize).forEach { batch ->
                val placeholders = batch.joinToString(", ") { "(?)" }
                val sql = "WITH incoming(media_id) AS (VALUES $placeholders) " +
                    "INSERT INTO temp.YanamixScopeGcRoots(media_id) " +
                    "SELECT media_id FROM incoming " +
                    "WHERE NOT EXISTS (SELECT 1 FROM temp.YanamixScopeGcRoots WHERE media_id = incoming.media_id)"
                driver.execute(identifier = null, sql = sql, parameters = batch.size) {
                    batch.forEachIndexed { index, value -> bindString(index, value) }
                }.value
            }
        }
        timing.measureOrRun(CommitTimingPhase.GcContribution) {
            execute(DELETE_CONTRIBUTIONS, serverId, userId)
        }
        timing.measureOrRun(CommitTimingPhase.GcMediaItem) {
            execute(DELETE_ITEMS, serverId, userId)
        }
        timing.measureOrRun(CommitTimingPhase.GcUserState) {
            execute(DELETE_USER_STATE, serverId, userId)
        }
        // 不放finally：body失败时保留原异常；正常DROP失败同样传播给外层事务。
        execute(DROP_ROOTS)
        // 沿用SQLDelight的事务内去重/外层提交后通知；零删除也登记，和原生成查询一致。
        notifyQueries(NOTIFY_ID) { emit ->
            emit("CachedMediaItemContribution")
            emit("CachedMediaItem")
            emit("CachedMediaUserState")
        }
    }

    private fun executeFillDatabaseRoots(
        serverId: String,
        userId: String,
        detailPayloadVersion: Long,
        personDetailPayloadVersion: Long,
    ) {
        driver.execute(identifier = null, sql = FILL_DATABASE_ROOTS, parameters = 12) {
            bindString(0, serverId)
            bindString(1, userId)
            bindString(2, serverId)
            bindString(3, userId)
            bindString(4, serverId)
            bindString(5, userId)
            bindString(6, serverId)
            bindString(7, userId)
            bindLong(8, detailPayloadVersion)
            bindString(9, serverId)
            bindString(10, userId)
            bindLong(11, personDetailPayloadVersion)
        }.value
    }

    private fun execute(sql: String, vararg values: String) {
        // TEMP对象每次重建；identifier=null，不缓存绑定到旧TEMP schema的prepared statement。
        driver.execute(identifier = null, sql = sql, parameters = values.size) {
            values.forEachIndexed { index, value -> bindString(index, value) }
        }.value
    }

    private companion object {
        // "SharedScopeMediaGc.deleteUnreferencedMediaRows" 的稳定String.hashCode。
        // 主审已核对当前生成查询未使用该值；同一操作统一登记三表以复用事务去重。
        const val NOTIFY_ID = -2_086_202_141
        const val CREATE_ROOTS = "CREATE TEMP TABLE YanamixScopeGcRoots (media_id TEXT NOT NULL PRIMARY KEY) WITHOUT ROWID"
        val FILL_DATABASE_ROOTS = """
            INSERT INTO temp.YanamixScopeGcRoots(media_id)
            SELECT media_id FROM CachedQueryResult WHERE server_id = ? AND user_id = ?
            UNION
            SELECT media_id FROM CachedMediaLibraryMembership WHERE server_id = ? AND user_id = ?
            UNION
            SELECT entity_id FROM PendingOperation
            WHERE server_id = ? AND user_id = ? AND state IN ('Pending', 'InFlight')
            UNION
            SELECT ref_media_id FROM CachedMediaDetailRef
            WHERE server_id = ? AND user_id = ? AND payload_version = ?
            UNION
            SELECT ref_media_id FROM CachedPersonDetailRef
            WHERE server_id = ? AND user_id = ? AND payload_version = ? AND ref_kind IN ('Movie', 'Series')
        """.trimIndent()
        const val DELETE_CONTRIBUTIONS = "DELETE FROM CachedMediaItemContribution WHERE server_id = ? AND user_id = ? AND media_id NOT IN (SELECT media_id FROM temp.YanamixScopeGcRoots)"
        const val DELETE_ITEMS = "DELETE FROM CachedMediaItem WHERE server_id = ? AND user_id = ? AND media_id NOT IN (SELECT media_id FROM temp.YanamixScopeGcRoots)"
        const val DELETE_USER_STATE = "DELETE FROM CachedMediaUserState WHERE server_id = ? AND user_id = ? AND media_id NOT IN (SELECT media_id FROM temp.YanamixScopeGcRoots)"
        const val DROP_ROOTS = "DROP TABLE temp.YanamixScopeGcRoots"
    }
}

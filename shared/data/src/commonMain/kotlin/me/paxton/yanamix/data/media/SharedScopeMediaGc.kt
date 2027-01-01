package me.paxton.yanamix.data.media

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.SqlDriver
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.MediaSummaryBatchSize
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

internal data class ScopeMediaGcResult(
    val deletedContributions: Long,
    val deletedMediaItems: Long,
    val deletedUserStates: Long,
) {
    companion object {
        val Empty = ScopeMediaGcResult(0L, 0L, 0L)
    }
}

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
    ): ScopeMediaGcResult {
        requireTransaction()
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
        val deletedContributions = timing.measureOrRun(CommitTimingPhase.GcContribution) {
            execute(DELETE_CONTRIBUTIONS, serverId, userId)
        }
        val deletedMediaItems = timing.measureOrRun(CommitTimingPhase.GcMediaItem) {
            execute(DELETE_ITEMS, serverId, userId)
        }
        val deletedUserStates = timing.measureOrRun(CommitTimingPhase.GcUserState) {
            execute(DELETE_USER_STATE, serverId, userId)
        }
        // 不放finally：body失败时保留原异常；正常DROP失败同样传播给外层事务。
        execute(DROP_ROOTS)
        val result = ScopeMediaGcResult(
            deletedContributions = deletedContributions,
            deletedMediaItems = deletedMediaItems,
            deletedUserStates = deletedUserStates,
        )
        notifyDeletedTables(result)
        return result
    }

    /**
     * 候选集范围的三表清理路径：仅对 [candidateMediaIds] 按 [MediaSummaryBatchSize] 分批检查五张保护根表
     * （CachedQueryResult / CachedMediaLibraryMembership / PendingOperation / CachedMediaDetailRef /
     * CachedPersonDetailRef），不创建 TEMP 根表也不扫描全 scope。仅对实际删除至少一行的表发出通知。
     */
    fun deleteUnreferencedMediaRowsForCandidates(
        scope: CacheScope,
        candidateMediaIds: Collection<String>,
        detailProtectedMediaIds: Collection<String> = emptyList(),
        timing: CacheCommitTiming? = null,
    ): ScopeMediaGcResult {
        requireTransaction()
        val distinctCandidates = if (detailProtectedMediaIds.isEmpty()) {
            candidateMediaIds.distinct()
        } else {
            val protectedSet = detailProtectedMediaIds.toHashSet()
            candidateMediaIds.distinct().filterNot { it in protectedSet }
        }
        if (distinctCandidates.isEmpty()) return ScopeMediaGcResult.Empty

        val serverId = scope.serverId.value
        val userId = scope.userId.value
        val unreferenced = mutableListOf<String>()
        distinctCandidates.chunked(MediaSummaryBatchSize).forEach { batch ->
            val remaining = batch.toMutableSet()
            remaining.removeAll(selectProtectedQueryResults(serverId, userId, remaining))
            if (remaining.isEmpty()) return@forEach
            remaining.removeAll(selectProtectedMemberships(serverId, userId, remaining))
            if (remaining.isEmpty()) return@forEach
            remaining.removeAll(selectProtectedPendingOperations(serverId, userId, remaining))
            if (remaining.isEmpty()) return@forEach
            remaining.removeAll(
                selectProtectedMediaDetailRefs(serverId, userId, CachedMediaDetailPayload.VERSION, remaining),
            )
            if (remaining.isEmpty()) return@forEach
            remaining.removeAll(
                selectProtectedPersonDetailRefs(serverId, userId, CachedPersonDetailPayload.VERSION, remaining),
            )
            if (remaining.isNotEmpty()) {
                unreferenced.addAll(remaining)
            }
        }
        if (unreferenced.isEmpty()) return ScopeMediaGcResult.Empty

        var deletedContributions = 0L
        var deletedMediaItems = 0L
        var deletedUserStates = 0L
        timing.measureOrRun(CommitTimingPhase.GcContribution) {
            unreferenced.chunked(MediaSummaryBatchSize).forEach { batch ->
                deletedContributions += executeDeleteByMediaIds("CachedMediaItemContribution", serverId, userId, batch)
            }
        }
        timing.measureOrRun(CommitTimingPhase.GcMediaItem) {
            unreferenced.chunked(MediaSummaryBatchSize).forEach { batch ->
                deletedMediaItems += executeDeleteByMediaIds("CachedMediaItem", serverId, userId, batch)
            }
        }
        timing.measureOrRun(CommitTimingPhase.GcUserState) {
            unreferenced.chunked(MediaSummaryBatchSize).forEach { batch ->
                deletedUserStates += executeDeleteByMediaIds("CachedMediaUserState", serverId, userId, batch)
            }
        }
        val result = ScopeMediaGcResult(
            deletedContributions = deletedContributions,
            deletedMediaItems = deletedMediaItems,
            deletedUserStates = deletedUserStates,
        )
        notifyDeletedTables(result)
        return result
    }

    private fun requireTransaction() {
        check(driver.currentTransaction() != null) {
            when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese -> "共享保护根清理必须在已有数据库事务内执行。"
                else -> "Shared-root cleanup requires an existing database transaction."
            }
        }
    }

    private fun notifyDeletedTables(result: ScopeMediaGcResult) {
        if (result.deletedContributions > 0L) {
            notifyQueries(NOTIFY_CONTRIBUTIONS_ID) { emit ->
                emit("CachedMediaItemContribution")
            }
        }
        if (result.deletedMediaItems > 0L) {
            notifyQueries(NOTIFY_ITEMS_ID) { emit ->
                emit("CachedMediaItem")
            }
        }
        if (result.deletedUserStates > 0L) {
            notifyQueries(NOTIFY_USER_STATE_ID) { emit ->
                emit("CachedMediaUserState")
            }
        }
    }

    private fun selectProtectedQueryResults(
        serverId: String,
        userId: String,
        candidates: Collection<String>,
    ): Set<String> = queryStringSet(
        sql = "SELECT DISTINCT media_id FROM CachedQueryResult " +
            "WHERE server_id = ? AND user_id = ? AND media_id IN (${placeholders(candidates.size)})",
        parameters = 2 + candidates.size,
    ) {
        bindString(0, serverId)
        bindString(1, userId)
        candidates.forEachIndexed { index, mediaId -> bindString(2 + index, mediaId) }
    }

    private fun selectProtectedMemberships(
        serverId: String,
        userId: String,
        candidates: Collection<String>,
    ): Set<String> = queryStringSet(
        sql = "SELECT media_id FROM CachedMediaLibraryMembership " +
            "WHERE server_id = ? AND user_id = ? AND media_id IN (${placeholders(candidates.size)})",
        parameters = 2 + candidates.size,
    ) {
        bindString(0, serverId)
        bindString(1, userId)
        candidates.forEachIndexed { index, mediaId -> bindString(2 + index, mediaId) }
    }

    private fun selectProtectedPendingOperations(
        serverId: String,
        userId: String,
        candidates: Collection<String>,
    ): Set<String> = queryStringSet(
        sql = "SELECT DISTINCT entity_id FROM PendingOperation " +
            "WHERE server_id = ? AND user_id = ? AND state IN ('Pending', 'InFlight') " +
            "AND entity_id IN (${placeholders(candidates.size)})",
        parameters = 2 + candidates.size,
    ) {
        bindString(0, serverId)
        bindString(1, userId)
        candidates.forEachIndexed { index, mediaId -> bindString(2 + index, mediaId) }
    }

    private fun selectProtectedMediaDetailRefs(
        serverId: String,
        userId: String,
        payloadVersion: Long,
        candidates: Collection<String>,
    ): Set<String> = queryStringSet(
        sql = "SELECT DISTINCT ref_media_id FROM CachedMediaDetailRef " +
            "WHERE server_id = ? AND user_id = ? AND payload_version = ? " +
            "AND ref_media_id IN (${placeholders(candidates.size)})",
        parameters = 3 + candidates.size,
    ) {
        bindString(0, serverId)
        bindString(1, userId)
        bindLong(2, payloadVersion)
        candidates.forEachIndexed { index, mediaId -> bindString(3 + index, mediaId) }
    }

    private fun selectProtectedPersonDetailRefs(
        serverId: String,
        userId: String,
        payloadVersion: Long,
        candidates: Collection<String>,
    ): Set<String> = queryStringSet(
        sql = "SELECT DISTINCT ref_media_id FROM CachedPersonDetailRef " +
            "WHERE server_id = ? AND user_id = ? AND payload_version = ? " +
            "AND ref_kind IN ('Movie', 'Series') AND ref_media_id IN (${placeholders(candidates.size)})",
        parameters = 3 + candidates.size,
    ) {
        bindString(0, serverId)
        bindString(1, userId)
        bindLong(2, payloadVersion)
        candidates.forEachIndexed { index, mediaId -> bindString(3 + index, mediaId) }
    }

    private fun queryStringSet(
        sql: String,
        parameters: Int,
        binders: app.cash.sqldelight.db.SqlPreparedStatement.() -> Unit,
    ): Set<String> = driver.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            val result = hashSetOf<String>()
            while (cursor.next().value) {
                cursor.getString(0)?.let(result::add)
            }
            app.cash.sqldelight.db.QueryResult.Value(result)
        },
        parameters = parameters,
        binders = binders,
    ).value

    private fun executeDeleteByMediaIds(
        table: String,
        serverId: String,
        userId: String,
        mediaIds: List<String>,
    ): Long {
        val sql = "DELETE FROM $table WHERE server_id = ? AND user_id = ? AND media_id IN (${placeholders(mediaIds.size)})"
        return driver.execute(identifier = null, sql = sql, parameters = 2 + mediaIds.size) {
            bindString(0, serverId)
            bindString(1, userId)
            mediaIds.forEachIndexed { index, mediaId -> bindString(2 + index, mediaId) }
        }.value
    }

    private fun placeholders(count: Int): String = List(count) { "?" }.joinToString(", ")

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

    private fun execute(sql: String, vararg values: String): Long =
        // TEMP对象每次重建；identifier=null，不缓存绑定到旧TEMP schema的prepared statement。
        driver.execute(identifier = null, sql = sql, parameters = values.size) {
            values.forEachIndexed { index, value -> bindString(index, value) }
        }.value

    private companion object {
        // 每张表各自使用稳定的通知标识，确保同一外层事务内多次调用不会因共享 ID 而漏发某张表的通知。
        const val NOTIFY_CONTRIBUTIONS_ID = -2_086_202_141
        const val NOTIFY_ITEMS_ID = -2_086_202_140
        const val NOTIFY_USER_STATE_ID = -2_086_202_139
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

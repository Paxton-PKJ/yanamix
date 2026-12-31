package me.paxton.yanamix.data.media

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId

internal class LibraryAttributionResolver(
    private val datasource: MediaDatasource,
    private val sqlCacheLifecycle: SqlCacheLifecycle,
    private val commits: MediaCacheCommitPipeline,
    private val clock: () -> Long,
    private val storageContext: CoroutineContext,
    private val attributionResolveConcurrency: Int,
    private val readSession: suspend (ServerId) -> DatasourceAuthSession?,
) {
    private val cache = sqlCacheLifecycle.sqlCache

    private enum class AttributionWriteOutcome {
        Committed,
        RejectedBySession,
        RejectedByWriteEpoch,
    }

    // 条目归属缓存（ADR-0035）：itemId -> 顶层库 libraryId。
    // 主要来源——进库详情页 browse 整库 Series 的副产品批量写入（key 为 seriesId）。做去重写入：内容未变则不重复落库。
    internal suspend fun cacheItemLibraryAttribution(
        serverId: ServerId,
        entries: Map<MediaId, LibraryId>,
    ) {
        if (entries.isEmpty()) return
        withContext(storageContext) {
            // 归因写入是成功 browse/resolve 后的可选缓存副作用。若调用期间 session 已被清除，
            // 必须跳过而不能写入无用户作用域的行，业务数据结果本身仍保持成功。
            val session = readSession(serverId) ?: return@withContext
            val scope = CacheScope(serverId, session.user.id)
            val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(scope)
            writeItemLibraryAttribution(
                scope = scope,
                expectedFingerprint = session.fingerprint(),
                expectedWriteEpoch = writeEpoch,
                entries = entries,
            )
        }
    }

    // 解析条目所属顶层库（ADR-0035）：先查本地归属缓存，未命中再走数据源祖先链兜底，兜底结果写回缓存。
    // 无法解析时返回 Success(null)，由上层保留该条目（不误伤）。
    internal suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> = withStorageErrorMapping(storageContext) {
        val session = readSession(ref.serverId)
            ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        val scope = CacheScope(ref.serverId, session.user.id)
        val expectedFingerprint = session.fingerprint()
        val cached = cache.itemLibraryAttributionQueries
            .selectByServerAndItem(scope.serverId.value, scope.userId.value, ref.mediaId.value)
            .executeAsOneOrNull()
        if (cached != null) {
            return@withStorageErrorMapping DomainResult.Success(LibraryId(cached))
        }
        val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(scope)
        val result = datasource.resolveLibraryId(session, ref)
        if (readSession(ref.serverId)?.fingerprint() != expectedFingerprint) {
            return@withStorageErrorMapping supersededAttributionFailure()
        }
        when (result) {
            is DatasourceResult.Success -> {
                val libraryId = result.value
                if (libraryId != null) {
                    // 兜底解析成功且活跃会话未切换时才写回缓存，避免跨账号污染，后续该条目稳态零请求。
                    val writeOutcome = writeItemLibraryAttribution(scope, expectedFingerprint, writeEpoch, mapOf(ref.mediaId to libraryId))
                    if (writeOutcome == AttributionWriteOutcome.RejectedBySession) {
                        return@withStorageErrorMapping supersededAttributionFailure()
                    }
                }
                DomainResult.Success(libraryId)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // 批量解析条目所属顶层库（ADR-0035）：单次读会话 + 分块批量读本地归属缓存 + 仅对未命中条目做有界并发回源
    // + 单次写锁事务落库。单条语义与 [resolveItemLibraryId] 完全等价。
    internal suspend fun resolveItemLibraryIds(
        serverId: ServerId,
        itemIds: Set<MediaId>,
    ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
        if (itemIds.isEmpty()) return DomainResult.Success(emptyMap())
        return withStorageErrorMapping(storageContext) {
            val session = readSession(serverId)
                ?: return@withStorageErrorMapping unauthorized(serverId)
            val scope = CacheScope(serverId, session.user.id)
            val expectedFingerprint = session.fingerprint()
            val cachedById = LinkedHashMap<MediaId, LibraryId>()
            // 按 500 分块：SQLite 旧版本（Android < 3.32）单条语句绑定参数上限为 999，
            // 叠加 server_id/user_id 后 500 留足安全余量，且分块不截断、不改变语义。
            itemIds.map { it.value }.chunked(CachingMediaRepository.ATTRIBUTION_QUERY_CHUNK_SIZE).forEach { chunk ->
                cache.itemLibraryAttributionQueries
                    .selectLibraryIdByItemIds(scope.serverId.value, scope.userId.value, chunk)
                    .executeAsList()
                    .forEach { row -> cachedById[MediaId(row.item_id)] = LibraryId(row.library_id) }
            }

            val missedIds = ArrayList<MediaId>()
            for (itemId in itemIds) {
                if (itemId !in cachedById) {
                    missedIds += itemId
                }
            }

            val resolvedById = HashMap<MediaId, DomainResult<LibraryId?>>(missedIds.size)
            if (missedIds.isNotEmpty()) {
                val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(scope)
                val semaphore = Semaphore(attributionResolveConcurrency)
                val resolvedFromDatasource = coroutineScope {
                    missedIds.map { itemId ->
                        async {
                            semaphore.withPermit {
                                val ref = MediaRef(serverId, itemId)
                                val resolved = when (val dsResult = datasource.resolveLibraryId(session, ref)) {
                                    is DatasourceResult.Success -> DomainResult.Success(dsResult.value)
                                    is DatasourceResult.Failure -> DomainResult.Failure(dsResult.error.toDomainError())
                                }
                                itemId to resolved
                            }
                        }
                    }.awaitAll()
                }
                if (readSession(serverId)?.fingerprint() != expectedFingerprint) {
                    return@withStorageErrorMapping supersededAttributionFailure()
                }
                val toCache = LinkedHashMap<MediaId, LibraryId>()
                for ((itemId, resolved) in resolvedFromDatasource) {
                    resolvedById[itemId] = resolved
                    if (resolved is DomainResult.Success) {
                        val libraryId = resolved.value
                        if (libraryId != null) {
                            toCache[itemId] = libraryId
                        }
                    }
                }
                if (toCache.isNotEmpty()) {
                    val writeOutcome = writeItemLibraryAttribution(scope, expectedFingerprint, writeEpoch, toCache)
                    if (writeOutcome == AttributionWriteOutcome.RejectedBySession) {
                        return@withStorageErrorMapping supersededAttributionFailure()
                    }
                }
            }

            val results = LinkedHashMap<MediaId, DomainResult<LibraryId?>>(itemIds.size)
            for (itemId in itemIds) {
                val cached = cachedById[itemId]
                results[itemId] = if (cached != null) {
                    DomainResult.Success(cached)
                } else {
                    resolvedById.getValue(itemId)
                }
            }

            DomainResult.Success(results)
        }
    }

    private suspend fun writeItemLibraryAttribution(
        scope: CacheScope,
        expectedFingerprint: SessionFingerprint,
        expectedWriteEpoch: SqlCacheLifecycle.WriteEpoch,
        entries: Map<MediaId, LibraryId>,
    ): AttributionWriteOutcome {
        if (entries.isEmpty()) return AttributionWriteOutcome.Committed
        val now = clock()
        // CT.4：锁尝试的分类是固定常量；记录在进入取锁动作之前建好，日志在解锁之后才发。
        val writeLock = commits.beginCacheWriteLockAttempt(CacheWriteLockOperation.ItemLibraryAttribution)
        var outcome = AttributionWriteOutcome.RejectedBySession
        try {
            commits.runObservedCacheWriteLock(writeLock) {
                // 持锁后再次校验当前活跃会话指纹与缓存写代际，防止切号跨账号污染或清缓存后旧数据复活。
                if (readSession(scope.serverId)?.fingerprint() != expectedFingerprint) {
                    outcome = AttributionWriteOutcome.RejectedBySession
                    return@runObservedCacheWriteLock
                }
                if (!sqlCacheLifecycle.isCurrentWriteEpoch(scope, expectedWriteEpoch)) {
                    outcome = AttributionWriteOutcome.RejectedByWriteEpoch
                    return@runObservedCacheWriteLock
                }
                cache.transaction {
                    // 分批查询已有归属以去重（每批 <= 500 避开 SQLite 999 参数上限），单次事务内完成写入。
                    val existingByItemId = buildMap<String, String> {
                        entries.keys.map { it.value }.chunked(CachingMediaRepository.ATTRIBUTION_QUERY_CHUNK_SIZE).forEach { chunk ->
                            cache.itemLibraryAttributionQueries
                                .selectLibraryIdByItemIds(scope.serverId.value, scope.userId.value, chunk)
                                .executeAsList()
                                .forEach { row -> put(row.item_id, row.library_id) }
                        }
                    }
                    entries.forEach { (itemId, libraryId) ->
                        // 去重：已存在且归属未变，则跳过写入，避免无意义落库与缓存清理压力。
                        if (existingByItemId[itemId.value] == libraryId.value) return@forEach
                        cache.itemLibraryAttributionQueries.insertOrReplace(
                            server_id = scope.serverId.value,
                            user_id = scope.userId.value,
                            item_id = itemId.value,
                            library_id = libraryId.value,
                            cached_at_epoch_ms = now,
                        )
                    }
                }
                outcome = AttributionWriteOutcome.Committed
            }
        } finally {
            commits.emitCacheWriteLockAttempt(writeLock)
        }
        return outcome
    }

    private fun supersededAttributionFailure(): DomainResult.Failure = DomainResult.Failure(
        DomainError.ExternalFailure("Item library attribution result was superseded before commit.", superseded = true),
    )
}

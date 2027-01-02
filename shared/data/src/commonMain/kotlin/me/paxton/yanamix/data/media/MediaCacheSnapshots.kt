package me.paxton.yanamix.data.media

import me.paxton.yanamix.data.cache.CachedImageOwnerKind
import me.paxton.yanamix.data.cache.observeInBatches
import me.paxton.yanamix.data.cache.readEffectiveUserStates
import me.paxton.yanamix.data.cache.selectInBatches
import me.paxton.yanamix.data.cache.readMediaSummaries
import me.paxton.yanamix.data.cache.readMediaSummary
import me.paxton.yanamix.data.cache.toCachedMediaSummary
import me.paxton.yanamix.data.cache.withReadTransaction
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CachedMediaDetail
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedMediaItem
import me.paxton.yanamix.data.cache.CachedMediaUserState
import me.paxton.yanamix.data.cache.cachedQueryResult.SelectReactiveSnapshotByKey as CachedMediaListSnapshotRow
import me.paxton.yanamix.data.cache.CachedPersonDetail
import me.paxton.yanamix.data.cache.CachedPersonList
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonListPayload
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.MediaMembershipStore
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.resolveEffectiveWatchStatus
import me.paxton.yanamix.data.cache.toDomain
import me.paxton.yanamix.data.cache.selectEffectiveUserStates
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreId
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaSortField
import me.paxton.yanamix.domain.media.SortDirection
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.PersonSearchItem
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState

internal class MediaCacheSnapshots(
    private val sqlCacheLifecycle: SqlCacheLifecycle,
    private val storageContext: CoroutineContext,
) {
    private val cache = sqlCacheLifecycle.sqlCache
    private val json = cachedMediaJson
    private val decodedDetailCache = MutableStateFlow<Map<CacheScope, ScopeDecodedDetailCache>>(emptyMap())

    @OptIn(ExperimentalAtomicApi::class)
    private val watchHistoryDetailDecodeCount = AtomicInt(0)

    internal fun cachedDecodedDetailIdsForTest(scope: CacheScope): Set<String> =
        decodedDetailCache.value[scope]?.entries?.keys.orEmpty()

    @OptIn(ExperimentalAtomicApi::class)
    internal fun watchHistoryDetailDecodeCountForTest(): Int = watchHistoryDetailDecodeCount.load()

    @OptIn(ExperimentalAtomicApi::class)
    internal fun resetWatchHistoryDetailDecodeCountForTest() {
        watchHistoryDetailDecodeCount.store(0)
    }

    internal fun readCachedLibraries(scope: CacheScope, cacheKey: String): CacheRead<List<LibrarySummary>> {
        val rows = cache.cachedLibraryQueries.selectReactiveSnapshotByKey(
            cacheKey = cacheKey,
            serverId = scope.serverId.value,
            userId = scope.userId.value,
            mapper = ::CachedLibrarySnapshotRow,
        ).executeAsList()
        return readCachedLibraries(rows, scope)
    }

    internal fun observeCachedLibraries(
        scope: CacheScope,
        cacheKey: String,
    ): Flow<CacheRead<List<LibrarySummary>>> =
        cache.cachedLibraryQueries.selectReactiveSnapshotByKey(
            cacheKey = cacheKey,
            serverId = scope.serverId.value,
            userId = scope.userId.value,
            mapper = ::CachedLibrarySnapshotRow,
        ).asFlow()
            .mapToList(storageContext)
            .distinctUntilChanged()
            .map { rows -> readCachedLibraries(rows, scope) }

    private fun readCachedLibraries(
        rows: List<CachedLibrarySnapshotRow>,
        scope: CacheScope,
    ): CacheRead<List<LibrarySummary>> {
        if (rows.isEmpty()) return CacheRead.Miss
        val lastLoadedAtEpochMs = rows.first().lastLoadedAtEpochMs
        val libraryRows = rows.filter { it.libraryId != null }
        if (libraryRows.isEmpty()) return CacheRead.Hit(emptyList(), lastLoadedAtEpochMs)
        val libraryIds = libraryRows.map { requireNotNull(it.libraryId) }.distinct()
        val libraries = libraryIds.map { libraryId ->
            val groupedRows = libraryRows.filter { it.libraryId == libraryId }
            val first = groupedRows.first()
            val name = first.libraryName
                ?: return CacheRead.Corrupt("Cached library $libraryId has no name.")
            val supportedTypes = first.supportedTypes
                ?.split(",")
                ?.filter(String::isNotBlank)
                ?.map { raw -> MediaType.entries.firstOrNull { it.name == raw } ?: return CacheRead.Corrupt(
                    "Cached library $libraryId has an unparseable supported type.",
                ) }
                ?.toSet()
                ?: return CacheRead.Corrupt("Cached library $libraryId has no supported types.")
            val images = mutableListOf<MediaImage>()
            groupedRows.forEach { row ->
                val hasImage = row.imageUrl != null || row.imageFullSizeUrl != null || row.imageKind != null
                if (!hasImage) return@forEach
                val url = row.imageUrl
                    ?: return CacheRead.Corrupt("Cached library $libraryId has an incomplete image row.")
                val kind = MediaImageKind.entries.firstOrNull { it.name == row.imageKind }
                    ?: return CacheRead.Corrupt("Cached library $libraryId has an unparseable image kind.")
                images += MediaImage(url = url, fullSizeUrl = row.imageFullSizeUrl ?: url, kind = kind)
            }
            LibrarySummary(
                id = LibraryId(libraryId),
                serverId = scope.serverId,
                name = name,
                supportedTypes = supportedTypes,
                images = images,
            )
        }
        return CacheRead.Hit(libraries, lastLoadedAtEpochMs)
    }

    internal fun readCachedItems(scope: CacheScope, cacheKey: String): CacheRead<List<MediaItem>> =
        cache.withReadTransaction {
            val rows = cache.cachedQueryResultQueries.selectReactiveSnapshotByKey(
                cacheKey = cacheKey,
                serverId = scope.serverId.value,
                userId = scope.userId.value,
            ).executeAsList()
            readCachedItems(rows, scope, cacheKey)
        }

    internal fun observeCachedItems(scope: CacheScope, cacheKey: String): Flow<CacheRead<List<MediaItem>>> {
        val snapshot = cache.cachedQueryResultQueries.selectReactiveSnapshotByKey(
            cacheKey = cacheKey,
            serverId = scope.serverId.value,
            userId = scope.userId.value,
        )
        // 快照查询本身只依赖 CacheMetadata / CachedQueryResult / CachedMediaItem，不再为通知去
        // LEFT JOIN 图片与用户态表。这里用三个与业务表对应的触发查询登记全部表依赖，asFlow()
        // 仅作合并触发信号，再在 storageContext 上以单一只读快照事务原子重读整份列表。
        val images = cache.cachedMediaImageQueries.countAll()
        val effectiveUserStates = cache.cachedMediaUserStateQueries.selectEffectiveUserStates(
            serverId = scope.serverId.value,
            userId = scope.userId.value,
            mediaIds = emptyList(),
        )
        return combine(snapshot.asFlow(), images.asFlow(), effectiveUserStates.asFlow()) { _, _, _ -> Unit }
            .conflate()
            .map { withContext(storageContext) { readCachedItems(scope, cacheKey) } }
    }

    internal fun observeDerivedItems(
        scope: CacheScope,
        query: MediaQuery,
        cacheKey: String,
        kind: DerivedListKind,
    ): Flow<CacheRead<List<MediaItem>>> {
        if (query.libraryId != null || query.sort?.field == MediaSortField.CreatedAt || query.sort?.field == MediaSortField.UpdatedAt) {
            // MediaItem has no created/updated timestamp. Keep this query on the server-ordered
            // snapshot instead of silently replacing CreatedAt/UpdatedAt with title order.
            // P5p（ADR-0069 §4.10）：库标签由页面自带 ParentId 接口提供，成员表不再有库
            // 维度——带 libraryId 的查询与 CreatedAt/UpdatedAt 同形态退回服务器快照。
            return observeCachedItems(scope, cacheKey)
        }
        val idsQuery = cache.cachedMediaLibraryMembershipQueries
            .selectAllMediaIds(scope.serverId.value, scope.userId.value)
        // asFlow registers the query's table dependencies without executing it. The effective-state
        // query observes both confirmed state and PendingOperation; readDerivedItems owns the
        // atomic snapshot read inside withReadTransaction on storageContext.
        val memberAndUserChanges = combine(
            idsQuery.asFlow(),
            cache.cachedMediaUserStateQueries
                .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, emptyList()).asFlow(),
        ) { _, _ -> Unit }
        val changes = if (kind == DerivedListKind.WatchHistory) {
            combine(
                memberAndUserChanges,
                cache.cachedMediaDetailQueries.selectByScope(scope.serverId.value, scope.userId.value).asFlow(),
            ) { _, _ -> Unit }
        } else {
            memberAndUserChanges
        }
        return changes
            .conflate()
            .map {
                withContext(storageContext) {
                    readDerivedItems(
                        scope = scope,
                        query = query,
                        cacheKey = cacheKey,
                        kind = kind,
                    )
                }
            }
    }

    @OptIn(ExperimentalAtomicApi::class)
    internal fun readDerivedItems(
        scope: CacheScope,
        query: MediaQuery,
        cacheKey: String,
        kind: DerivedListKind,
    ): CacheRead<List<MediaItem>> {
        if (query.libraryId != null || query.sort?.field == MediaSortField.CreatedAt || query.sort?.field == MediaSortField.UpdatedAt) {
            // MediaItem has no created/updated timestamp. Keep this query on the server-ordered
            // snapshot instead of silently replacing CreatedAt/UpdatedAt with title order.
            // P5p（ADR-0069 §4.10）：库标签由页面自带 ParentId 接口提供，成员表不再有库
            // 维度——带 libraryId 的查询与 CreatedAt/UpdatedAt 同形态退回服务器快照。
            return readCachedItems(scope, cacheKey)
        }
        val readGeneration = sqlCacheLifecycle.currentReadGeneration(scope)
        return cache.withReadTransaction {
            val memberIds = cache.cachedMediaLibraryMembershipQueries
                .selectAllMediaIds(scope.serverId.value, scope.userId.value)
                .executeAsList()
                .map(::MediaId)
            readDerivedItemsInTransaction(scope, query, kind, memberIds, readGeneration)
        }
    }

    @OptIn(ExperimentalAtomicApi::class)
    private fun readDerivedItemsInTransaction(
        scope: CacheScope,
        query: MediaQuery,
        kind: DerivedListKind,
        memberIds: List<MediaId>,
        readGeneration: SqlCacheLifecycle.ReadGeneration,
    ): CacheRead<List<MediaItem>> {
        val lastLoadedAtEpochMs = derivedLastLoadedAt(scope)
        if (lastLoadedAtEpochMs == null) {
            if (kind == DerivedListKind.WatchHistory || readGeneration.isClearing) {
                evictScopeDecodedDetails(scope)
            } else {
                evictScopeDecodedDetailsIfStale(scope, readGeneration)
            }
            return CacheRead.Miss
        }
        if (memberIds.isEmpty()) {
            if (kind == DerivedListKind.WatchHistory) {
                evictScopeDecodedDetails(scope)
            } else {
                evictScopeDecodedDetailsIfStale(scope, readGeneration)
            }
            return CacheRead.Hit(emptyList(), lastLoadedAtEpochMs)
        }
        // P5n .2f-b：批量读摘要（`3⌈N/900⌉ + 3` 条语句），替代此前每个成员 3 条的逐条读。
        // 判定顺序仍按 memberIds 的原顺序遍历，故首个损坏/缺行的成员决定返回哪条 Corrupt——
        // 与逐条读时「读到第一个坏的就 return」逐字等价，reason 文本也不变。
        val summaries = cache.readMediaSummaries(scope, memberIds)
        val memberItems = memberIds.distinct().map { mediaId ->
            when (val read = summaries[mediaId] ?: CacheRead.Miss) {
                is CacheRead.Hit -> read.value
                is CacheRead.Corrupt -> return CacheRead.Corrupt(read.reason)
                CacheRead.Miss -> return CacheRead.Corrupt("Membership references missing media row: ${mediaId.value}")
            }
        }
        val candidates = memberItems.associateBy { it.ref }.toMutableMap()
        if (kind == DerivedListKind.WatchHistory) {
            val seriesById = memberItems.filter { it.type == MediaType.Series }.associateBy { it.ref.mediaId.value }
            if (seriesById.isEmpty()) {
                evictScopeDecodedDetails(scope)
            } else {
                // ADR-0069 §4.1: only already-opened series contribute episode context. Top-level
                // Movie/Series membership is not an episode enumeration, and detail owns this blob.
                val cachedScope = decodedDetailCache.value[scope]
                val reusableEntries = if (!readGeneration.isClearing && cachedScope?.generation == readGeneration) {
                    cachedScope.entries
                } else {
                    if (cachedScope != null) evictScopeDecodedDetails(scope)
                    emptyMap()
                }
                val seriesIds = seriesById.keys.sorted()
                val metadataRows = seriesIds.selectInBatches { batch ->
                    cache.cachedMediaDetailQueries
                        .selectMetadataByIds(scope.serverId.value, scope.userId.value, batch)
                        .executeAsList()
                }.sortedBy { it.media_id }

                val idsToFetch = mutableListOf<String>()
                var validMetadataCount = 0
                metadataRows.forEach { meta ->
                    if (meta.payload_version != CachedMediaDetailPayload.VERSION) return@forEach
                    validMetadataCount++
                    val cached = reusableEntries[meta.media_id]
                    if (cached == null ||
                        cached.payloadVersion != meta.payload_version ||
                        cached.cachedAtEpochMs != meta.cached_at_epoch_ms
                    ) {
                        idsToFetch += meta.media_id
                    }
                }

                val fetchedRowsById = if (idsToFetch.isEmpty()) {
                    emptyMap()
                } else {
                    idsToFetch.selectInBatches { batch ->
                        cache.cachedMediaDetailQueries
                            .selectByIds(scope.serverId.value, scope.userId.value, batch)
                            .executeAsList()
                    }.associateBy { it.media_id }
                }

                // 解码顺序按 media_id 升序（与 CachedMediaDetail 主键扫描序一致），故首个 Corrupt
                // 与全表扫描时逐字相同；未变化剧集直接复用内存解码结果，跳过 JSON 反序列化。
                val decodedByMediaId = LinkedHashMap<String, CacheRead.Hit<DecodedMediaDetail>>(validMetadataCount)
                val newlyDecoded = LinkedHashMap<String, CachedDecodedMediaDetail>(idsToFetch.size)
                metadataRows.forEach { meta ->
                    if (meta.payload_version != CachedMediaDetailPayload.VERSION) return@forEach
                    val cached = reusableEntries[meta.media_id]
                    if (cached != null &&
                        cached.payloadVersion == meta.payload_version &&
                        cached.cachedAtEpochMs == meta.cached_at_epoch_ms
                    ) {
                        decodedByMediaId[meta.media_id] = CacheRead.Hit(cached.decoded, cached.cachedAtEpochMs)
                        return@forEach
                    }
                    val series = seriesById.getValue(meta.media_id)
                    val row = fetchedRowsById[meta.media_id]
                    if (row != null && row.payload_version == CachedMediaDetailPayload.VERSION) {
                        watchHistoryDetailDecodeCount.fetchAndAdd(1)
                    }
                    when (val read = decodeCachedDetail(row, series.ref)) {
                        is CacheRead.Hit -> {
                            val fetchedRow = requireNotNull(row)
                            decodedByMediaId[meta.media_id] = read
                            newlyDecoded[meta.media_id] = CachedDecodedMediaDetail(
                                payloadVersion = fetchedRow.payload_version,
                                cachedAtEpochMs = fetchedRow.cached_at_epoch_ms,
                                decoded = read.value,
                            )
                        }
                        // An old payload version or concurrently removed row is unavailable context.
                        CacheRead.Miss -> Unit
                        is CacheRead.Corrupt -> return read
                    }
                }

                // 传给 toCacheRead 的是所有剧集用户态的**并集**。这不改变任何一份详情的还原结果：
                // CachedMediaDetailPayload.toDomain 只按 id 做键查（`userStates[mediaId.value]`、
                // `userStates[id]`），从不遍历该 map、也不看它的大小，故超集与精确集等价。
                val batchedUserStates = cache.readEffectiveUserStates(
                    scope, decodedByMediaId.values.flatMap { it.value.mediaIds },
                )
                metadataRows.forEach { meta ->
                    val series = seriesById.getValue(meta.media_id)
                    val decoded = decodedByMediaId[meta.media_id] ?: return@forEach
                    val detail = when (
                        val read = decoded.value.toCacheRead(
                            scope, series.ref, batchedUserStates, decoded.lastLoadedAtEpochMs,
                        )
                    ) {
                        is CacheRead.Hit -> read.value
                        CacheRead.Miss -> return CacheRead.Miss
                        is CacheRead.Corrupt -> return read
                    }
                    detail.episodes.forEach { episode ->
                        val ref = MediaRef(scope.serverId, episode.id)
                        // A canonical summary already present in membership keeps precedence.
                        candidates.getOrPut(ref) {
                            MediaItem(
                                ref = ref, title = episode.title, type = MediaType.Episode,
                                libraryId = series.libraryId, overview = episode.overview,
                                runtime = episode.runtime, images = episode.images,
                                watchedState = episode.watchedState, isFavorite = episode.isFavorite,
                                seriesRef = series.ref, seriesTitle = detail.title,
                                seasonNumber = episode.seasonNumber, episodeNumber = episode.episodeNumber,
                            )
                        }
                    }
                }

                val retainedMediaIds = decodedByMediaId.keys
                val needsPruning = cachedScope != null &&
                    (cachedScope.generation != readGeneration || cachedScope.entries.keys.any { it !in retainedMediaIds })
                val needsScopeInit = cachedScope == null && retainedMediaIds.isNotEmpty()
                if (newlyDecoded.isNotEmpty() || needsPruning || needsScopeInit) {
                    updateScopeDecodedDetails(
                        scope = scope,
                        readGeneration = readGeneration,
                        retainedMediaIds = retainedMediaIds,
                        newlyDecoded = newlyDecoded,
                    )
                }
            }
        }
        val allItems = candidates.values.toList()
        val nextEpisodes = if (kind == DerivedListKind.WatchHistory) {
            selectNextEpisodes(allItems)
        } else {
            emptySet()
        }
        val items = allItems.filter { item ->
            (query.mediaTypes.isEmpty() || item.type in query.mediaTypes) && when (kind) {
                DerivedListKind.Favorites -> item.isFavorite
                DerivedListKind.WatchHistory ->
                    item.hasResumeActivity() || item in nextEpisodes
            }
        }
        val sorted = items.sortedWith(derivedComparator(query))
        val page = sorted.drop(query.page.offset).let { values -> query.page.limit?.let(values::take) ?: values }
        return CacheRead.Hit(page, lastLoadedAtEpochMs)
    }

    private fun selectNextEpisodes(allItems: List<MediaItem>): Set<MediaItem> {
        val maxWatchedBySeries = HashMap<MediaRef, EpisodeOrderKey>()
        val unwatchedCandidatesBySeries = HashMap<MediaRef, MutableList<Pair<MediaItem, EpisodeOrderKey>>>()
        for (item in allItems) {
            if (item.type != MediaType.Episode) continue
            val seriesRef = item.seriesRef ?: continue
            val seasonNumber = item.seasonNumber
            if (seasonNumber != null && seasonNumber <= 0) continue
            val episodeNumber = item.episodeNumber ?: continue
            val orderKey = EpisodeOrderKey(seasonNumber ?: 0, episodeNumber)
            val status = item.watchedState?.status
            if (status == WatchStatus.Watched) {
                if (!item.hasResumeActivity()) {
                    val previous = maxWatchedBySeries[seriesRef]
                    if (previous == null || orderKey > previous) {
                        maxWatchedBySeries[seriesRef] = orderKey
                    }
                }
            } else {
                unwatchedCandidatesBySeries.getOrPut(seriesRef) { mutableListOf() }.add(item to orderKey)
            }
        }
        if (maxWatchedBySeries.isEmpty()) return emptySet()
        val nextEpisodes = HashSet<MediaItem>(maxWatchedBySeries.size)
        for ((seriesRef, maxWatchedKey) in maxWatchedBySeries) {
            val seriesCandidates = unwatchedCandidatesBySeries[seriesRef] ?: continue
            var bestItem: MediaItem? = null
            var bestKey: EpisodeOrderKey? = null
            for ((candidate, candidateKey) in seriesCandidates) {
                if (candidateKey <= maxWatchedKey) continue
                val currentBestKey = bestKey
                val isBetter = currentBestKey == null ||
                    candidateKey < currentBestKey ||
                    (candidateKey == currentBestKey && candidate.ref.mediaId.value < bestItem!!.ref.mediaId.value)
                if (isBetter) {
                    bestItem = candidate
                    bestKey = candidateKey
                }
            }
            if (bestItem != null) {
                nextEpisodes += bestItem
            }
        }
        return nextEpisodes
    }

    private fun evictScopeDecodedDetails(scope: CacheScope) {
        if (scope !in decodedDetailCache.value) return
        decodedDetailCache.update { current ->
            if (scope !in current) current else current - scope
        }
    }

    private fun evictScopeDecodedDetailsIfStale(
        scope: CacheScope,
        readGeneration: SqlCacheLifecycle.ReadGeneration,
    ) {
        val cachedScope = decodedDetailCache.value[scope] ?: return
        if (readGeneration.isClearing || cachedScope.generation != readGeneration) {
            evictScopeDecodedDetails(scope)
        }
    }

    private fun updateScopeDecodedDetails(
        scope: CacheScope,
        readGeneration: SqlCacheLifecycle.ReadGeneration,
        retainedMediaIds: Set<String>,
        newlyDecoded: Map<String, CachedDecodedMediaDetail>,
    ) {
        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
            evictScopeDecodedDetails(scope)
            return
        }
        decodedDetailCache.update { current ->
            val cleaned = LinkedHashMap<CacheScope, ScopeDecodedDetailCache>(current.size + 1)
            for ((existingScope, existingCache) in current) {
                if (existingScope == scope) continue
                if (sqlCacheLifecycle.isCurrentReadGeneration(existingScope, existingCache.generation)) {
                    cleaned[existingScope] = existingCache
                }
            }
            if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                return@update cleaned
            }
            if (retainedMediaIds.isEmpty()) {
                return@update cleaned
            }
            val existingScopeCache = current[scope]
            val merged = LinkedHashMap<String, CachedDecodedMediaDetail>(retainedMediaIds.size)
            if (existingScopeCache != null && existingScopeCache.generation == readGeneration) {
                for ((mediaId, entry) in existingScopeCache.entries) {
                    if (mediaId in retainedMediaIds) {
                        merged[mediaId] = entry
                    }
                }
            }
            for ((mediaId, entry) in newlyDecoded) {
                if (mediaId !in retainedMediaIds) continue
                val existing = merged[mediaId]
                if (existing == null ||
                    existing.payloadVersion != entry.payloadVersion ||
                    entry.cachedAtEpochMs >= existing.cachedAtEpochMs
                ) {
                    merged[mediaId] = entry
                }
            }
            if (merged.isNotEmpty()) {
                cleaned[scope] = ScopeDecodedDetailCache(generation = readGeneration, entries = merged)
            }
            cleaned
        }
    }

    private fun MediaItem.hasResumeActivity(): Boolean {
        val state = watchedState ?: return false
        val position = state.position?.position
        if (position != null) {
            // SetProgress deliberately does not rewrite watched_status (ADR-0068). Nonzero effective
            // position is resume activity; a later SetWatched clears it through the existing overlay.
            // An explicit zero or negative position is not resumable even if status is InProgress.
            // Do not infer completion from any playback percentage or elapsed-time threshold.
            return position > kotlin.time.Duration.ZERO
        }
        return state.status == me.paxton.yanamix.domain.playback.WatchStatus.InProgress
    }

    private fun derivedLastLoadedAt(scope: CacheScope): Long? =
        MediaMembershipStore(cache).state(scope.serverId, scope.userId).lastRefreshEpochMs

    private fun derivedComparator(query: MediaQuery): Comparator<MediaItem> {
        val comparator = when (query.sort?.field ?: MediaSortField.Title) {
            MediaSortField.Title -> compareBy<MediaItem> { it.title }
            MediaSortField.ReleaseDate -> compareBy { it.productionYear ?: Int.MIN_VALUE }
            MediaSortField.Runtime -> compareBy { it.runtime?.inWholeMilliseconds ?: Long.MIN_VALUE }
            MediaSortField.CreatedAt, MediaSortField.UpdatedAt ->
                error("CreatedAt/UpdatedAt must use the server-ordered snapshot because MediaItem has no timestamp.")
        }
        return if (query.sort?.direction == SortDirection.Descending) comparator.reversed() else comparator
    }

    private fun CachedMediaListSnapshotRow.cachedItemOrNull(): CachedMediaItem? {
        val mediaId = item_media_id ?: return null // Missing joined row remains a corrupt member, not a shorter list.
        return CachedMediaItem(
            server_id = requireNotNull(item_server_id),
            user_id = requireNotNull(item_user_id),
            media_id = mediaId,
            title = requireNotNull(item_title),
            type = requireNotNull(item_type),
            library_id = item_library_id,
            overview = item_overview,
            runtime_ms = item_runtime_ms,
            production_year = item_production_year,
            production_end_year = item_production_end_year,
            episode_count = item_episode_count,
            community_rating = item_community_rating,
            genres = item_genres,
            content_rating = item_content_rating,
            tags = item_tags,
            series_id = item_series_id,
            series_title = item_series_title,
            season_number = item_season_number,
            episode_number = item_episode_number,
            aggregate_version = requireNotNull(item_aggregate_version),
            projected_commit_id = requireNotNull(item_projected_commit_id),
            cached_at_epoch_ms = requireNotNull(item_cached_at_epoch_ms),
        )
    }

    private fun readCachedItems(
        rows: List<CachedMediaListSnapshotRow>,
        scope: CacheScope,
        cacheKey: String,
    ): CacheRead<List<MediaItem>> {
        if (rows.isEmpty()) return CacheRead.Miss
        val lastLoadedAtEpochMs = rows.first().metadata_last_refresh_epoch_ms
        val refs = rows.filter { it.result_media_id != null }
        if (refs.isEmpty()) return CacheRead.Hit(emptyList(), lastLoadedAtEpochMs)
        val mediaIds = refs.map { requireNotNull(it.result_media_id) }
        val items = refs.mapNotNull { it.cachedItemOrNull() }.distinctBy { it.media_id }
        if (items.size != mediaIds.distinct().size) {
            // 成员表缺行：快照不自洽。不得只丢缺失的那几条冒充部分成功。
            return CacheRead.Corrupt(
                "Query snapshot references ${mediaIds.distinct().size} items but only ${items.size} rows exist.",
            )
        }
        val allImages = mediaIds.selectInBatches { batch ->
            cache.cachedMediaImageQueries.selectBySourceOwnerIds(
                scope.serverId.value, scope.userId.value, CachedImageOwnerKind.Media.name, cacheKey, batch,
            ).executeAsList()
        }
        val userStates = cache.readEffectiveUserStates(scope, mediaIds)
        val imagesByMedia = allImages.groupBy { it.owner_id }
        val itemsById = items.associateBy { it.media_id }
        val mapped = refs.map { ref ->
            val mediaId = requireNotNull(ref.result_media_id)
            val item = itemsById.getValue(mediaId)
            // null = 该行或其图片有不可接受的枚举/用户态值。整份快照作废，不返回部分成功，
            // 也不把损坏值默认成 Unknown / Primary / Unwatched / false。
            item.toDomain(imagesByMedia[mediaId].orEmpty(), userStates[mediaId])
                ?: return CacheRead.Corrupt(
                    "Cached item $mediaId has an unparseable type, image kind, watched_status, or no known favorite value.",
                )
        }
        return CacheRead.Hit(mapped, lastLoadedAtEpochMs)
    }

    /**
     * 按主键直取单条缓存摘要（ADR-0053）。行不存在 ⇒ [CacheRead.Miss]；行存在但值不可接受
     * （见 [me.paxton.yanamix.data.cache.toDomain]）⇒ [CacheRead.Corrupt]。
     * 图片按同一 `media_id` 取全部 kind，故 hero 的 Backdrop/Thumbnail/Primary 选择与真详情同源。
     */
    internal fun readCachedMediaSummary(scope: CacheScope, ref: MediaRef): CacheRead<MediaItem> =
        cache.readMediaSummary(scope, ref.mediaId)

    internal fun observeCachedMediaSummary(scope: CacheScope, ref: MediaRef): Flow<CacheRead<MediaItem>> {
        val mediaId = ref.mediaId.value
        val itemQuery = cache.cachedMediaItemQueries
            .selectByIds(scope.serverId.value, scope.userId.value, listOf(mediaId))
        val imageTrigger = cache.cachedMediaImageQueries.countAll()
        val userStateTrigger = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, emptyList())
        return flow {
            var lastRead: CacheRead<MediaItem>? = null
            var lastItemRow: CachedMediaItem? = null
            var hasItemRow = false
            var lastImageVersion = -1L
            var lastUserStateVersion = -1L
            var imageTriggers = 0L
            var userStateTriggers = 0L
            combine(
                itemQuery.asFlow(),
                imageTrigger.asFlow().map { ++imageTriggers },
                userStateTrigger.asFlow().map { ++userStateTriggers },
            ) { _, imageVersion, userStateVersion -> imageVersion to userStateVersion }
                .conflate()
                .collect { (imageVersion, userStateVersion) ->
                    val secondaryChanged = imageVersion != lastImageVersion || userStateVersion != lastUserStateVersion
                    val nextRead = withContext(storageContext) {
                        cache.withReadTransaction {
                            val row = itemQuery.executeAsOneOrNull()
                            val previousRead = lastRead
                            if (!secondaryChanged && hasItemRow && row == lastItemRow && previousRead != null) {
                                return@withReadTransaction previousRead
                            }
                            lastItemRow = row
                            hasItemRow = true
                            lastImageVersion = imageVersion
                            lastUserStateVersion = userStateVersion
                            if (row == null) {
                                CacheRead.Miss
                            } else {
                                val images = cache.cachedMediaImageQueries
                                    .selectByOwnerIds(
                                        scope.serverId.value,
                                        scope.userId.value,
                                        CachedImageOwnerKind.Media.name,
                                        listOf(mediaId),
                                    )
                                    .executeAsList()
                                val userState = cache.cachedMediaUserStateQueries
                                    .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, listOf(mediaId))
                                    .executeAsOneOrNull()
                                row.toCachedMediaSummary(images, userState)
                            }
                        }
                    }
                    lastRead = nextRead
                    emit(nextRead)
                }
        }.distinctUntilChanged()
    }

    /**
     * 按主键直取整份详情快照（ADR-0056）。
     *
     * `payload_version` 不等按 [CacheRead.Miss] 处理而非 [CacheRead.Corrupt]：旧版本写下的行**本身没错**，
     * 只是结构已经不认了。判损坏会在日志里把一次正常的版本演进说成数据损坏。
     * 真正的 Corrupt 只留给「版本对得上、却解不出来」——那才是行确实坏了。
     */
    internal fun readCachedDetail(scope: CacheScope, ref: MediaRef): CacheRead<MediaDetail> =
        cache.withReadTransaction {
            val row = cache.cachedMediaDetailQueries
                .selectById(scope.serverId.value, scope.userId.value, ref.mediaId.value)
                .executeAsOneOrNull()
            readCachedDetailRowInTransaction(scope, ref, row)
        }

    private fun readCachedDetailRowInTransaction(
        scope: CacheScope,
        ref: MediaRef,
        row: CachedMediaDetail?,
    ): CacheRead<MediaDetail> = when (val decoded = decodeCachedDetail(row, ref)) {
        is CacheRead.Hit -> {
            // 长剧集的集 id 可远超一批（宿主参数上限见 MediaSummaryBatchSize），走分批读。
            val userStates = cache.readEffectiveUserStates(scope, decoded.value.mediaIds.toList())
            decoded.value.toCacheRead(scope, ref, userStates, decoded.lastLoadedAtEpochMs)
        }
        CacheRead.Miss -> CacheRead.Miss
        is CacheRead.Corrupt -> decoded
    }

    /**
     * 批量按主键读取整份详情快照，语义与逐条 [readCachedDetail] 完全一致：
     * 详情行按 [me.paxton.yanamix.data.cache.MediaSummaryBatchSize] 分批执行 `selectByIds`，
     * 再对全部已解码命中的媒体 id 并集执行一次分批 [readEffectiveUserStates]，
     * 把 N+1 次 SQLite 查询收敛为 `ceil(N / 900)` + `ceil(M / 900)` 次。
     */
    internal fun readCachedDetails(
        scope: CacheScope,
        refs: Collection<MediaRef>,
    ): Map<MediaRef, CacheRead<MediaDetail>> {
        val distinctRefs = refs.distinct()
        if (distinctRefs.isEmpty()) return emptyMap()
        return cache.withReadTransaction {
            val rowsById = distinctRefs
                .map { it.mediaId.value }
                .selectInBatches { batch ->
                    cache.cachedMediaDetailQueries
                        .selectByIds(scope.serverId.value, scope.userId.value, batch)
                        .executeAsList()
                }
                .associateBy { it.media_id }
            val decodedByRef = LinkedHashMap<MediaRef, CacheRead<DecodedMediaDetail>>(distinctRefs.size)
            val allMediaIds = LinkedHashSet<String>()
            distinctRefs.forEach { ref ->
                val decoded = decodeCachedDetail(rowsById[ref.mediaId.value], ref)
                decodedByRef[ref] = decoded
                if (decoded is CacheRead.Hit) {
                    allMediaIds.addAll(decoded.value.mediaIds)
                }
            }
            val userStates = if (allMediaIds.isEmpty()) {
                emptyMap()
            } else {
                cache.readEffectiveUserStates(scope, allMediaIds.toList())
            }
            val results = LinkedHashMap<MediaRef, CacheRead<MediaDetail>>(distinctRefs.size)
            decodedByRef.forEach { (ref, decoded) ->
                results[ref] = when (decoded) {
                    is CacheRead.Hit -> decoded.value.toCacheRead(scope, ref, userStates, decoded.lastLoadedAtEpochMs)
                    CacheRead.Miss -> CacheRead.Miss
                    is CacheRead.Corrupt -> decoded
                }
            }
            results
        }
    }

    internal fun observeCachedDetail(scope: CacheScope, ref: MediaRef): Flow<CacheRead<MediaDetail>> {
        val detailQuery = cache.cachedMediaDetailQueries
            .selectById(scope.serverId.value, scope.userId.value, ref.mediaId.value)
        val userStateTrigger = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, emptyList())
        return flow {
            var lastRead: CacheRead<MediaDetail>? = null
            var lastDetailRow: CachedMediaDetail? = null
            var hasDetailRow = false
            var lastUserStateVersion = -1L
            var userStateTriggers = 0L
            combine(
                detailQuery.asFlow(),
                userStateTrigger.asFlow().map { ++userStateTriggers },
            ) { _, userStateVersion -> userStateVersion }
                .conflate()
                .collect { userStateVersion ->
                    val userStateChanged = userStateVersion != lastUserStateVersion
                    val nextRead = withContext(storageContext) {
                        cache.withReadTransaction {
                            val row = detailQuery.executeAsOneOrNull()
                            val previousRead = lastRead
                            if (!userStateChanged && hasDetailRow && row == lastDetailRow && previousRead != null) {
                                return@withReadTransaction previousRead
                            }
                            lastDetailRow = row
                            hasDetailRow = true
                            lastUserStateVersion = userStateVersion
                            readCachedDetailRowInTransaction(scope, ref, row)
                        }
                    }
                    lastRead = nextRead
                    emit(nextRead)
                }
        }.distinctUntilChanged()
    }

    private fun decodeCachedDetail(
        row: me.paxton.yanamix.data.cache.CachedMediaDetail?,
        ref: MediaRef,
    ): CacheRead<DecodedMediaDetail> {
        row ?: return CacheRead.Miss
        if (row.payload_version != CachedMediaDetailPayload.VERSION) return CacheRead.Miss
        val payload = try {
            json.decodeFromString<CachedMediaDetailPayload>(row.payload)
        } catch (error: SerializationException) {
            return CacheRead.Corrupt("Cached detail ${ref.mediaId.value} payload failed to decode: ${error.message}")
        } catch (error: IllegalArgumentException) {
            return CacheRead.Corrupt("Cached detail ${ref.mediaId.value} payload is not valid: ${error.message}")
        }
        val mediaIds = buildList {
            add(ref.mediaId.value)
            payload.seasons.mapTo(this) { it.id }
            payload.episodes.mapTo(this) { it.id }
        }.distinct()
        return CacheRead.Hit(
            value = DecodedMediaDetail(payload = payload, mediaIds = mediaIds),
            lastLoadedAtEpochMs = row.cached_at_epoch_ms,
        )
    }

    private fun DecodedMediaDetail.toCacheRead(
        scope: CacheScope,
        ref: MediaRef,
        userStates: Map<String, me.paxton.yanamix.data.cache.CachedMediaUserState>,
        lastLoadedAtEpochMs: Long,
    ): CacheRead<MediaDetail> {
        // null = payload 枚举不可接受，或任一条目缺少权威用户态。整份作废回源，不猜默认值。
        val detail = payload.toDomain(scope, ref.mediaId, userStates)
            ?: return CacheRead.Corrupt(
                "Cached detail ${ref.mediaId.value} carries an unknown enum or incomplete user state.",
            )
        return CacheRead.Hit(detail, lastLoadedAtEpochMs)
    }

    /**
     * 按主键直取整份人物详情快照（ADR-0059）。与 [readCachedDetail] 逐条同构：
     * `payload_version` 不等按 [CacheRead.Miss] 处理而非 [CacheRead.Corrupt]——旧版本写下的行本身没错，
     * 只是结构已经不认了。真正的 Corrupt 只留给「版本对得上、却解不出来」。
     */
    internal fun readCachedPersonDetail(scope: CacheScope, ref: PersonRef): CacheRead<PersonDetail> =
        cache.withReadTransaction {
            val row = cache.cachedPersonDetailQueries
                .selectById(scope.serverId.value, scope.userId.value, ref.personId.value)
                .executeAsOneOrNull()
            readCachedPersonDetailRowInTransaction(scope, ref, row)
        }

    private fun readCachedPersonDetailRowInTransaction(
        scope: CacheScope,
        ref: PersonRef,
        row: CachedPersonDetail?,
    ): CacheRead<PersonDetail> = when (val decoded = decodeCachedPersonDetail(row, ref)) {
        is CacheRead.Hit -> {
            val userStates = if (decoded.value.mediaIds.isEmpty()) {
                emptyMap()
            } else {
                cache.readEffectiveUserStates(scope, decoded.value.mediaIds.toList())
            }
            decoded.value.toCacheRead(scope, ref, userStates, decoded.lastLoadedAtEpochMs)
        }
        CacheRead.Miss -> CacheRead.Miss
        is CacheRead.Corrupt -> decoded
    }

    internal fun observeCachedPersonDetail(scope: CacheScope, ref: PersonRef): Flow<CacheRead<PersonDetail>> {
        val personQuery = cache.cachedPersonDetailQueries
            .selectById(scope.serverId.value, scope.userId.value, ref.personId.value)
        val userStateTrigger = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, emptyList())
        return flow {
            var lastRead: CacheRead<PersonDetail>? = null
            var lastPersonRow: CachedPersonDetail? = null
            var hasPersonRow = false
            var lastUserStateVersion = -1L
            var userStateTriggers = 0L
            combine(
                personQuery.asFlow(),
                userStateTrigger.asFlow().map { ++userStateTriggers },
            ) { _, userStateVersion -> userStateVersion }
                .conflate()
                .collect { userStateVersion ->
                    val userStateChanged = userStateVersion != lastUserStateVersion
                    val nextRead = withContext(storageContext) {
                        cache.withReadTransaction {
                            val row = personQuery.executeAsOneOrNull()
                            val previousRead = lastRead
                            if (!userStateChanged && hasPersonRow && row == lastPersonRow && previousRead != null) {
                                return@withReadTransaction previousRead
                            }
                            lastPersonRow = row
                            hasPersonRow = true
                            lastUserStateVersion = userStateVersion
                            readCachedPersonDetailRowInTransaction(scope, ref, row)
                        }
                    }
                    lastRead = nextRead
                    emit(nextRead)
                }
        }.distinctUntilChanged()
    }

    private fun decodeCachedPersonDetail(
        row: me.paxton.yanamix.data.cache.CachedPersonDetail?,
        ref: PersonRef,
    ): CacheRead<DecodedPersonDetail> {
        row ?: return CacheRead.Miss
        if (row.payload_version != CachedPersonDetailPayload.VERSION) return CacheRead.Miss
        val payload = try {
            json.decodeFromString<CachedPersonDetailPayload>(row.payload)
        } catch (error: SerializationException) {
            return CacheRead.Corrupt(
                "Cached person ${ref.personId.value} payload failed to decode: ${error.message}",
            )
        } catch (error: IllegalArgumentException) {
            return CacheRead.Corrupt(
                "Cached person ${ref.personId.value} payload is not valid: ${error.message}",
            )
        }
        val mediaIds = (payload.movies + payload.series).map { it.mediaId }.distinct()
        return CacheRead.Hit(
            value = DecodedPersonDetail(payload = payload, mediaIds = mediaIds),
            lastLoadedAtEpochMs = row.cached_at_epoch_ms,
        )
    }

    private fun DecodedPersonDetail.toCacheRead(
        scope: CacheScope,
        ref: PersonRef,
        userStates: Map<String, me.paxton.yanamix.data.cache.CachedMediaUserState>,
        lastLoadedAtEpochMs: Long,
    ): CacheRead<PersonDetail> {
        val detail = payload.toDomain(scope, ref.personId, userStates)
            ?: return CacheRead.Corrupt(
                "Cached person ${ref.personId.value} carries an unknown enum or incomplete user state.",
            )
        return CacheRead.Hit(detail, lastLoadedAtEpochMs)
    }

    /**
     * 按查询身份直取演员收藏列表快照（ADR-0059）。版本闸与损坏判据同 [readCachedPersonDetail]。
     *
     * **空列表是合法命中**（用户没收藏任何演员）：行存在即 [CacheRead.Hit]，
     * 与 [emptyListIfSnapshotExists] 对行集表的处理同义——只是这里「快照存在」直接由行本身表达，
     * 不需要另查 metadata。
     */
    internal fun readCachedPersonList(scope: CacheScope, cacheKey: String): CacheRead<List<PersonSearchItem>> {
        val row = cache.cachedPersonListQueries
            .selectByKey(scope.serverId.value, scope.userId.value, cacheKey)
            .executeAsOneOrNull()
        return readCachedPersonList(row, scope, cacheKey)
    }

    internal fun observeCachedPersonList(
        scope: CacheScope,
        cacheKey: String,
    ): Flow<CacheRead<List<PersonSearchItem>>> =
        cache.cachedPersonListQueries
            .selectByKey(scope.serverId.value, scope.userId.value, cacheKey)
            .asFlow()
            .mapToOneOrNull(storageContext)
            .distinctUntilChanged()
            .map { row -> readCachedPersonList(row, scope, cacheKey) }

    private fun readCachedPersonList(
        row: CachedPersonList?,
        scope: CacheScope,
        cacheKey: String,
    ): CacheRead<List<PersonSearchItem>> {
        row ?: return CacheRead.Miss
        if (row.payload_version != CachedPersonListPayload.VERSION) return CacheRead.Miss
        val payload = try {
            json.decodeFromString<CachedPersonListPayload>(row.payload)
        } catch (error: SerializationException) {
            return CacheRead.Corrupt("Cached person list $cacheKey failed to decode: ${error.message}")
        } catch (error: IllegalArgumentException) {
            return CacheRead.Corrupt("Cached person list $cacheKey is not valid: ${error.message}")
        }
        val people = payload.toDomain(scope)
            ?: return CacheRead.Corrupt("Cached person list $cacheKey carries an unusable member.")
        return CacheRead.Hit(people, row.cached_at_epoch_ms)
    }

    internal fun readCachedGenres(scope: CacheScope, query: GenreQuery, cacheKey: String): CacheRead<List<Genre>> {
        val rows = cache.cachedGenreQueries.selectSnapshotByLibrary(
            libraryId = query.libraryId.value,
            cacheKey = cacheKey,
            serverId = scope.serverId.value,
            userId = scope.userId.value,
            mapper = ::CachedGenreSnapshotRow,
        ).executeAsList()
        return readCachedGenres(rows, query)
    }

    internal fun readCachedGenres(
        rows: List<CachedGenreSnapshotRow>,
        query: GenreQuery,
    ): CacheRead<List<Genre>> {
        if (rows.isEmpty()) return CacheRead.Miss
        val lastLoadedAtEpochMs = rows.first().lastLoadedAtEpochMs
        val genreRows = rows.filter { it.genreId != null }
        if (genreRows.isEmpty()) return CacheRead.Hit(emptyList(), lastLoadedAtEpochMs)
        val genres = mutableListOf<Genre>()
        genreRows.groupBy { requireNotNull(it.genreId) }.forEach { (genreId, groupedRows) ->
            val name = groupedRows.first().genreName
                ?: return CacheRead.Corrupt("Cached genre $genreId has no name.")
            val images = mutableListOf<MediaImage>()
            groupedRows.forEach { row ->
                val hasImage = row.imageUrl != null || row.imageFullSizeUrl != null || row.imageKind != null
                if (!hasImage) return@forEach
                val url = row.imageUrl
                    ?: return CacheRead.Corrupt("Cached genre $genreId has an incomplete image row.")
                val kind = MediaImageKind.entries.firstOrNull { it.name == row.imageKind }
                    ?: return CacheRead.Corrupt("Cached genre $genreId has an unparseable image kind.")
                images += MediaImage(url = url, fullSizeUrl = row.imageFullSizeUrl ?: url, kind = kind)
            }
            genres += Genre(
                id = GenreId(genreId),
                serverId = query.serverId,
                libraryId = query.libraryId,
                name = name,
                images = images,
            )
        }
        return CacheRead.Hit(genres, lastLoadedAtEpochMs)
    }

    /**
     * 成员行为空时区分「合法空快照」（metadata 在）与「没有快照」（metadata 也不在）。
     * 回源时间直接取自同一行 metadata，不需要第二次查询。
     */
    private fun <T> emptyListIfSnapshotExists(scope: CacheScope, cacheKey: String): CacheRead<List<T>> {
        val metadata = cache.cacheMetadataQueries
            .selectByKey(cacheKey, scope.serverId.value, scope.userId.value)
            .executeAsOneOrNull()
            ?: return CacheRead.Miss
        return CacheRead.Hit(emptyList(), metadata.last_refresh_epoch_ms)
    }

    private data class CachedLibrarySnapshotRow(
        val lastLoadedAtEpochMs: Long,
        val libraryId: String?,
        val libraryName: String?,
        val supportedTypes: String?,
        val imageUrl: String?,
        val imageFullSizeUrl: String?,
        val imageKind: String?,
    )

    internal fun observeEffectiveUserStates(
        scope: CacheScope,
        detail: MediaDetail,
        minConfirmedCachedAtEpochMs: Long,
    ): Flow<MediaDetail> {
        val mediaIds = mediaIdsFor(detail)
        return observeEffectiveUserStates(scope, mediaIds, minConfirmedCachedAtEpochMs)
            .map { userStates -> applyEffectiveUserStates(scope, detail, userStates) }
            .distinctUntilChanged()
    }

    internal fun observeEffectiveUserStates(
        scope: CacheScope,
        detail: PersonDetail,
        minConfirmedCachedAtEpochMs: Long,
    ): Flow<PersonDetail> {
        val mediaIds = mediaIdsFor(detail)
        if (mediaIds.isEmpty()) return flowOf(detail)
        return observeEffectiveUserStates(scope, mediaIds, minConfirmedCachedAtEpochMs)
            .map { userStates -> applyEffectiveUserStates(scope, detail, userStates) }
            .distinctUntilChanged()
    }

    private fun observeEffectiveUserStates(
        scope: CacheScope,
        mediaIds: List<String>,
        minConfirmedCachedAtEpochMs: Long,
    ): Flow<Map<String, CachedMediaUserState>> {
        val distinctIds = mediaIds.distinct()
        if (distinctIds.isEmpty()) return flowOf(emptyMap())
        return distinctIds
            .observeInBatches(storageContext) { batch ->
                cache.cachedMediaUserStateQueries
                    .selectEffectiveUserStates(
                        serverId = scope.serverId.value,
                        userId = scope.userId.value,
                        mediaIds = batch,
                        minConfirmedCachedAtEpochMs = minConfirmedCachedAtEpochMs,
                    )
            }
            .map { rows -> rows.associateBy { it.media_id } }
            .distinctUntilChanged()
    }

    private fun mediaIdsFor(detail: MediaDetail): List<String> = buildList {
        add(detail.ref.mediaId.value)
        detail.seasons.mapTo(this) { it.id.value }
        detail.episodes.mapTo(this) { it.id.value }
    }.distinct()

    private fun mediaIdsFor(detail: PersonDetail): List<String> =
        (detail.movies + detail.series).map { it.ref.mediaId.value }.distinct()

    internal fun applyEffectiveUserStates(
        scope: CacheScope,
        detail: MediaDetail,
        minConfirmedCachedAtEpochMs: Long = Long.MAX_VALUE,
    ): MediaDetail {
        val mediaIds = mediaIdsFor(detail)
        val userStates = cache.readEffectiveUserStates(scope, mediaIds, minConfirmedCachedAtEpochMs)
        return applyEffectiveUserStates(scope, detail, userStates)
    }

    internal fun applyEffectiveUserStates(
        scope: CacheScope,
        detail: MediaDetail,
        userStates: Map<String, CachedMediaUserState>,
    ): MediaDetail {
        if (userStates.isEmpty()) return detail

        val rootRow = userStates[detail.ref.mediaId.value]
        val overlaidEpisodes = detail.episodes.map { episode ->
            val row = userStates[episode.id.value] ?: return@map episode
            episode.copy(
                watchedState = row.overlayWatchedState(scope, episode.watchedState),
                isFavorite = row.is_favorite?.let { it != 0L } ?: episode.isFavorite,
            )
        }
        val episodesBySeasonNumber = if (detail.seasons.isEmpty()) {
            emptyMap()
        } else {
            buildMap<Int, MutableList<EpisodeSummary>> {
                for (episode in overlaidEpisodes) {
                    val number = episode.seasonNumber ?: continue
                    getOrPut(number) { mutableListOf() }.add(episode)
                }
            }
        }
        val overlaidSeasons = detail.seasons.map { season ->
            val row = userStates[season.id.value]
            val seasonEpisodes = season.seasonNumber?.let { number ->
                episodesBySeasonNumber[number].orEmpty()
            }
            val unplayedItemCount = computeSeasonUnplayedItemCount(
                episodeCount = season.episodeCount,
                seasonEpisodes = seasonEpisodes,
                fallbackUnplayedItemCount = row?.unplayed_item_count?.toInt() ?: season.unplayedItemCount,
            )
            season.copy(
                watchedState = row?.overlayWatchedState(scope, season.watchedState) ?: season.watchedState,
                isFavorite = row?.is_favorite?.let { it != 0L } ?: season.isFavorite,
                unplayedItemCount = unplayedItemCount,
            )
        }
        return detail.copy(
            watchedState = rootRow?.overlayWatchedState(scope, detail.watchedState) ?: detail.watchedState,
            isFavorite = rootRow?.is_favorite?.let { it != 0L } ?: detail.isFavorite,
            seasons = overlaidSeasons,
            episodes = overlaidEpisodes,
        )
    }

    private fun computeSeasonUnplayedItemCount(
        episodeCount: Int?,
        seasonEpisodes: List<EpisodeSummary>?,
        fallbackUnplayedItemCount: Int?,
    ): Int? {
        if (episodeCount == null || seasonEpisodes == null || seasonEpisodes.size != episodeCount) {
            return fallbackUnplayedItemCount
        }
        if (episodeCount == 0) return 0
        val seenIds = HashSet<MediaId>(episodeCount)
        var unplayed = 0
        for (episode in seasonEpisodes) {
            val watchedState = episode.watchedState ?: return fallbackUnplayedItemCount
            if (!seenIds.add(episode.id)) return fallbackUnplayedItemCount
            if (watchedState.status != WatchStatus.Watched) {
                unplayed++
            }
        }
        return unplayed
    }

    internal fun applyEffectiveUserStates(
        scope: CacheScope,
        detail: PersonDetail,
        minConfirmedCachedAtEpochMs: Long = Long.MAX_VALUE,
    ): PersonDetail {
        val mediaIds = mediaIdsFor(detail)
        if (mediaIds.isEmpty()) return detail
        val userStates = cache.readEffectiveUserStates(scope, mediaIds, minConfirmedCachedAtEpochMs)
        return applyEffectiveUserStates(scope, detail, userStates)
    }

    private fun applyEffectiveUserStates(
        scope: CacheScope,
        detail: PersonDetail,
        userStates: Map<String, CachedMediaUserState>,
    ): PersonDetail {
        if (userStates.isEmpty()) return detail

        fun MediaItem.overlay(): MediaItem {
            val row = userStates[ref.mediaId.value] ?: return this
            return copy(
                watchedState = row.overlayWatchedState(scope, watchedState),
                isFavorite = row.is_favorite?.let { it != 0L } ?: isFavorite,
            )
        }
        return detail.copy(
            movies = detail.movies.map(MediaItem::overlay),
            series = detail.series.map(MediaItem::overlay),
        )
    }

    private fun CachedMediaUserState.overlayWatchedState(
        scope: CacheScope,
        fallback: WatchedState?,
    ): WatchedState? {
        if (watched_status != null) {
            val storedStatus = WatchStatus.entries.firstOrNull { it.name == watched_status } ?: return fallback
            val status = resolveEffectiveWatchStatus(
                storedStatus = storedStatus,
                playbackPositionMs = playback_position_ms,
            ) ?: return fallback
            return WatchedState(
                serverId = scope.serverId,
                userId = scope.userId,
                mediaId = MediaId(media_id),
                status = status,
                position = playback_position_ms?.let {
                    PlaybackPosition(it.milliseconds, playback_duration_ms?.milliseconds)
                },
                lastPlayedDate = last_played_epoch_ms?.let { Instant.fromEpochMilliseconds(it) },
            )
        }
        val positionMs = playback_position_ms
        if (positionMs != null && positionMs > 0L) {
            val status = resolveEffectiveWatchStatus(
                storedStatus = fallback?.status,
                playbackPositionMs = positionMs,
            ) ?: return fallback
            return WatchedState(
                serverId = scope.serverId,
                userId = scope.userId,
                mediaId = MediaId(media_id),
                status = status,
                position = PlaybackPosition(
                    position = positionMs.milliseconds,
                    duration = playback_duration_ms?.milliseconds ?: fallback?.position?.duration,
                ),
                lastPlayedDate = last_played_epoch_ms?.let { Instant.fromEpochMilliseconds(it) }
                    ?: fallback?.lastPlayedDate,
            )
        }
        return fallback
    }

    private data class DecodedMediaDetail(
        val payload: CachedMediaDetailPayload,
        val mediaIds: List<String>,
    )

    private data class CachedDecodedMediaDetail(
        val payloadVersion: Long,
        val cachedAtEpochMs: Long,
        val decoded: DecodedMediaDetail,
    )

    private data class ScopeDecodedDetailCache(
        val generation: SqlCacheLifecycle.ReadGeneration,
        val entries: Map<String, CachedDecodedMediaDetail>,
    )

    private data class EpisodeOrderKey(
        val seasonNumber: Int,
        val episodeNumber: Int,
    ) : Comparable<EpisodeOrderKey> {
        override fun compareTo(other: EpisodeOrderKey): Int {
            val seasonCompare = seasonNumber.compareTo(other.seasonNumber)
            if (seasonCompare != 0) return seasonCompare
            return episodeNumber.compareTo(other.episodeNumber)
        }
    }

    private data class DecodedPersonDetail(
        val payload: CachedPersonDetailPayload,
        val mediaIds: List<String>,
    )

}

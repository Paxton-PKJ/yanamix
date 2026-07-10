package me.paxton.yanamix.data.media

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.currentEpochMs
import me.paxton.yanamix.data.cache.toDomain
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreId
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class CachingMediaRepository(
    private val datasource: MediaDatasource,
    private val cache: YanamixCache,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val refreshScope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
    private val clock: () -> Long = { currentEpochMs() },
    private val cacheMaxAgeMs: Long = 12 * 60 * 60 * 1000L,
) : MediaRepository {

    override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = withStorageErrorMapping {
        if (query.cachePolicy == CachePolicy.ForceRefresh) {
            return@withStorageErrorMapping refreshLibraries(query)
        }
        val cached = readCachedLibraries(query.serverId)
        if (cached != null) {
            if (isStale("libraries:${query.serverId.value}")) {
                refreshScope.launch { refreshLibraries(query) }
            }
            return@withStorageErrorMapping DomainResult.Success(cached)
        }
        refreshLibraries(query)
    }

    override suspend fun latest(query: MediaQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        // 缓存键带数据来源语义版本段（v4）：latest() 的数据源语义每次变更时递增该段，使旧缓存自然失效，
        // 不被新代码原样命中返回而导致变更在既有服务器上「不生效」。变更历史：
        //   v2：ADR-0036 将数据源从 /Items/Latest 切换为 /Users/{UserId}/Suggestions；
        //   v3：datasource 层对 Suggestions/回退结果新增按 query.mediaTypes 的客户端类型收敛
        //       （ADR-0025：Emby IncludeItemTypes 运行时不可靠，部分服务器仍返回文件夹/合集等非请求类型），
        //       v2 缓存里可能存有未收敛的杂类型条目，故递增使其失效。
        //   v4：ADR-0036 v1.4 实测 Suggestions 端点忽略 Fields、只回裸条目（缺 CommunityRating/
        //       OfficialRating/Genres），datasource 改为「Suggestions 取 Id → /Items?Ids= 两步补全」；
        //       v3 缓存里存的是缺评分/分级/题材的裸条目，故递增使其失效。
        //   v5：ADR-0040 v1.1 缓存表新增 episode_count / community_rating 列；v4 缓存行表无新列，
        //       读回的 episodeCount/communityRating 恒为 null，推荐轮播角标不显示，故递增使其失效。
        //   v6：ADR-0040 v1.2 集数角标语义修正——Series 改用 RecursiveItemCount（全季总集数），
        //       且查询 Fields 此前从未请求 ChildCount/RecursiveItemCount，v5 缓存行 episode_count 恒为 null，
        //       故递增使其失效。
        //   v7：ADR-0040 v1.3 评分新增 CriticRating fallback——latestDetail Fields 追加 CriticRating，且
        //       community_rating 存储值改为「CommunityRating ?: CriticRating/10」；v6 缓存行未应用 fallback，故递增使其失效。
        val cacheKey = "latest:v7:${query.serverId.value}"
        if (query.cachePolicy == CachePolicy.ForceRefresh) {
            return@withStorageErrorMapping refreshLatest(query, cacheKey)
        }
        val cached = readCachedItems(query.serverId, cacheKey)
        if (cached != null) {
            if (isStale(cacheKey)) {
                refreshScope.launch { refreshLatest(query, cacheKey) }
            }
            return@withStorageErrorMapping DomainResult.Success(cached)
        }
        refreshLatest(query, cacheKey)
    }

    override suspend fun watchHistory(query: MediaQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.watchHistory(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        val cacheKey = query.browseCacheKey()
        if (query.cachePolicy == CachePolicy.ForceRefresh) {
            return@withStorageErrorMapping refreshBrowse(query, cacheKey)
        }
        val cached = readCachedItems(query.serverId, cacheKey)
        if (cached != null) {
            if (isStale(cacheKey)) {
                refreshScope.launch { refreshBrowse(query, cacheKey) }
            }
            return@withStorageErrorMapping DomainResult.Success(cached)
        }
        refreshBrowse(query, cacheKey)
    }

    override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = withStorageErrorMapping {
        val cacheKey = "genres:${query.serverId.value}:${query.libraryId.value}"
        if (query.cachePolicy == CachePolicy.ForceRefresh) {
            return@withStorageErrorMapping refreshGenres(query, cacheKey)
        }
        val cached = readCachedGenres(query)
        if (cached != null) {
            if (isStale(cacheKey)) {
                refreshScope.launch { refreshGenres(query, cacheKey) }
            }
            return@withStorageErrorMapping DomainResult.Success(cached)
        }
        refreshGenres(query, cacheKey)
    }

    override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.search(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // 详情页判同强键路径（ADR-0042）：直接透传当前 datasource，不缓存——判同是一次性的跨服务器探测，
    // 结果依赖源条目的外部 id 组合，缓存收益低且易与收藏/搜索一样产生一致性问题，故与 search 一样不缓存。
    override suspend fun findByExternalIds(
        serverId: ServerId,
        externalIds: Map<ExternalIdSource, String>,
        mediaTypes: Set<MediaType>,
    ): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.findByExternalIds(session, externalIds, mediaTypes)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.searchResults(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // 收藏列表不缓存，与 search / searchResults 一样直接读取当前 datasource（ADR-0037）。
    override suspend fun favorites(query: MediaQuery): DomainResult<List<SearchResult>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.favorites(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<String>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.searchSuggestions(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.searchFilterOptions(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = withStorageErrorMapping {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        when (val result = datasource.details(session, ref)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // 本阶段不缓存人物详情，与 details 一样直接读取当前 datasource（见 PLAN.md / ADR-0024）。
    override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = withStorageErrorMapping {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        when (val result = datasource.personDetails(session, ref)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = withStorageErrorMapping {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        when (val result = datasource.setFavorite(session, ref, favorite)) {
            is DatasourceResult.Success -> {
                // 收藏写成功后广播，供当前未在栈顶的收藏页 / 详情页在下次可见时重读（见 ADR-0041）。
                dataChangeBus.emit(DataChangeEvent.FavoriteChanged(ref, favorite))
                DomainResult.Success(Unit)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // 条目归属缓存（ADR-0035）：itemId -> 顶层库 libraryId。
    // 主要来源——进库详情页 browse 整库 Series 的副产品批量写入（key 为 seriesId）。做去重写入：内容未变则不重复落库。
    override suspend fun cacheItemLibraryAttribution(
        serverId: ServerId,
        entries: Map<MediaId, LibraryId>,
    ) {
        if (entries.isEmpty()) return
        val now = clock()
        cache.transaction {
            entries.forEach { (itemId, libraryId) ->
                val existing = cache.itemLibraryAttributionQueries
                    .selectByServerAndItem(serverId.value, itemId.value)
                    .executeAsOneOrNull()
                // 去重：已存在且归属未变，则跳过写入，避免无意义落库与缓存清理压力。
                if (existing == libraryId.value) return@forEach
                cache.itemLibraryAttributionQueries.insertOrReplace(
                    server_id = serverId.value,
                    item_id = itemId.value,
                    library_id = libraryId.value,
                    cached_at_epoch_ms = now,
                )
            }
        }
    }

    // 解析条目所属顶层库（ADR-0035）：先查本地归属缓存，未命中再走数据源祖先链兜底，兜底结果写回缓存。
    // 无法解析时返回 Success(null)，由上层保留该条目（不误伤）。
    override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> = withStorageErrorMapping {
        val cached = cache.itemLibraryAttributionQueries
            .selectByServerAndItem(ref.serverId.value, ref.mediaId.value)
            .executeAsOneOrNull()
        if (cached != null) {
            return@withStorageErrorMapping DomainResult.Success(LibraryId(cached))
        }
        val session = readSession(ref.serverId)
            ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        when (val result = datasource.resolveLibraryId(session, ref)) {
            is DatasourceResult.Success -> {
                val libraryId = result.value
                if (libraryId != null) {
                    // 兜底解析成功即写回缓存，后续该条目稳态零请求。
                    cacheItemLibraryAttribution(ref.serverId, mapOf(ref.mediaId to libraryId))
                }
                DomainResult.Success(libraryId)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // --- Cache read helpers ---

    private fun isStale(cacheKey: String): Boolean {
        val metadata = cache.cacheMetadataQueries.selectByKey(cacheKey).executeAsOneOrNull()
            ?: return true
        return (clock() - metadata.last_refresh_epoch_ms) > cacheMaxAgeMs
    }

    private fun readCachedLibraries(serverId: ServerId): List<LibrarySummary>? {
        val rows = cache.cachedLibraryQueries.selectByServer(serverId.value).executeAsList()
        if (rows.isEmpty()) return null
        val libraryIds = rows.map { it.library_id }
        val allImages = cache.cachedMediaImageQueries.selectByMediaIds(serverId.value, libraryIds).executeAsList()
        val imagesByLibrary = allImages.groupBy { it.media_id }
        return rows.map { it.toDomain(imagesByLibrary[it.library_id].orEmpty()) }
    }

    private fun readCachedItems(serverId: ServerId, cacheKey: String): List<MediaItem>? {
        val refs = cache.cachedQueryResultQueries.selectByKey(cacheKey).executeAsList()
        if (refs.isEmpty()) return null
        val mediaIds = refs.map { it.media_id }
        val items = cache.cachedMediaItemQueries.selectByIds(serverId.value, mediaIds).executeAsList()
        if (items.isEmpty()) return null
        val allImages = cache.cachedMediaImageQueries.selectByMediaIds(serverId.value, mediaIds).executeAsList()
        val imagesByMedia = allImages.groupBy { it.media_id }
        val itemsById = items.associateBy { it.media_id }
        return refs.mapNotNull { ref ->
            val item = itemsById[ref.media_id] ?: return@mapNotNull null
            item.toDomain(imagesByMedia[ref.media_id].orEmpty())
        }
    }

    private fun readCachedGenres(query: GenreQuery): List<Genre>? {
        val rows = cache.cachedGenreQueries.selectByLibrary(
            server_id = query.serverId.value,
            library_id = query.libraryId.value,
        ).executeAsList()
        if (rows.isEmpty()) return null
        val genreIds = rows.map { it.genre_id }
        val allImages = cache.cachedMediaImageQueries.selectByMediaIds(query.serverId.value, genreIds).executeAsList()
        val imagesByGenre = allImages.groupBy { it.media_id }
        return rows.map { row ->
            Genre(
                id = GenreId(row.genre_id),
                serverId = ServerId(row.server_id),
                libraryId = me.paxton.yanamix.domain.id.LibraryId(row.library_id),
                name = row.name,
                images = imagesByGenre[row.genre_id].orEmpty().map { it.toDomain() },
            )
        }
    }

    // --- Cache write + network refresh ---

    private suspend fun refreshLibraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> {
        val session = readSession(query.serverId) ?: return unauthorized(query.serverId)
        return when (val result = datasource.libraries(session, query)) {
            is DatasourceResult.Success -> {
                writeCachedLibraries(query.serverId, result.value)
                DomainResult.Success(result.value)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private suspend fun refreshLatest(query: MediaQuery, cacheKey: String): DomainResult<List<MediaItem>> {
        val session = readSession(query.serverId) ?: return unauthorized(query.serverId)
        return when (val result = datasource.latest(session, query)) {
            is DatasourceResult.Success -> {
                writeCachedItems(query.serverId, cacheKey, result.value.items)
                DomainResult.Success(result.value.items)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private suspend fun refreshBrowse(query: MediaQuery, cacheKey: String): DomainResult<List<MediaItem>> {
        val session = readSession(query.serverId) ?: return unauthorized(query.serverId)
        return when (val result = datasource.browse(session, query)) {
            is DatasourceResult.Success -> {
                writeCachedItems(query.serverId, cacheKey, result.value.items)
                DomainResult.Success(result.value.items)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private suspend fun refreshGenres(query: GenreQuery, cacheKey: String): DomainResult<List<Genre>> {
        val session = readSession(query.serverId) ?: return unauthorized(query.serverId)
        return when (val result = datasource.genres(session, query)) {
            is DatasourceResult.Success -> {
                writeCachedGenres(query.serverId, query.libraryId, cacheKey, result.value)
                DomainResult.Success(result.value)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private fun writeCachedLibraries(serverId: ServerId, libraries: List<LibrarySummary>) {
        val now = clock()
        cache.transaction {
            libraries.forEach { lib ->
                cache.cachedLibraryQueries.insertOrReplace(
                    server_id = serverId.value,
                    library_id = lib.id.value,
                    name = lib.name,
                    supported_types = lib.supportedTypes.joinToString(",") { it.name },
                    cached_at_epoch_ms = now,
                )
                lib.images.forEach { image ->
                    cache.cachedMediaImageQueries.insertOrReplace(
                        server_id = serverId.value,
                        media_id = lib.id.value,
                        url = image.url,
                        kind = image.kind.name,
                    )
                }
            }
            cache.cacheMetadataQueries.upsert(
                cache_key = "libraries:${serverId.value}",
                server_id = serverId.value,
                last_refresh_epoch_ms = now,
            )
        }
    }

    private fun writeCachedItems(serverId: ServerId, cacheKey: String, items: List<MediaItem>) {
        val now = clock()
        cache.transaction {
            cache.cachedQueryResultQueries.deleteByCacheKey(cacheKey)
            items.forEachIndexed { index, item ->
                cache.cachedMediaItemQueries.insertOrReplace(
                    server_id = serverId.value,
                    media_id = item.ref.mediaId.value,
                    title = item.title,
                    type = item.type.name,
                    library_id = item.libraryId?.value,
                    overview = item.overview,
                    runtime_ms = item.runtime?.inWholeMilliseconds,
                    production_year = item.productionYear?.toLong(),
                    production_end_year = item.productionEndYear?.toLong(),
                    episode_count = item.episodeCount?.toLong(),
                    community_rating = item.communityRating,
                    cached_at_epoch_ms = now,
                )
                item.images.forEach { image ->
                    cache.cachedMediaImageQueries.insertOrReplace(
                        server_id = serverId.value,
                        media_id = item.ref.mediaId.value,
                        url = image.url,
                        kind = image.kind.name,
                    )
                }
                cache.cachedQueryResultQueries.insertOrReplace(
                    cache_key = cacheKey,
                    media_id = item.ref.mediaId.value,
                    server_id = serverId.value,
                    position = index.toLong(),
                )
            }
            cache.cacheMetadataQueries.upsert(
                cache_key = cacheKey,
                server_id = serverId.value,
                last_refresh_epoch_ms = now,
            )
        }
    }

    private fun writeCachedGenres(
        serverId: ServerId,
        libraryId: me.paxton.yanamix.domain.id.LibraryId,
        cacheKey: String,
        genres: List<Genre>,
    ) {
        val now = clock()
        cache.transaction {
            cache.cachedGenreQueries.deleteByLibrary(serverId.value, libraryId.value)
            genres.forEach { genre ->
                cache.cachedGenreQueries.insertOrReplace(
                    server_id = serverId.value,
                    library_id = libraryId.value,
                    genre_id = genre.id.value,
                    name = genre.name,
                    cached_at_epoch_ms = now,
                )
                genre.images.forEach { image ->
                    cache.cachedMediaImageQueries.insertOrReplace(
                        server_id = serverId.value,
                        media_id = genre.id.value,
                        url = image.url,
                        kind = image.kind.name,
                    )
                }
            }
            cache.cacheMetadataQueries.upsert(
                cache_key = cacheKey,
                server_id = serverId.value,
                last_refresh_epoch_ms = now,
            )
        }
    }

    private fun MediaQuery.browseCacheKey(): String = buildString {
        // v2：ADR-0040 v1.1 缓存表新增 episode_count / community_rating 列，且 browse Fields 在
        //   ADR-0040 v1.0 已补 CommunityRating；v1 缓存行既无该列数据、表中也无新列，递增使其失效，
        //   升级后首次进媒体库即拉新数据带角标（而非等 12h TTL）。
        // v3：ADR-0040 v1.2 集数角标语义修正——Series 由 ChildCount（季数）改为 RecursiveItemCount（全季总集数），
        //   且 browse Fields 在 v1.2 才补上 ChildCount/RecursiveItemCount（此前从未请求，episode_count 恒为 null）；
        //   v2 缓存行的 episode_count 要么为 null、要么是错误的季数，故递增使其失效。
        // v4：ADR-0040 v1.3 评分新增 CriticRating fallback——browse Fields 追加 CriticRating，且 community_rating
        //   存储值由「纯 CommunityRating」改为「CommunityRating ?: CriticRating/10」；v3 缓存行无 critic 数据、
        //   亦未应用 fallback 解析，故递增使其失效。
        append("browse:v4:").append(serverId.value)
        append(":").append(libraryId?.value.orEmpty())
        append(":").append(genreId?.value.orEmpty())
        append(":").append(mediaTypes.map { it.name }.sorted().joinToString(","))
        append(":").append(recursive?.toString().orEmpty())
        append(":").append(sort?.field?.name.orEmpty())
        append(":").append(sort?.direction?.name.orEmpty())
        append(":").append(page.offset)
        append(":").append(page.limit?.toString().orEmpty())
    }

    // --- Session resolution (same as old RealMediaRepository) ---

    private suspend fun readSession(serverId: ServerId): DatasourceAuthSession? {
        val raw = settingsStore.readString(serversKey) ?: return null
        val record = json.decodeFromString(ServerRecordsDto.serializer(), raw).servers.find { it.id == serverId.value } ?: return null
        val session = record.session ?: return null
        val token = tokenStore.read(RealServerRepository.tokenKey(serverId)) ?: return null
        return DatasourceAuthSession(
            sessionId = session.sessionId,
            serverId = serverId,
            serverUrl = record.baseUrl,
            user = DatasourceUser(
                id = UserId(session.userId),
                displayName = session.userName,
            ),
            authState = DatasourceAuthState.Authenticated,
            accessToken = token,
        )
    }

    private suspend inline fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> = try {
        block()
    } catch (error: Throwable) {
        DomainResult.Failure(DomainError.ExternalFailure("Media repository storage failure.", error.message))
    }

    private fun <T> unauthorized(serverId: ServerId): DomainResult<T> =
        DomainResult.Failure(DomainError.Unauthorized("No active Emby session for server: ${serverId.value}"))

    private companion object {
        const val serversKey = "emby.servers"

        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    }
}

package me.paxton.yanamix.data.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.time.Instant
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.ItemCacheSource
import me.paxton.yanamix.data.cache.MediaMembershipStore
import me.paxton.yanamix.data.cache.MembershipListKind
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.currentEpochMs
import me.paxton.yanamix.data.playback.PlaybackSeriesDetailCache
import me.paxton.yanamix.data.server.AuthSessionLifecycle
import me.paxton.yanamix.data.sync.PendingOperationInput
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.PersonSearchItem
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.media.Tag
import me.paxton.yanamix.domain.media.TagQuery
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.repository.SessionIdentity
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class CachingMediaRepository internal constructor(
    private val datasource: MediaDatasource,
    private val sqlCacheLifecycle: SqlCacheLifecycle,
    private val sharedScopeMediaGc: SharedScopeMediaGc,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    // Borrow the owner's scope. A permanent child here would prevent callers waiting for
    // the refresh jobs from ever reaching an idle state. DataResources owns it in production.
    private val refreshScope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
    private val clock: () -> Long = { currentEpochMs() },
    private val cacheMaxAgeMs: Long = 12 * 60 * 60 * 1000L,
    private val logger: AppLogger? = null,
    private val inFlightCoordinator: CacheInFlightCoordinator = CacheInFlightCoordinator(),
    private val pendingOperationStore: PendingOperationStore? = null,
    private val storageContext: CoroutineContext = Dispatchers.IO,
    private val monotonicClock: () -> Long = ::currentMonotonicNanos,
    private val attributionResolveConcurrency: Int = DEFAULT_ATTRIBUTION_RESOLVE_CONCURRENCY,
    private val authSessionLifecycle: AuthSessionLifecycle = AuthSessionLifecycle(),
    private val membershipSeriesHydrationConcurrency: Int = MediaCacheMembership.DEFAULT_SERIES_HYDRATION_CONCURRENCY,
) : MediaRepository, CachedMediaSummarySource, PlaybackSeriesDetailCache {
    init {
        require(attributionResolveConcurrency > 0) {
            "attributionResolveConcurrency must be positive, got $attributionResolveConcurrency"
        }
        require(membershipSeriesHydrationConcurrency > 0) {
            "membershipSeriesHydrationConcurrency must be positive, got $membershipSeriesHydrationConcurrency"
        }
    }

    private val commits = MediaCacheCommitPipeline(sqlCacheLifecycle, inFlightCoordinator, monotonicClock, logger, ::readSession)
    private val cacheSnapshots = MediaCacheSnapshots(sqlCacheLifecycle, storageContext)
    private val writes = MediaCacheWrites(sqlCacheLifecycle, sharedScopeMediaGc, clock, logger, commits, ::readSession)
    private val membership = MediaCacheMembership(
        datasource = datasource,
        sqlCacheLifecycle = sqlCacheLifecycle,
        refreshScope = refreshScope,
        clock = clock,
        logger = logger,
        storageContext = storageContext,
        snapshots = cacheSnapshots,
        writes = writes,
        commits = commits,
        readSession = ::readSession,
        seriesHydrationConcurrency = membershipSeriesHydrationConcurrency,
    )
    private val sessionIdentityTracker = SessionIdentityTracker(storageContext, ::readSession)
    private val refreshLogger = MediaRefreshLogger(logger, ::readSession)
    private val searchFilterOptionsCache = SearchFilterOptionsCache(
        datasource = datasource,
        refreshScope = refreshScope,
        clock = clock,
        cacheMaxAgeMs = cacheMaxAgeMs,
        readSession = ::readSession,
    )
    private val libraryAttributionResolver = LibraryAttributionResolver(
        datasource = datasource,
        sqlCacheLifecycle = sqlCacheLifecycle,
        commits = commits,
        clock = clock,
        storageContext = storageContext,
        attributionResolveConcurrency = attributionResolveConcurrency,
        readSession = ::readSession,
    )
    private val resourceObserver = RealtimeResourceObserver(
        sqlCacheLifecycle = sqlCacheLifecycle,
        commits = commits,
        refreshLogger = refreshLogger,
        refreshScope = refreshScope,
        clock = clock,
        cacheMaxAgeMs = cacheMaxAgeMs,
        storageContext = storageContext,
        logger = logger,
        readSession = ::readSession,
    )

    // Separate typed registries are part of reader identity; no cross-reader payload cast/replay.
    private val libraryReads = SharedCacheReadSource<CacheReadIdentity, List<LibrarySummary>>(refreshScope)
    private val browseReads = SharedCacheReadSource<CacheReadIdentity, List<MediaItem>>(refreshScope)
    private val watchHistoryReads = SharedCacheReadSource<CacheReadIdentity, List<MediaItem>>(refreshScope)
    private val favoriteReads = SharedCacheReadSource<CacheReadIdentity, List<MediaItem>>(refreshScope)
    private val favoritePeopleReads = SharedCacheReadSource<CacheReadIdentity, List<PersonSearchItem>>(refreshScope)

    init {
        pendingOperationStore?.detailSummaryMaterializer = ::materializeSummaryFromCachedDetail
    }

    internal suspend fun synchronizeLibraryMembership(serverId: ServerId): DomainResult<Unit> =
        membership.synchronizeLibraryMembership(serverId)

    internal fun onSessionUpdated(serverId: ServerId) {
        searchFilterOptionsCache.evict(serverId)
        membership.onSessionUpdated(serverId)
    }

    internal suspend fun onSessionChanged(serverId: ServerId) {
        sessionIdentityTracker.onSessionChanged(serverId)
    }

    override fun observeSessionGeneration(serverId: ServerId): Flow<Long> =
        sessionIdentityTracker.observeSessionGeneration(serverId)

    override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<SessionIdentity> =
        sessionIdentityTracker.currentSessionIdentity(serverId)

    internal fun materializeSummaryFromCachedDetail(scope: CacheScope, mediaId: MediaId): Boolean =
        writes.materializeSummaryFromCachedDetail(scope, mediaId)

    internal fun materializeEpisodeSummaryFromCachedSeries(scope: CacheScope, mediaId: MediaId): Boolean =
        writes.materializeEpisodeSummaryFromCachedSeries(scope, mediaId)

    override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = withStorageErrorMapping(storageContext) {
        cachedLoad(
            operation = "获取媒体库列表",
            kind = CachedContentKind.Libraries,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.librariesCacheKey(scope) },
            readCached = { scope, key -> cacheSnapshots.readCachedLibraries(scope, key) },
            refresh = { context -> refreshLibraries(query, context) },
        )
    }

    override suspend fun collectionCounts(serverId: ServerId): DomainResult<MediaCollectionCounts> = withStorageErrorMapping(storageContext) {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.collectionCounts(session)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun lastPlayedDate(serverId: ServerId): DomainResult<Instant?> = withStorageErrorMapping(storageContext) {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.lastPlayedDate(session)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override fun observeLibraries(query: LibraryQuery): Flow<Resource<List<LibrarySummary>>> =
        resourceObserver.observeCachedResource(
            operation = "获取媒体库列表",
            sharedReads = libraryReads,
            kind = CachedContentKind.Libraries,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.librariesCacheKey(scope) },
            observeCached = { scope, key -> cacheSnapshots.observeCachedLibraries(scope, key) },
            readCached = { scope, key -> cacheSnapshots.readCachedLibraries(scope, key) },
            refresh = { context -> refreshLibraries(query, context) },
        )

    override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
        resourceObserver.observeCachedResource(
            operation = "获取继续观看",
            sharedReads = watchHistoryReads,
            kind = CachedContentKind.WatchHistory,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.watchHistoryCacheKey(scope) },
            observeCached = { scope, key ->
                if (membership.isMembershipProjectionInitialized(scope)) {
                    cacheSnapshots.observeDerivedItems(scope, query, key, DerivedListKind.WatchHistory)
                } else {
                    cacheSnapshots.observeCachedItems(scope, key)
                }
            },
            readCached = { scope, key ->
                if (membership.isMembershipProjectionInitialized(scope)) {
                    cacheSnapshots.readDerivedItems(scope, query, key, DerivedListKind.WatchHistory)
                } else {
                    cacheSnapshots.readCachedItems(scope, key)
                }
            },
            refresh = { context -> refreshWatchHistory(query, context) },
            maxAgeMs = 0L,
            resubscribeOnMembershipReady = true,
        )

    override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = withStorageErrorMapping(storageContext) {
        cachedLoad(
            operation = "获取题材列表",
            kind = CachedContentKind.Genres,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.genresCacheKey(scope) },
            readCached = { scope, key -> cacheSnapshots.readCachedGenres(scope, query, key) },
            refresh = { context -> refreshGenres(query, context) },
        )
    }

    override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
        resourceObserver.observeCachedResource(
            operation = "浏览媒体内容",
            sharedReads = browseReads,
            kind = CachedContentKind.Browse,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.browseCacheKey(scope) },
            observeCached = { scope, key -> cacheSnapshots.observeCachedItems(scope, key) },
            readCached = { scope, key -> cacheSnapshots.readCachedItems(scope, key) },
            refresh = { context -> refreshBrowse(query, context) },
        )

    override fun observeGenres(query: GenreQuery): Flow<Resource<List<Genre>>> =
        resourceObserver.observeGenresResource(
            query = query,
            readCachedRows = { rows -> cacheSnapshots.readCachedGenres(rows, query) },
            readCached = { scope, key -> cacheSnapshots.readCachedGenres(scope, query, key) },
            refresh = { context -> refreshGenres(query, context) },
        )

    override suspend fun tags(query: TagQuery): DomainResult<List<Tag>> = withStorageErrorMapping(storageContext) {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.tags(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping(storageContext) {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        val expectedFingerprint = session.fingerprint()
        val result = datasource.search(session, query)
        if (readSession(query.serverId)?.fingerprint() != expectedFingerprint) {
            return@withStorageErrorMapping supersededSessionFailure("Search result was superseded by a session change.")
        }
        when (result) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun findByExternalIds(
        serverId: ServerId,
        externalIds: Map<ExternalIdSource, String>,
        mediaTypes: Set<MediaType>,
    ): DomainResult<List<MediaItem>> = withStorageErrorMapping(storageContext) {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.findByExternalIds(session, externalIds, mediaTypes)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> = withStorageErrorMapping(storageContext) {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        val expectedFingerprint = session.fingerprint()
        val result = datasource.searchResults(session, query)
        if (readSession(query.serverId)?.fingerprint() != expectedFingerprint) {
            return@withStorageErrorMapping supersededSessionFailure("Search results were superseded by a session change.")
        }
        when (result) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
        withStorageErrorMapping(storageContext) {
            val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
            val expectedFingerprint = session.fingerprint()
            val result = datasource.searchSuggestions(session, query)
            if (readSession(query.serverId)?.fingerprint() != expectedFingerprint) {
                return@withStorageErrorMapping supersededSessionFailure("Search suggestions were superseded by a session change.")
            }
            when (result) {
                is DatasourceResult.Success -> DomainResult.Success(result.value)
                is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
            }
        }

    override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> =
        withStorageErrorMapping(storageContext) {
            searchFilterOptionsCache.load(query)
        }

    override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = withStorageErrorMapping(storageContext) {
        val authVersion = authSessionLifecycle.currentVersion(ref.serverId)
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        if (!authSessionLifecycle.isCurrent(ref.serverId, authVersion)) {
            return@withStorageErrorMapping unauthorized(ref.serverId)
        }
        refreshDetail(session, CacheScope(ref.serverId, session.user.id), ref, authVersion).result
    }

    override fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> =
        resourceObserver.observeRealtimeResource(
            serverId = ref.serverId,
            observeCached = { scope -> cacheSnapshots.observeCachedDetail(scope, ref) },
            readCached = { scope -> cacheSnapshots.readCachedDetail(scope, ref) },
            refresh = { session, scope -> refreshDetail(session, scope, ref) },
            applyEffectiveUserStates = { scope, detail, minConfirmedCachedAtEpochMs ->
                cacheSnapshots.applyEffectiveUserStates(scope, detail, minConfirmedCachedAtEpochMs)
            },
            observeEffectiveUserStates = { scope, detail, minConfirmedCachedAtEpochMs ->
                cacheSnapshots.observeEffectiveUserStates(scope, detail, minConfirmedCachedAtEpochMs)
            },
        )

    override suspend fun cachedDetail(ref: MediaRef): DomainResult<MediaDetail> =
        readSingleCached(ref.serverId, cachedDetailOperation) { scope ->
            cacheSnapshots.readCachedDetail(scope, ref)
        }

    override fun captureCacheGeneration(serverId: ServerId, userId: UserId): Any =
        sqlCacheLifecycle.currentReadGeneration(CacheScope(serverId, userId))

    override suspend fun readFresh(seriesRef: MediaRef, userId: UserId): MediaDetail? =
        withContext(storageContext) {
            val scope = CacheScope(seriesRef.serverId, userId)
            when (val read = cacheSnapshots.readCachedDetail(scope, seriesRef)) {
                is CacheRead.Hit -> {
                    if (resourceObserver.isStale(read.lastLoadedAtEpochMs, cacheMaxAgeMs)) {
                        refreshLogger.logCacheResult(cachedDetailOperation, seriesRef.serverId, LogContext.CACHE_RESULT_HIT_STALE)
                        null
                    } else {
                        refreshLogger.logCacheResult(cachedDetailOperation, seriesRef.serverId, LogContext.CACHE_RESULT_HIT_FRESH)
                        read.value
                    }
                }
                is CacheRead.Corrupt -> {
                    refreshLogger.logCacheResult(cachedDetailOperation, seriesRef.serverId, LogContext.CACHE_RESULT_MISS, corruptReason = read.reason)
                    null
                }
                CacheRead.Miss -> {
                    refreshLogger.logCacheResult(cachedDetailOperation, seriesRef.serverId, LogContext.CACHE_RESULT_MISS)
                    null
                }
            }
        }

    override suspend fun writeFullSeriesDetailIfSessionMatches(
        session: DatasourceAuthSession,
        seriesRef: MediaRef,
        fullDetail: MediaDetail,
        expectedGeneration: Any?,
        canCommit: () -> Boolean,
    ): Boolean = withContext(storageContext) {
        val scope = CacheScope(seriesRef.serverId, session.user.id)
        val writeEpoch = (expectedGeneration as? SqlCacheLifecycle.ReadGeneration)
            ?.let(SqlCacheLifecycle::WriteEpoch)
            ?: sqlCacheLifecycle.currentWriteEpoch(scope)
        val responseReceivedAtEpochMs = clock()
        writes.writeCachedDetail(
            scope = scope,
            expectedFingerprint = session.fingerprint(),
            expectedWriteEpoch = writeEpoch,
            ref = seriesRef,
            detail = fullDetail,
            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
            canCommit = {
                (expectedGeneration !is SqlCacheLifecycle.ReadGeneration ||
                    sqlCacheLifecycle.isCurrentReadGeneration(scope, expectedGeneration)) &&
                    canCommit()
            },
        ) is CacheWriteOutcome.Committed
    }

    override suspend fun cachedSummary(ref: MediaRef): DomainResult<MediaItem> =
        readSingleCached(ref.serverId, cachedSummaryOperation) { scope ->
            cacheSnapshots.readCachedMediaSummary(scope, ref)
        }

    override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = withStorageErrorMapping(storageContext) {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        refreshPersonDetail(session, CacheScope(ref.serverId, session.user.id), ref).result
    }

    override fun observePersonDetails(ref: PersonRef): Flow<Resource<PersonDetail>> =
        resourceObserver.observeRealtimeResource(
            serverId = ref.serverId,
            observeCached = { scope -> cacheSnapshots.observeCachedPersonDetail(scope, ref) },
            readCached = { scope -> cacheSnapshots.readCachedPersonDetail(scope, ref) },
            refresh = { session, scope -> refreshPersonDetail(session, scope, ref) },
            applyEffectiveUserStates = { scope, detail, minConfirmedCachedAtEpochMs ->
                cacheSnapshots.applyEffectiveUserStates(scope, detail, minConfirmedCachedAtEpochMs)
            },
            observeEffectiveUserStates = { scope, detail, minConfirmedCachedAtEpochMs ->
                cacheSnapshots.observeEffectiveUserStates(scope, detail, minConfirmedCachedAtEpochMs)
            },
        )

    override suspend fun cachedPersonDetail(ref: PersonRef): DomainResult<PersonDetail> =
        readSingleCached(ref.serverId, cachedPersonDetailOperation) { scope ->
            cacheSnapshots.readCachedPersonDetail(scope, ref)
        }

    override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = withStorageErrorMapping(storageContext) {
        withNewTrace {
            val store = pendingOperationStore
                ?: return@withNewTrace DomainResult.Failure(
                    DomainError.StorageFailure("Pending operation store is not configured."),
                )
            val deletionEpoch = store.currentDeletionEpoch(ref.serverId.value)
            val session = readSession(ref.serverId) ?: return@withNewTrace unauthorized(ref.serverId)
            val enqueued = store.enqueueIfCurrent(
                PendingOperationInput(
                    serverId = session.serverId.value,
                    userId = session.user.id.value,
                    entityId = ref.mediaId.value,
                    kind = PendingOperationKind.SetFavorite,
                    payload = favorite.toString(),
                ),
                expectedDeletionEpoch = deletionEpoch,
            ) {
                dataChangeBus.emit(DataChangeEvent.FavoriteChanged(ref, favorite))
            }
            if (enqueued == null) return@withNewTrace unauthorized(ref.serverId)
            DomainResult.Success(Unit)
        }
    }

    override suspend fun cacheItemLibraryAttribution(
        serverId: ServerId,
        entries: Map<MediaId, LibraryId>,
    ) = libraryAttributionResolver.cacheItemLibraryAttribution(serverId, entries)

    override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> =
        libraryAttributionResolver.resolveItemLibraryId(ref)

    override suspend fun resolveItemLibraryIds(
        serverId: ServerId,
        itemIds: Set<MediaId>,
    ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> =
        libraryAttributionResolver.resolveItemLibraryIds(serverId, itemIds)

    override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> {
        if (query.favoritePeople) {
            return resourceObserver.observeCachedResource(
                operation = "获取演员收藏",
                sharedReads = favoritePeopleReads,
                kind = CachedContentKind.FavoritePeople,
                serverId = query.serverId,
                cachePolicy = query.cachePolicy,
                cacheKey = { scope -> query.favoritesCacheKey(scope) },
                observeCached = { scope, key -> cacheSnapshots.observeCachedPersonList(scope, key) },
                readCached = { scope, key -> cacheSnapshots.readCachedPersonList(scope, key) },
                refresh = { context -> refreshFavoritePeople(query, context) },
                maxAgeMs = 0L,
            ).mapResourceValue { people -> people.map(SearchResult::Person) }
        }
        return resourceObserver.observeCachedResource(
            operation = "获取收藏列表",
            sharedReads = favoriteReads,
            kind = CachedContentKind.Favorites,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.favoritesCacheKey(scope) },
            observeCached = { scope, key ->
                if (membership.isMembershipProjectionInitialized(scope)) {
                    cacheSnapshots.observeDerivedItems(scope, query, key, DerivedListKind.Favorites)
                } else {
                    cacheSnapshots.observeCachedItems(scope, key)
                }
            },
            readCached = { scope, key ->
                if (membership.isMembershipProjectionInitialized(scope)) {
                    cacheSnapshots.readDerivedItems(scope, query, key, DerivedListKind.Favorites)
                } else {
                    cacheSnapshots.readCachedItems(scope, key)
                }
            },
            refresh = { context -> refreshFavorites(query, context) },
            maxAgeMs = 0L,
            resubscribeOnMembershipReady = true,
        ).mapResourceValue { items -> items.map(SearchResult::Media) }
    }

    override fun observeCachedSummary(ref: MediaRef): Flow<Resource<MediaItem>> = channelFlow {
        withNewTrace {
            val scope = readCacheScope(ref.serverId)
            if (scope == null) {
                send(
                    Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = DomainError.Unauthorized(
                            "No active Emby session for server: ${ref.serverId.value}",
                        ),
                    ),
                )
                return@withNewTrace
            }
            cacheSnapshots.observeCachedMediaSummary(scope, ref)
                .map { read -> read.toLocalResource() }
                .distinctUntilChanged()
                .collect { send(it) }
        }
    }.catch { error ->
        if (error is CancellationException) throw error
        emit(
            Resource(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = false,
                lastFailure = DomainError.StorageFailure(
                    "Media repository storage failure.",
                    error.message,
                ),
            ),
        )
    }.flowOn(storageContext)

    private suspend fun <T> readSingleCached(
        serverId: ServerId,
        operation: String,
        read: suspend (CacheScope) -> CacheRead<T>,
    ): DomainResult<T> = withStorageErrorMapping(storageContext) {
        withNewTrace {
            val scope = readCacheScope(serverId)
                ?: return@withNewTrace unauthorized<T>(serverId)
            when (val result = read(scope)) {
                is CacheRead.Hit -> {
                    refreshLogger.logCacheResult(operation, serverId, LogContext.CACHE_RESULT_HIT_FRESH)
                    DomainResult.Success(result.value)
                }
                is CacheRead.Corrupt -> {
                    refreshLogger.logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS, corruptReason = result.reason)
                    cacheOnlyMiss()
                }
                CacheRead.Miss -> {
                    refreshLogger.logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS)
                    cacheOnlyMiss()
                }
            }
        }
    }

    private suspend fun <T> cachedLoad(
        operation: String,
        kind: CachedContentKind,
        serverId: ServerId,
        cachePolicy: CachePolicy,
        cacheKey: (CacheScope) -> String,
        readCached: suspend (CacheScope, String) -> CacheRead<T>,
        refresh: suspend (CacheRefreshContext) -> DomainResult<T>,
        maxAgeMs: Long = cacheMaxAgeMs,
    ): DomainResult<T> = resourceObserver.cachedLoad(
        operation = operation,
        kind = kind,
        serverId = serverId,
        cachePolicy = cachePolicy,
        cacheKey = cacheKey,
        readCached = readCached,
        refresh = refresh,
        maxAgeMs = maxAgeMs,
    )

    private suspend fun refreshDetail(
        session: DatasourceAuthSession,
        scope: CacheScope,
        ref: MediaRef,
        expectedAuthVersion: Long? = null,
    ): RealtimeRefresh<MediaDetail> {
        val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(scope)
        return when (val result = datasource.details(session, ref)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                when (
                    val outcome = writes.writeCachedDetail(
                        scope = scope,
                        expectedFingerprint = session.fingerprint(),
                        expectedWriteEpoch = writeEpoch,
                        ref = ref,
                        detail = result.value,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        canCommit = {
                            expectedAuthVersion == null || authSessionLifecycle.isCurrent(ref.serverId, expectedAuthVersion)
                        },
                    )
                ) {
                    is CacheWriteOutcome.Committed -> RealtimeRefresh(DomainResult.Success(result.value), outcome.committedAtEpochMs)
                    CacheWriteOutcome.Failed -> RealtimeRefresh(DomainResult.Success(result.value), committedAtEpochMs = null)
                    CacheWriteOutcome.Rejected -> RealtimeRefresh(
                        DomainResult.Failure(DomainError.ExternalFailure("Detail result was superseded before cache commit.", superseded = true)),
                        committedAtEpochMs = null,
                    )
                }
            }
            is DatasourceResult.Failure -> RealtimeRefresh(DomainResult.Failure(result.error.toDomainError()), committedAtEpochMs = null)
        }
    }

    private suspend fun refreshPersonDetail(
        session: DatasourceAuthSession,
        scope: CacheScope,
        ref: PersonRef,
    ): RealtimeRefresh<PersonDetail> {
        val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(scope)
        return when (val result = datasource.personDetails(session, ref)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                when (val outcome = writes.writeCachedPersonDetail(scope, session.fingerprint(), writeEpoch, ref, result.value, responseReceivedAtEpochMs)) {
                    is CacheWriteOutcome.Committed -> RealtimeRefresh(DomainResult.Success(result.value), outcome.committedAtEpochMs)
                    CacheWriteOutcome.Failed -> RealtimeRefresh(DomainResult.Success(result.value), committedAtEpochMs = null)
                    CacheWriteOutcome.Rejected -> RealtimeRefresh(
                        DomainResult.Failure(DomainError.ExternalFailure("Person detail result was superseded before cache commit.", superseded = true)),
                        committedAtEpochMs = null,
                    )
                }
            }
            is DatasourceResult.Failure -> RealtimeRefresh(DomainResult.Failure(result.error.toDomainError()), committedAtEpochMs = null)
        }
    }

    private suspend fun refreshLibraries(query: LibraryQuery, context: CacheRefreshContext): DomainResult<List<LibrarySummary>> =
        when (val result = datasource.libraries(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                commits.commitOrReject(context, CommitWritePath.Libraries, result.value) { timing ->
                    writes.writeCachedLibraries(context.snapshot.scope, context.cacheKey, result.value, responseReceivedAtEpochMs, timing)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }

    private suspend fun refreshBrowse(query: MediaQuery, context: CacheRefreshContext): DomainResult<List<MediaItem>> =
        when (val result = datasource.browse(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                commits.commitOrReject(context, CommitWritePath.Items, result.value.items) { timing ->
                    writes.writeCachedItems(context.snapshot.scope, context.cacheKey, result.value.items, ItemCacheSource.Browse, responseReceivedAtEpochMs, timing = timing)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }

    private suspend fun refreshWatchHistory(query: MediaQuery, context: CacheRefreshContext): DomainResult<List<MediaItem>> =
        when (val result = datasource.watchHistory(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                val reconcileAbsent = isCompleteUnscopedList(query, result.value)
                commits.commitOrReject(context, CommitWritePath.Items, result.value.items) { timing ->
                    writes.timingTransaction(timing) {
                        val removedMediaRoots = writes.writeCachedItems(
                            context.snapshot.scope,
                            context.cacheKey,
                            result.value.items,
                            ItemCacheSource.WatchHistory,
                            responseReceivedAtEpochMs,
                            runScopeGc = false,
                            timing = timing,
                        )
                        MediaMembershipStore(sqlCacheLifecycle.sqlCache).reconcileSingleListRefresh(
                            scope = context.snapshot.scope,
                            kind = MembershipListKind.WatchHistory,
                            returnedMediaIds = result.value.items.map { it.ref.mediaId },
                            reconcileAbsent = reconcileAbsent,
                            mediaTypes = query.mediaTypes,
                            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        )
                        writes.runScopeMediaGc(context.snapshot.scope, timing, forceImageGc = removedMediaRoots)
                    }
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }

    private suspend fun refreshFavorites(query: MediaQuery, context: CacheRefreshContext): DomainResult<List<MediaItem>> =
        when (val result = datasource.favorites(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                val items = result.value.items.map { searchResult ->
                    (searchResult as? SearchResult.Media)?.item
                        ?: return DomainResult.Failure(
                            DomainError.ExternalFailure("Favorites media path returned a non-media result.", searchResult::class.simpleName),
                        )
                }
                val responseReceivedAtEpochMs = clock()
                val reconcileAbsent = isCompleteUnscopedList(query, result.value)
                commits.commitOrReject(context, CommitWritePath.Items, items) { timing ->
                    writes.timingTransaction(timing) {
                        val removedMediaRoots = writes.writeCachedItems(
                            context.snapshot.scope,
                            context.cacheKey,
                            items,
                            ItemCacheSource.Favorites,
                            responseReceivedAtEpochMs,
                            runScopeGc = false,
                            timing = timing,
                        )
                        MediaMembershipStore(sqlCacheLifecycle.sqlCache).reconcileSingleListRefresh(
                            scope = context.snapshot.scope,
                            kind = MembershipListKind.Favorites,
                            returnedMediaIds = items.map { it.ref.mediaId },
                            reconcileAbsent = reconcileAbsent,
                            mediaTypes = query.mediaTypes,
                            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        )
                        writes.runScopeMediaGc(context.snapshot.scope, timing, forceImageGc = removedMediaRoots)
                    }
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }

    private fun isCompleteUnscopedList(query: MediaQuery, page: PagedResult<*>): Boolean =
        query.libraryId == null &&
            query.genreId == null &&
            query.genreName.isNullOrBlank() &&
            query.tagId == null &&
            query.recursive != false &&
            query.page.offset == 0 &&
            query.page.limit == null &&
            page.nextPage == null &&
            (page.totalRecordCount == null || page.items.size >= page.totalRecordCount!!)

    private suspend fun refreshFavoritePeople(
        query: MediaQuery,
        context: CacheRefreshContext,
    ): DomainResult<List<PersonSearchItem>> =
        when (val result = datasource.favorites(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                val people = result.value.items.map { searchResult ->
                    (searchResult as? SearchResult.Person)?.person
                        ?: return DomainResult.Failure(
                            DomainError.ExternalFailure("Favorites people path returned a non-person result.", searchResult::class.simpleName),
                        )
                }
                commits.commitOrReject(context, CommitWritePath.People, people) { timing ->
                    writes.writeCachedPersonList(context.snapshot.scope, context.cacheKey, people, timing)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }

    private suspend fun refreshGenres(query: GenreQuery, context: CacheRefreshContext): DomainResult<List<Genre>> =
        when (val result = datasource.genres(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                commits.commitOrReject(context, CommitWritePath.Genres, result.value) { timing ->
                    writes.writeCachedGenres(context.snapshot.scope, query.libraryId, context.cacheKey, result.value, timing)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }

    private suspend fun readCacheScope(serverId: ServerId): CacheScope? =
        readSession(serverId)?.let { session -> CacheScope(serverId, session.user.id) }

    private suspend fun readSession(serverId: ServerId): DatasourceAuthSession? =
        readStoredSession(serverId, settingsStore, tokenStore)

    private fun supersededSessionFailure(message: String): DomainResult.Failure = DomainResult.Failure(
        DomainError.ExternalFailure(message, superseded = true),
    )

    private fun <T> cacheOnlyMiss(): DomainResult<T> =
        DomainResult.Failure(DomainError.NotFound("Not found"))

    companion object {
        // 单条 selectLibraryIdByItemIds 语句的 item_id 分块上限（远低于 SQLite 999 参数上限）。
        internal const val ATTRIBUTION_QUERY_CHUNK_SIZE = 500
        // 冷缓存归属回源的默认并发上限（6~8 区间，避免压垮媒体服务器连接池）。
        internal const val DEFAULT_ATTRIBUTION_RESOLVE_CONCURRENCY = 8
    }
}

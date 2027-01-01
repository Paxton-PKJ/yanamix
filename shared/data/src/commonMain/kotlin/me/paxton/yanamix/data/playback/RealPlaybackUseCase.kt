package me.paxton.yanamix.data.playback

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.mapStorageErrors
import me.paxton.yanamix.data.media.CacheIdentity
import me.paxton.yanamix.data.media.CacheInFlightCoordinator
import me.paxton.yanamix.data.media.CacheRefreshIntent
import me.paxton.yanamix.data.media.SessionCoordinationKey
import me.paxton.yanamix.data.media.SessionFingerprint
import me.paxton.yanamix.data.media.WriteEpochCoordinationKey
import me.paxton.yanamix.data.media.fingerprint
import me.paxton.yanamix.data.media.readStoredSession
import me.paxton.yanamix.data.server.AuthSessionLifecycle
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.sync.decodePendingProgressPayload
import me.paxton.yanamix.data.sync.decodePendingStopPayload
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.playback.resolver.PlaybackPreference
import me.paxton.yanamix.playback.resolver.PlaybackResolver
import me.paxton.yanamix.playback.session.PlaybackProgressReportReason
import me.paxton.yanamix.playback.session.PlaybackSessionManager
import me.paxton.yanamix.playback.session.PlaybackSessionPrepareRequest
import me.paxton.yanamix.playback.session.toPlaybackError
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.videoplayer.api.CachedPlaybackSource
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerEpisode
import me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext
import me.paxton.yanamix.videoplayer.api.PlayerMedia

class RealPlaybackUseCase(
    private val datasource: MediaDatasource,
    private val settingsStore: SettingsStore,
    private val systemLanguageProvider: SystemLanguageProvider,
    private val tokenStore: TokenStore,
    private val resolver: PlaybackResolver,
    private val sessionManager: PlaybackSessionManager,
    private val playerFactory: MediaPlayerFactory,
    private val trackSelectionRepository: TrackSelectionRepository,
    /**
     * 播放信息文件固有部分的缓存（ADR-0057）。null = 本环境没有 SQL 缓存（fake 仓库 / 未注入的测试），
     * 此时 [resolvePlayback] 行为与本轮改动前完全一致：不读、不写，照旧每次真协商。
     */
    private val playbackTracksCache: PlaybackTracksCache? = null,
    private val playbackCacheCoordinator: CacheInFlightCoordinator = CacheInFlightCoordinator(),
    private val cache: YanamixCache? = null,
    private val storageContext: CoroutineContext = EmptyCoroutineContext,
    private val sqlCacheLifecycle: SqlCacheLifecycle? = null,
    private val pendingOperationStore: PendingOperationStore? = null,
    private val seriesDetailCache: PlaybackSeriesDetailCache? = null,
    private val authSessionLifecycle: AuthSessionLifecycle = AuthSessionLifecycle(),
) : PlaybackUseCase, CachedPlaybackTracksSource {
    private val latestPrepareSequence = MutableStateFlow(0L)

    override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> {
        val prepareSequence = nextPrepareSequence()
        return withStorageErrorMapping {
            val serverDeletionEpoch = pendingOperationStore?.currentDeletionEpoch(request.ref.serverId.value)
            val authVersion = authSessionLifecycle.currentVersion(request.ref.serverId)
            val session = readSession(request.ref.serverId) ?: return@withStorageErrorMapping unauthorized(request.ref.serverId)
            if (!authSessionLifecycle.isCurrent(request.ref.serverId, authVersion)) {
                return@withStorageErrorMapping unauthorized(request.ref.serverId)
            }
            val sessionFingerprint = session.fingerprint()
            val seriesCacheGeneration = seriesDetailCache?.captureCacheGeneration(request.ref.serverId, session.user.id)
            val capabilities = playerFactory.resolveCapabilities()
            val playbackRequest = DatasourcePlaybackRequest(
                ref = request.ref,
                profile = capabilities.toDatasourcePlaybackProfile(),
            )
            coroutineScope {
                // Both playback negotiation and episode/movie details depend only on session and
                // request.ref, so run them concurrently in one round-trip.
                val playbackDeferred = async { datasource.playback(session, playbackRequest) }
                val detailDeferred = async { datasource.details(session, request.ref) }

                val playback = when (val result = playbackDeferred.await()) {
                    is DatasourceResult.Success -> result.value
                    is DatasourceResult.Failure -> {
                        detailDeferred.cancel()
                        return@coroutineScope DomainResult.Failure(result.error.toPlaybackError())
                    }
                }
                val userSelection = when (val result = trackSelectionRepository.get(request.ref)) {
                    is DomainResult.Success -> result.value
                    is DomainResult.Failure -> {
                        detailDeferred.cancel()
                        return@coroutineScope DomainResult.Failure(result.error.toResolverPlaybackError())
                    }
                }
                val media = when (
                    val result = resolver.resolve(
                        playback = playback,
                        preference = readPlaybackPreference().copy(preferredSourceId = userSelection?.preferredSourceId),
                        capabilities = capabilities,
                        userSelection = userSelection,
                    )
                ) {
                    is DomainResult.Success -> result.value
                    is DomainResult.Failure -> {
                        detailDeferred.cancel()
                        return@coroutineScope DomainResult.Failure(result.error.toResolverPlaybackError())
                    }
                }
                // One detail fetch serves the resume position, the overlay logo, the episode label and (for an
                // episode) the series id used to load the sibling list. A failure aborts only when resuming (the
                // position is load-critical); otherwise it degrades to no logo / no episode context.
                val detail = when (val result = detailDeferred.await()) {
                    is DatasourceResult.Success -> result.value
                    is DatasourceResult.Failure -> if (request.resume) {
                        return@coroutineScope DomainResult.Failure(result.error.toPlaybackError())
                    } else {
                        null
                    }
                }
                val remoteResumePosition = if (request.resume) detail?.watchedState?.position else null
                val resumePosition = if (request.resume) {
                    readEffectiveResumePosition(
                        serverId = request.ref.serverId,
                        userId = session.user.id,
                        mediaId = request.ref.mediaId,
                        remotePosition = remoteResumePosition,
                    )
                } else {
                    null
                }
                val episodeContext = detail?.let {
                    resolveEpisodeContext(session, request.ref, it, seriesCacheGeneration, authVersion, prepareSequence)
                }
                val mediaWithMetadata = media.copy(
                    title = detail?.title,
                    logoUrl = detail?.logoUrl(),
                    episodeContext = episodeContext,
                )
                val prepared = sessionManager.prepare(
                    PlaybackSessionPrepareRequest(
                        ref = request.ref,
                        userId = session.user.id,
                        media = mediaWithMetadata,
                        reporter = datasource.playbackReporter(session),
                        playSessionId = playback.playSessionId,
                        mediaSourceId = playback.selectedMediaSourceId(mediaWithMetadata),
                        resumePosition = resumePosition,
                        serverDeletionEpoch = serverDeletionEpoch,
                        validateBeforeInstall = {
                            validateSessionForInstall(request.ref, sessionFingerprint, authVersion, prepareSequence)
                        },
                    )
                )
                when (prepared) {
                    is DomainResult.Success -> DomainResult.Success(
                        PreparedPlayback(
                            media = prepared.value.media,
                            session = prepared.value.ref,
                            resumePosition = prepared.value.resumePosition,
                            replacedSessionStopFailure = prepared.value.replacedSessionStopFailure,
                        )
                    )
                    is DomainResult.Failure -> DomainResult.Failure(prepared.error)
                }
            }
        }
    }

    /**
     * 播放解析仍**每次都真协商**（ADR-0057 不改本方法的实时语义）：`uri` / `PlaySessionId` /
     * delivery 都是本次会话的产物，缓存不得替代它。本轮新增的只是「成功后把文件固有部分写进缓存」，
     * 供下次进详情页时 [cachedPlaybackTracks] 垫首屏。
     */
    override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> = withStorageErrorMapping {
        // 本方法此前零 trace 包裹，于是两批日志互不相干：`playbackCacheCoordinator` 的协调日志写在
        // `datasource.playback` **之前**、落在 datasource 自开的 trace（生产由 `TracingMediaDatasource`
        // 建）之外，而它自己又没有父 trace 可依附——真机实测 `PlaybackTracks` 每会话 7 条协调日志全部
        // 成为素行。这里自建 trace 后，协调日志 + datasource「请求播放信息」+ 其 HTTP 聚成一个盒子
        // （datasource 的 `withNewTrace` 是「有则复用」，不会另开）。
        withNewTrace {
            val session = readSession(ref.serverId) ?: return@withNewTrace unauthorized(ref.serverId)
            val sessionFingerprint = session.fingerprint()
            val writeEpoch = sqlCacheLifecycle?.currentWriteEpoch(CacheScope(ref.serverId, session.user.id))
            val identity = CacheIdentity(
                serverId = ref.serverId.value,
                userId = session.user.id.value,
                kind = playbackTracksCacheKind,
                cacheKey = ref.mediaId.value,
                sessionScope = SessionCoordinationKey.of(sessionFingerprint),
                writeEpoch = writeEpoch?.let(WriteEpochCoordinationKey::of),
            )
            playbackCacheCoordinator.execute(identity, CacheRefreshIntent.DefaultMiss) { commitIfCurrent ->
                val capabilities = playerFactory.resolveCapabilities()
                val playbackRequest = DatasourcePlaybackRequest(
                    ref = ref,
                    profile = capabilities.toDatasourcePlaybackProfile(),
                )
                val playback = when (val result = datasource.playback(session, playbackRequest)) {
                    is DatasourceResult.Success -> result.value
                    is DatasourceResult.Failure -> return@execute DomainResult.Failure(result.error.toPlaybackError())
                }
                val userSelection = when (val result = trackSelectionRepository.get(ref)) {
                    is DomainResult.Success -> result.value
                    is DomainResult.Failure -> return@execute DomainResult.Failure(result.error.toResolverPlaybackError())
                }
                when (
                    val result = resolver.resolve(
                        playback = playback,
                        preference = readPlaybackPreference().copy(preferredSourceId = userSelection?.preferredSourceId),
                        capabilities = capabilities,
                        userSelection = userSelection,
                    )
                ) {
                    is DomainResult.Success -> {
                        var sessionValid = true
                        if (playbackTracksCache != null) {
                            commitIfCurrent {
                                if (playbackTracksCache is PlaybackTracksCacheStore) {
                                    playbackTracksCache.writeFenced(
                                        ref = ref,
                                        userId = session.user.id,
                                        playback = playback,
                                        media = result.value,
                                        expectedWriteEpoch = writeEpoch,
                                        validateSession = {
                                            val current = readSession(ref.serverId)?.fingerprint() == sessionFingerprint
                                            if (!current) sessionValid = false
                                            current
                                        },
                                    )
                                } else {
                                    val current = readSession(ref.serverId)?.fingerprint() == sessionFingerprint
                                    if (!current) {
                                        sessionValid = false
                                        false
                                    } else {
                                        playbackTracksCache.write(ref, session.user.id, playback, result.value)
                                        true
                                    }
                                }
                            }
                        }
                        if (!sessionValid || readSession(ref.serverId)?.fingerprint() != sessionFingerprint) {
                            DomainResult.Failure(
                                PlaybackError.AuthenticationExpired(
                                    "Active Emby session changed before playback resolution completed for server: ${ref.serverId.value}",
                                ),
                            )
                        } else {
                            DomainResult.Success(result.value)
                        }
                    }
                    is DomainResult.Failure -> DomainResult.Failure(result.error.toResolverPlaybackError())
                }
            }
        }
    }

    /**
     * 文件固有部分的零网络读（ADR-0057）。命中即让详情页的选轨胶囊与媒体信息栏首帧就位，
     * 比真协商早整整一个往返。
     *
     * 未命中（无缓存源 / 行不存在 / payload 版本不认 / 解不出来）一律 [DomainError.NotFound]：
     * 本地确实没有，调用方照旧等真协商。**不回源**——回源是 [resolvePlayback] 自己的事。
     */
    override suspend fun cachedPlaybackTracks(ref: MediaRef): DomainResult<List<CachedPlaybackSource>> =
        withStorageErrorMapping {
            val cache = playbackTracksCache
                ?: return@withStorageErrorMapping DomainResult.Failure(
                    DomainError.NotFound("No local playback cache in this environment"),
                )
            val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
            cache.read(ref, session.user.id)
                ?.let { DomainResult.Success(it) }
                ?: DomainResult.Failure(DomainError.NotFound("No cached playback tracks for this item"))
        }

    // Builds the sibling-episode context for an episode by reusing a fresh, session-bound
    // CachedMediaDetail when available and falling back to datasource.details (with session-verified
    // cache write-back) on cache miss, expiration, or stale episode/progress state. Returns null
    // for movies, when the series id is unknown, or when the series fetch fails — episode navigation
    // degrades to absent rather than blocking playback.
    private suspend fun resolveEpisodeContext(
        session: DatasourceAuthSession,
        ref: MediaRef,
        detail: MediaDetail,
        seriesCacheGeneration: Any?,
        authVersion: Long,
        prepareSequence: Long,
    ): PlayerEpisodeContext? {
        if (detail.type != MediaType.Episode) return null
        val seriesId = detail.seriesId ?: return null
        val seriesRef = MediaRef(ref.serverId, seriesId)
        val seriesDetail = resolveSeriesDetail(session, ref, seriesRef, detail, seriesCacheGeneration, authVersion, prepareSequence)
            ?: return null
        val episodes = seriesDetail.episodes
        if (episodes.isEmpty()) return null
        val currentIndex = episodes.indexOfFirst { it.id == ref.mediaId }
        if (currentIndex < 0) return null
        // 季号→季名映射，供选集抽屉的季分隔标题使用。season list 已在上方 series detail fetch 中带回，
        // 无额外请求。缺季号的季（Emby indexNumber 为空）不入表，对应集退化为无季名。
        val seasonNames = seriesDetail.seasons
            .mapNotNull { season -> season.seasonNumber?.let { it to season.title } }
            .toMap()
        return PlayerEpisodeContext(
            episodes = episodes.map { episode ->
                PlayerEpisode(
                    id = episode.id.value,
                    title = episode.title,
                    seasonNumber = episode.seasonNumber,
                    episodeNumber = episode.episodeNumber,
                    seasonName = episode.seasonNumber?.let { seasonNames[it] },
                    thumbnailUrl = episode.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
                        ?: episode.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url,
                    watched = episode.watchedState?.status == WatchStatus.Watched,
                    // 进度条仅在 InProgress 时提供，与媒体详情页集卡片同口径：Watched 由 watched 角标表达、
                    // 不画进度条；无观看记录则 progress 为 null，行内不画。避免已看整片同时显示 ~100% 进度条 + 角标。
                    progress = episode.watchedState
                        ?.takeIf { it.status == WatchStatus.InProgress }
                        ?.position
                        ?.watchedFraction(),
                )
            },
            currentIndex = currentIndex,
            // Series name (e.g. "剑来 第二季") for danmaku auto-match; distinct from the episode title.
            seriesTitle = seriesDetail.title,
            // Series 首播年份（Emby ProductionYear，seriesDetail 已在上方 fetch，无额外请求）供弹幕
            // 匹配「年份」打分维度使用（ADR-0033 §13）。null=未知，打分取中性分。
            seriesYear = seriesDetail.productionYear,
        )
    }

    private suspend fun resolveSeriesDetail(
        session: DatasourceAuthSession,
        episodeRef: MediaRef,
        seriesRef: MediaRef,
        episodeDetail: MediaDetail,
        seriesCacheGeneration: Any?,
        authVersion: Long,
        prepareSequence: Long,
    ): MediaDetail? {
        val cache = seriesDetailCache
        if (cache == null) {
            // No local series detail cache is configured; use the lightweight playback-only series
            // context query (which skips detail-screen-only fields like overview/cast/chapters).
            return when (val result = datasource.playbackSeriesContext(session, seriesRef)) {
                is DatasourceResult.Success -> result.value
                is DatasourceResult.Failure -> null
            }
        }
        val cached = cache.readFresh(seriesRef, session.user.id)
        if (cached != null && isReusableSeriesDetail(cached, seriesRef, episodeRef, episodeDetail)) {
            return cached
        }
        // Only a full series detail fetched via `datasource.details` may be written back to
        // `CachedMediaDetail` (which is shared with the series detail screen). Keep lightweight
        // `playbackSeriesContext` results out of `writeFullSeriesDetailIfSessionMatches`.
        val fullSeriesDetail = when (val result = datasource.details(session, seriesRef)) {
            is DatasourceResult.Success -> result.value
            is DatasourceResult.Failure -> return null
        }
        if (isLatestPrepareSequence(prepareSequence) && authSessionLifecycle.isCurrent(seriesRef.serverId, authVersion)) {
            cache.writeFullSeriesDetailIfSessionMatches(
                session = session,
                seriesRef = seriesRef,
                fullDetail = fullSeriesDetail,
                expectedGeneration = seriesCacheGeneration,
                canCommit = {
                    isLatestPrepareSequence(prepareSequence) &&
                        authSessionLifecycle.isCurrent(seriesRef.serverId, authVersion)
                },
            )
        }
        return fullSeriesDetail
    }

    private fun isReusableSeriesDetail(
        cached: MediaDetail,
        seriesRef: MediaRef,
        episodeRef: MediaRef,
        episodeDetail: MediaDetail,
    ): Boolean {
        if (cached.ref != seriesRef || cached.type != MediaType.Series) return false
        val cachedEpisode = cached.episodes.firstOrNull { it.id == episodeRef.mediaId } ?: return false
        return cachedEpisode.watchedState == episodeDetail.watchedState
    }

    override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        sessionManager.reportStarted(session, position)
    override suspend fun reportProgress(
        session: PlaybackSessionRef,
        position: Duration,
        reason: PlaybackProgressReason,
        isPaused: Boolean,
    ): DomainResult<Unit> = sessionManager.reportProgress(session, position, reason.toSessionReason(), isPaused)

    override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        sessionManager.reportCompleted(session, position)

    override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        sessionManager.reportStopped(session, position)

    override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> =
        sessionManager.close(session)

    private suspend fun readEffectiveResumePosition(
        serverId: ServerId,
        userId: UserId,
        mediaId: MediaId,
        remotePosition: PlaybackPosition?,
    ): PlaybackPosition? {
        val localCache = cache ?: return remotePosition
        val activeOps = withContext(storageContext) {
            localCache.pendingOperationQueries
                .selectActiveUserStateOperationsByMediaIds(
                    server_id = serverId.value,
                    user_id = userId.value,
                    entity_id = listOf(mediaId.value),
                )
                .executeAsList()
        }
        if (activeOps.isEmpty()) return remotePosition
        var latestWatchedId: Long? = null
        var latestProgress: me.paxton.yanamix.data.cache.SelectActiveUserStateOperationsByMediaIds? = null
        for (op in activeOps) {
            when (op.op_kind) {
                PendingOperationKind.SetWatched.name -> {
                    if (latestWatchedId == null || op.id > latestWatchedId) {
                        latestWatchedId = op.id
                    }
                }
                PendingOperationKind.SetProgress.name,
                PendingOperationKind.ReportStop.name,
                -> {
                    if (latestProgress == null || op.id > latestProgress.id) {
                        latestProgress = op
                    }
                }
            }
        }
        val progressId = latestProgress?.id
        if (latestWatchedId != null && (progressId == null || latestWatchedId > progressId)) {
            return null
        }
        if (latestProgress != null) {
            val (positionMs, durationMs) = when (latestProgress.op_kind) {
                PendingOperationKind.ReportStop.name -> {
                    val stop = decodePendingStopPayload(latestProgress.payload)
                    stop.positionMs to stop.durationMs
                }
                else -> {
                    val prog = decodePendingProgressPayload(latestProgress.payload)
                    prog.positionMs to prog.durationMs
                }
            }
            if (positionMs != null) {
                return PlaybackPosition(
                    position = positionMs.milliseconds,
                    duration = durationMs?.milliseconds ?: remotePosition?.duration,
                )
            }
        }
        return remotePosition
    }

    private suspend fun readSession(serverId: ServerId): DatasourceAuthSession? =
        readStoredSession(serverId, settingsStore, tokenStore)

    private fun nextPrepareSequence(): Long = latestPrepareSequence.updateAndGet { it + 1L }

    private fun isLatestPrepareSequence(sequence: Long): Boolean = latestPrepareSequence.value == sequence

    private suspend fun validateSessionForInstall(
        ref: MediaRef,
        expectedFingerprint: SessionFingerprint,
        expectedAuthVersion: Long,
        prepareSequence: Long,
    ): PlaybackError? {
        if (readSession(ref.serverId)?.fingerprint() != expectedFingerprint) {
            return PlaybackError.AuthenticationExpired(
                "Active Emby session changed before playback session installation for server: ${ref.serverId.value}",
            )
        }
        // Synchronous ownership check AFTER the last suspending readSession() call so an obsolete
        // token/session snapshot sampled before an account switch cannot slip into session install.
        if (!authSessionLifecycle.isCurrent(ref.serverId, expectedAuthVersion)) {
            return PlaybackError.AuthenticationExpired(
                "Active Emby session version changed before playback session installation for server: ${ref.serverId.value}",
            )
        }
        if (!isLatestPrepareSequence(prepareSequence)) {
            return PlaybackError.MissingSession(
                "Playback prepare request for ${ref.mediaId.value} was superseded by a newer request.",
            )
        }
        return null
    }

    private suspend fun readPlaybackPreference(): PlaybackPreference {
        val systemLanguage = systemLanguageProvider.currentLanguageTag()?.takeIf { it.isNotBlank() }
        val preferredAudioLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredAudioLanguageKey)
            ?.takeIf { it.isNotBlank() }
            ?: systemLanguage
        val preferredSubtitleLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredSubtitleLanguageKey)
            ?.takeIf { it.isNotBlank() }
            ?: systemLanguage
        return PlaybackPreference(
            preferredAudioLanguage = preferredAudioLanguage,
            preferredSubtitleLanguage = preferredSubtitleLanguage,
        )
    }

    // Cancellation is structured-concurrency control flow, not a storage failure (rethrown by
    // mapStorageErrors). PlayerRoute cancels an in-flight prepare() when its media LaunchedEffect
    // re-keys (player init, episode switch); swallowing it surfaced a false "Playback storage failure.".
    private suspend inline fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> =
        mapStorageErrors({ error ->
            // Surface the real cause in the message: the UI only shows DomainError.message, so an opaque
            // "Playback storage failure." with the cause hidden in a dropped field gives the user (and us)
            // nothing to act on. Keep the typed StorageFailure for callers that branch on it.
            DomainResult.Failure(
                PlaybackError.StorageFailure(
                    message = "Playback storage failure." + (error.message?.let { ": $it" } ?: ""),
                    cause = error.message,
                ),
            )
        }) { block() }

    private fun <T> unauthorized(serverId: ServerId): DomainResult<T> = DomainResult.Failure(
        PlaybackError.AuthenticationExpired("No active Emby session for server: ${serverId.value}"),
    )

    private fun DomainError.toResolverPlaybackError(): PlaybackError = when (this) {
        is PlaybackError -> this
        else -> PlaybackError.ResolverFailure(message)
    }

    private fun DatasourcePlayback.selectedMediaSourceId(media: PlayerMedia): String? {
        val selectedSourceId = media.sources.firstOrNull()?.id
        return sources.firstOrNull { it.id == selectedSourceId }?.mediaSourceId
            ?: sources.firstOrNull()?.mediaSourceId
    }

    private fun PlaybackProgressReason.toSessionReason(): PlaybackProgressReportReason = when (this) {
        PlaybackProgressReason.Periodic -> PlaybackProgressReportReason.Periodic
        PlaybackProgressReason.Checkpoint -> PlaybackProgressReportReason.Checkpoint
    }

    private companion object {
        const val playbackTracksCacheKind = "PlaybackTracks"
    }
}

// Overlay logo for the player top-left. Prefers the standard (dark) logo, falling back to the light
// variant so a media with only one variant still shows one. Null when neither exists.
private fun MediaDetail.logoUrl(): String? =
    images.firstOrNull { it.kind == MediaImageKind.Logo }?.url
        ?: images.firstOrNull { it.kind == MediaImageKind.LogoLight }?.url

// 选集行进度条比例 [0,1]。duration 未知（Emby 未回 runtime）时返回 null——无从计算比例，行内不画
// 进度条，而非伪造一个 0；已看整片由 watched 角标单独表达。
private fun PlaybackPosition.watchedFraction(): Float? {
    val total = duration ?: return null
    if (total <= Duration.ZERO) return null
    return (position / total).toFloat().coerceIn(0f, 1f)
}


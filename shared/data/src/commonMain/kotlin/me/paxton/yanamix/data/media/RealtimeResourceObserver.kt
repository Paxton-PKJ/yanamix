package me.paxton.yanamix.data.media

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext
import kotlin.time.Instant
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.logging.pageScopeContextElement
import me.paxton.yanamix.platform.api.logging.traceIdContextElement
import me.paxton.yanamix.platform.api.logging.withNewTrace

internal data class CacheReadIdentity(
    val cache: CacheIdentity,
    val session: SessionFingerprint,
    val generation: SqlCacheLifecycle.ReadGeneration,
)

internal data class RealtimeRefresh<T>(
    val result: DomainResult<T>,
    val committedAtEpochMs: Long? = null,
)

internal class RealtimeResourceObserver(
    private val sqlCacheLifecycle: SqlCacheLifecycle,
    private val commits: MediaCacheCommitPipeline,
    private val refreshLogger: MediaRefreshLogger,
    private val refreshScope: CoroutineScope,
    private val clock: () -> Long,
    private val cacheMaxAgeMs: Long,
    private val storageContext: CoroutineContext,
    private val logger: AppLogger?,
    private val readSession: suspend (ServerId) -> DatasourceAuthSession?,
) {
    private val cache = sqlCacheLifecycle.sqlCache

    internal fun isStale(lastLoadedAtEpochMs: Long, maxAgeMs: Long = cacheMaxAgeMs): Boolean =
        (clock() - lastLoadedAtEpochMs) >= maxAgeMs || maxAgeMs == 0L

    internal suspend fun <T> cachedLoad(
        operation: String,
        kind: CachedContentKind,
        serverId: ServerId,
        cachePolicy: CachePolicy,
        cacheKey: (CacheScope) -> String,
        readCached: suspend (CacheScope, String) -> CacheRead<T>,
        refresh: suspend (CacheRefreshContext) -> DomainResult<T>,
        maxAgeMs: Long = cacheMaxAgeMs,
    ): DomainResult<T> = withNewTrace {
        val session = readSession(serverId) ?: return@withNewTrace unauthorized(serverId)
        val snapshot = SessionSnapshot(
            session = session,
            scope = CacheScope(serverId, session.user.id),
            fingerprint = session.fingerprint(),
        )
        val key = cacheKey(snapshot.scope)
        suspend fun coordinatedRefresh(intent: CacheRefreshIntent): DomainResult<T> {
            val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(snapshot.scope)
            val identity = CacheIdentity(
                serverId = serverId.value,
                userId = snapshot.scope.userId.value,
                kind = kind.name,
                cacheKey = key,
                sessionScope = SessionCoordinationKey.of(snapshot.fingerprint),
                writeEpoch = WriteEpochCoordinationKey.of(writeEpoch),
            )
            return commits.measuredExecute(CacheParticipationSite.Load, identity, intent) { commitIfCurrent, participation ->
                refresh(
                    CacheRefreshContext(
                        snapshot = snapshot,
                        cacheKey = key,
                        commitIfCurrent = commitIfCurrent,
                        writeEpoch = writeEpoch,
                        kind = kind,
                        intent = intent,
                        participationTiming = participation,
                    ),
                )
            }
        }
        if (cachePolicy == CachePolicy.ForceRefresh) {
            refreshLogger.logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS, forceRefresh = true)
            return@withNewTrace coordinatedRefresh(CacheRefreshIntent.ForceRefresh)
        }
        when (val read = readCached(snapshot.scope, key)) {
            is CacheRead.Hit -> {
                val stale = cachePolicy != CachePolicy.CacheOnly &&
                    isStale(read.lastLoadedAtEpochMs, maxAgeMs)
                if (stale) {
                    launchBackgroundRefresh(operation) {
                        coordinatedRefresh(CacheRefreshIntent.StaleRevalidate)
                    }
                }
                refreshLogger.logCacheResult(
                    operation = operation,
                    serverId = serverId,
                    cacheResult = if (stale) LogContext.CACHE_RESULT_HIT_STALE else LogContext.CACHE_RESULT_HIT_FRESH,
                )
                DomainResult.Success(read.value)
            }
            is CacheRead.Corrupt -> {
                if (cachePolicy == CachePolicy.CacheOnly) {
                    DomainResult.Failure(DomainError.NotFound("Not found"))
                } else {
                    refreshLogger.logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS, corruptReason = read.reason)
                    coordinatedRefresh(CacheRefreshIntent.DefaultMiss)
                }
            }
            CacheRead.Miss -> {
                if (cachePolicy == CachePolicy.CacheOnly) {
                    DomainResult.Failure(DomainError.NotFound("Not found"))
                } else {
                    refreshLogger.logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS)
                    coordinatedRefresh(CacheRefreshIntent.DefaultMiss)
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun <T> observeRealtimeResource(
        serverId: ServerId,
        observeCached: (CacheScope) -> Flow<CacheRead<T>>,
        readCached: (CacheScope) -> CacheRead<T>,
        refresh: suspend (DatasourceAuthSession, CacheScope) -> RealtimeRefresh<T>,
        applyEffectiveUserStates: (CacheScope, T, Long) -> T = { _, value, _ -> value },
        observeEffectiveUserStates: (CacheScope, T, Long) -> Flow<T> = { _, value, _ -> flowOf(value) },
    ): Flow<Resource<T>> {
        var boundUserId: UserId? = null
        val resources = channelFlow {
            withNewTrace {
                val session = try {
                    readSession(serverId)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    logger?.log(
                        LogLevel.Warning,
                        tag = cacheLogTag,
                        message = "读取当前会话失败：${error::class.simpleName}",
                        context = LogContext(domain = LogDomain.Library),
                    )
                    send(
                        Resource(
                            value = null,
                            origin = Resource.Origin.None,
                            lastLoadedAt = null,
                            isRevalidating = false,
                            lastFailure = sessionVerificationStorageFailure(),
                        ),
                    )
                    return@withNewTrace
                }
                if (session == null) {
                    send(
                        Resource(
                            value = null,
                            origin = Resource.Origin.None,
                            lastLoadedAt = null,
                            isRevalidating = false,
                            lastFailure = DomainError.Unauthorized(
                                "No active Emby session for server: ${serverId.value}",
                            ),
                        ),
                    )
                    return@withNewTrace
                }
                val scope = CacheScope(serverId, session.user.id)
                boundUserId = scope.userId
                var accountInvalidated = false
                var lastSent: Resource<T>? = null

                suspend fun checkAccountOwnership(): AccountOwnership = try {
                    val active = readSession(serverId)
                    if (active != null && active.user.id == scope.userId) {
                        AccountOwnership.SameAccount
                    } else {
                        AccountOwnership.AccountChangedOrMissing
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    AccountOwnership.StorageError(error)
                }

                // ADR-0069 §4.2: pause live realtime observers during cache clear, discard pre-clear
                // state, re-subscribe to SQLite, and refresh under the new read generation.
                sqlCacheLifecycle.observeReadGeneration(scope).flatMapLatest { readGeneration ->
                    if (readGeneration.isClearing || accountInvalidated) return@flatMapLatest emptyFlow()
                    channelFlow {
                        val snapshots = observeCached(scope)
                            .shareIn(this, SharingStarted.Eagerly, replay = 1)
                        val initialRead = snapshots.first()
                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                            return@channelFlow
                        }
                        var state = RealtimeState(
                            snapshot = initialRead,
                            retainedHit = initialRead as? CacheRead.Hit<T>,
                            revalidation = RealtimeRevalidation.Running,
                        )
                        val stateLock = Mutex()
                        var confirmedCommitEpochMs: Long? = null
                        var unpersistedFallback: UnpersistedFallback<T>? = null
                        var unpersistedUserStateJob: Job? = null
                        var lastEmittedInGeneration: Resource<T>? = null

                        fun clearUnpersistedFallbackLocked() {
                            unpersistedFallback = null
                            unpersistedUserStateJob?.cancel()
                            unpersistedUserStateJob = null
                        }

                        suspend fun emitStateLocked(nextState: RealtimeState<T>) {
                            if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return
                            state = nextState
                            val resource = nextState.toResource()
                            if (resource != lastEmittedInGeneration) {
                                lastEmittedInGeneration = resource
                                send(resource)
                            }
                        }

                        suspend fun invalidateAccountLocked(
                            error: DomainError = DomainError.Unauthorized(
                                "Active Emby session for server ${serverId.value} is no longer bound to this account.",
                            ),
                        ) {
                            accountInvalidated = true
                            confirmedCommitEpochMs = null
                            clearUnpersistedFallbackLocked()
                            emitStateLocked(
                                RealtimeState(
                                    snapshot = CacheRead.Miss,
                                    retainedHit = null,
                                    revalidation = RealtimeRevalidation.Failed(error),
                                ),
                            )
                        }

                        suspend fun emitSessionVerificationStorageFailureLocked(error: Throwable) {
                            logger?.log(
                                LogLevel.Warning,
                                tag = cacheLogTag,
                                message = "校验当前会话归属失败：${error::class.simpleName}",
                                context = LogContext(domain = LogDomain.Library),
                            )
                            confirmedCommitEpochMs = null
                            clearUnpersistedFallbackLocked()
                            emitStateLocked(
                                RealtimeState(
                                    snapshot = CacheRead.Miss,
                                    retainedHit = null,
                                    revalidation = RealtimeRevalidation.Failed(sessionVerificationStorageFailure()),
                                ),
                            )
                        }

                        var shouldLaunchRefresh = false
                        stateLock.withLock {
                            if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                return@channelFlow
                            }
                            when (val ownership = checkAccountOwnership()) {
                                AccountOwnership.SameAccount -> {
                                    emitStateLocked(state)
                                    shouldLaunchRefresh = true
                                }
                                AccountOwnership.AccountChangedOrMissing -> {
                                    invalidateAccountLocked()
                                    return@channelFlow
                                }
                                is AccountOwnership.StorageError -> {
                                    emitSessionVerificationStorageFailureLocked(ownership.error)
                                }
                            }
                        }

                        launch(start = CoroutineStart.UNDISPATCHED) {
                            snapshots.collect { read ->
                                stateLock.withLock {
                                    if (accountInvalidated) return@withLock
                                    if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                    when (val ownership = checkAccountOwnership()) {
                                        AccountOwnership.SameAccount -> Unit
                                        AccountOwnership.AccountChangedOrMissing -> {
                                            invalidateAccountLocked()
                                            return@withLock
                                        }
                                        is AccountOwnership.StorageError -> {
                                            emitSessionVerificationStorageFailureLocked(ownership.error)
                                            return@withLock
                                        }
                                    }
                                    val current = state
                                    val activeUnpersisted = unpersistedFallback
                                    val confirmed = confirmedCommitEpochMs
                                    val effectiveRead = when {
                                        activeUnpersisted != null -> when (read) {
                                            is CacheRead.Hit -> if (
                                                activeUnpersisted.baselinePersistedEpochMs != null &&
                                                read.lastLoadedAtEpochMs <= activeUnpersisted.baselinePersistedEpochMs
                                            ) {
                                                val reoverlaid = try {
                                                    applyEffectiveUserStates(
                                                        scope,
                                                        activeUnpersisted.serverValue,
                                                        activeUnpersisted.minConfirmedCachedAtEpochMs,
                                                    )
                                                } catch (error: CancellationException) {
                                                    throw error
                                                } catch (error: Throwable) {
                                                    if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                                        return@withLock
                                                    }
                                                    logger?.log(
                                                        LogLevel.Warning,
                                                        tag = cacheLogTag,
                                                        message = "详情缓存写失败后的后续用户态叠加读取失败：${error.message ?: error::class.simpleName}",
                                                        context = LogContext(domain = LogDomain.Library),
                                                    )
                                                    emitStateLocked(
                                                        current.copy(
                                                            revalidation = RealtimeRevalidation.Failed(
                                                                DomainError.StorageFailure(
                                                                    "Failed to read effective user states after detail cache write failure.",
                                                                    error.message,
                                                                ),
                                                            ),
                                                        ),
                                                    )
                                                    return@withLock
                                                }
                                                CacheRead.Hit(reoverlaid, activeUnpersisted.loadedAtEpochMs)
                                            } else {
                                                clearUnpersistedFallbackLocked()
                                                read
                                            }
                                            CacheRead.Miss, is CacheRead.Corrupt -> {
                                                clearUnpersistedFallbackLocked()
                                                read
                                            }
                                        }
                                        confirmed != null && (
                                            read !is CacheRead.Hit ||
                                                read.lastLoadedAtEpochMs < confirmed ||
                                                (read.lastLoadedAtEpochMs == confirmed && read != current.snapshot)
                                            ) -> {
                                            val verified = try {
                                                readCached(scope)
                                            } catch (error: CancellationException) {
                                                throw error
                                            } catch (error: Throwable) {
                                                if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                                    return@withLock
                                                }
                                                logger?.log(
                                                    LogLevel.Warning,
                                                    tag = cacheLogTag,
                                                    message = "详情快照复核读取失败：${error.message ?: error::class.simpleName}",
                                                    context = LogContext(domain = LogDomain.Library),
                                                )
                                                emitStateLocked(
                                                    current.copy(
                                                        revalidation = RealtimeRevalidation.Failed(
                                                            DomainError.StorageFailure(
                                                                "Detail cache verification failed after refresh.",
                                                                error.message,
                                                            ),
                                                        ),
                                                    ),
                                                )
                                                return@withLock
                                            }
                                            if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                                return@withLock
                                            }
                                            if (verified is CacheRead.Hit && verified.lastLoadedAtEpochMs >= confirmed) {
                                                if (verified.lastLoadedAtEpochMs > confirmed) {
                                                    confirmedCommitEpochMs = verified.lastLoadedAtEpochMs
                                                }
                                                verified
                                            } else {
                                                confirmedCommitEpochMs = null
                                                verified
                                            }
                                        }
                                        else -> {
                                            if (confirmed != null && read is CacheRead.Hit && read.lastLoadedAtEpochMs > confirmed) {
                                                confirmedCommitEpochMs = read.lastLoadedAtEpochMs
                                            }
                                            read
                                        }
                                    }
                                    if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                    val nextRetainedHit = when (effectiveRead) {
                                        is CacheRead.Hit -> effectiveRead
                                        CacheRead.Miss, is CacheRead.Corrupt -> current.retainedHit
                                    }
                                    val nextRevalidation = when {
                                        current.revalidation is RealtimeRevalidation.Running -> current.revalidation
                                        effectiveRead is CacheRead.Miss -> RealtimeRevalidation.Failed(
                                            DomainError.NotFound("Cached detail snapshot was cleared or is no longer available."),
                                        )
                                        effectiveRead is CacheRead.Corrupt -> RealtimeRevalidation.Failed(
                                            DomainError.Validation(effectiveRead.reason),
                                        )
                                        current.revalidation is RealtimeRevalidation.Failed &&
                                            effectiveRead is CacheRead.Hit &&
                                            effectiveRead != current.snapshot -> RealtimeRevalidation.Idle
                                        else -> current.revalidation
                                    }
                                    emitStateLocked(
                                        RealtimeState(
                                            snapshot = effectiveRead,
                                            retainedHit = nextRetainedHit,
                                            revalidation = nextRevalidation,
                                        ),
                                    )
                                }
                            }
                        }

                        if (!shouldLaunchRefresh) return@channelFlow

                        val refreshed = refresh(session, scope)
                        when (val result = refreshed.result) {
                            is DomainResult.Success -> {
                                val committedAtEpochMs = refreshed.committedAtEpochMs
                                if (committedAtEpochMs != null) {
                                    stateLock.withLock {
                                        if (accountInvalidated) return@withLock
                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                        when (val ownership = checkAccountOwnership()) {
                                            AccountOwnership.SameAccount -> Unit
                                            AccountOwnership.AccountChangedOrMissing -> {
                                                invalidateAccountLocked()
                                                return@withLock
                                            }
                                            is AccountOwnership.StorageError -> {
                                                emitSessionVerificationStorageFailureLocked(ownership.error)
                                                return@withLock
                                            }
                                        }
                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                        val readBack = try {
                                            readCached(scope)
                                        } catch (error: CancellationException) {
                                            throw error
                                        } catch (error: Throwable) {
                                            if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                                return@withLock
                                            }
                                            logger?.log(
                                                LogLevel.Warning,
                                                tag = cacheLogTag,
                                                message = "详情刷新提交后回读失败：${error.message ?: error::class.simpleName}",
                                                context = LogContext(domain = LogDomain.Library),
                                            )
                                            emitStateLocked(
                                                state.copy(
                                                    revalidation = RealtimeRevalidation.Failed(
                                                        DomainError.StorageFailure(
                                                            "Detail cache read-back failed after refresh.",
                                                            error.message,
                                                        ),
                                                    ),
                                                ),
                                            )
                                            return@withLock
                                        }
                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                        when (readBack) {
                                            is CacheRead.Hit -> if (readBack.lastLoadedAtEpochMs >= committedAtEpochMs) {
                                                val currentHit = state.snapshot as? CacheRead.Hit<T>
                                                val authoritativeHit = if (
                                                    currentHit != null &&
                                                    currentHit.lastLoadedAtEpochMs > readBack.lastLoadedAtEpochMs
                                                ) {
                                                    currentHit
                                                } else {
                                                    readBack
                                                }
                                                confirmedCommitEpochMs = authoritativeHit.lastLoadedAtEpochMs
                                                emitStateLocked(
                                                    RealtimeState(
                                                        snapshot = authoritativeHit,
                                                        retainedHit = authoritativeHit,
                                                        revalidation = RealtimeRevalidation.Succeeded(
                                                            value = authoritativeHit.value,
                                                            loadedAt = Instant.fromEpochMilliseconds(authoritativeHit.lastLoadedAtEpochMs),
                                                        ),
                                                    ),
                                                )
                                                emitStateLocked(
                                                    state.copy(revalidation = RealtimeRevalidation.Idle),
                                                )
                                            } else {
                                                emitStateLocked(
                                                    state.copy(
                                                        revalidation = RealtimeRevalidation.Failed(
                                                            DomainError.NotFound(
                                                                "Cache refresh completed but the committed snapshot was not found.",
                                                            ),
                                                        ),
                                                    ),
                                                )
                                            }
                                            CacheRead.Miss -> emitStateLocked(
                                                state.copy(
                                                    snapshot = CacheRead.Miss,
                                                    revalidation = RealtimeRevalidation.Failed(
                                                        DomainError.NotFound(
                                                            "Cache refresh completed but the cached snapshot was not found.",
                                                        ),
                                                    ),
                                                ),
                                            )
                                            is CacheRead.Corrupt -> emitStateLocked(
                                                state.copy(
                                                    snapshot = readBack,
                                                    revalidation = RealtimeRevalidation.Failed(
                                                        DomainError.Validation(readBack.reason),
                                                    ),
                                                ),
                                            )
                                        }
                                    }
                                } else {
                                    stateLock.withLock {
                                        if (accountInvalidated) return@withLock
                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                        when (val ownership = checkAccountOwnership()) {
                                            AccountOwnership.SameAccount -> Unit
                                            AccountOwnership.AccountChangedOrMissing -> {
                                                invalidateAccountLocked()
                                                return@withLock
                                            }
                                            is AccountOwnership.StorageError -> {
                                                emitSessionVerificationStorageFailureLocked(ownership.error)
                                                return@withLock
                                            }
                                        }
                                        val baselinePersistedEpochMs = (state.snapshot as? CacheRead.Hit<T>)?.lastLoadedAtEpochMs
                                        val loadedAtEpochMs = clock()
                                        val minConfirmedCachedAtEpochMs = maxOf(
                                            loadedAtEpochMs,
                                            baselinePersistedEpochMs ?: Long.MIN_VALUE,
                                        )
                                        val overlaid = try {
                                            applyEffectiveUserStates(scope, result.value, minConfirmedCachedAtEpochMs)
                                        } catch (error: CancellationException) {
                                            throw error
                                        } catch (error: Throwable) {
                                            if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                                return@withLock
                                            }
                                            logger?.log(
                                                LogLevel.Warning,
                                                tag = cacheLogTag,
                                                message = "详情缓存写失败后的有效用户态叠加读取失败：${error.message ?: error::class.simpleName}",
                                                context = LogContext(domain = LogDomain.Library),
                                            )
                                            emitStateLocked(
                                                state.copy(
                                                    revalidation = RealtimeRevalidation.Failed(
                                                        DomainError.StorageFailure(
                                                            "Failed to read effective user states after detail cache write failure.",
                                                            error.message,
                                                        ),
                                                    ),
                                                ),
                                            )
                                            return@withLock
                                        }
                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                        val fallback = UnpersistedFallback(
                                            serverValue = result.value,
                                            loadedAtEpochMs = loadedAtEpochMs,
                                            baselinePersistedEpochMs = baselinePersistedEpochMs,
                                            minConfirmedCachedAtEpochMs = minConfirmedCachedAtEpochMs,
                                        )
                                        clearUnpersistedFallbackLocked()
                                        unpersistedFallback = fallback
                                        val syntheticHit = CacheRead.Hit(overlaid, loadedAtEpochMs)
                                        emitStateLocked(
                                            RealtimeState(
                                                snapshot = syntheticHit,
                                                retainedHit = syntheticHit,
                                                revalidation = RealtimeRevalidation.Succeeded(
                                                    value = overlaid,
                                                    loadedAt = Instant.fromEpochMilliseconds(loadedAtEpochMs),
                                                ),
                                            ),
                                        )
                                        emitStateLocked(
                                            state.copy(revalidation = RealtimeRevalidation.Idle),
                                        )
                                        unpersistedUserStateJob = launch(start = CoroutineStart.UNDISPATCHED) {
                                            try {
                                                observeEffectiveUserStates(
                                                    scope,
                                                    fallback.serverValue,
                                                    fallback.minConfirmedCachedAtEpochMs,
                                                ).collect { overlaidValue ->
                                                    stateLock.withLock {
                                                        if (accountInvalidated || unpersistedFallback !== fallback) return@withLock
                                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                                        when (val ownership = checkAccountOwnership()) {
                                                            AccountOwnership.SameAccount -> {
                                                                val updatedHit = CacheRead.Hit(overlaidValue, fallback.loadedAtEpochMs)
                                                                val nextRevalidation = if (
                                                                    state.revalidation is RealtimeRevalidation.Failed &&
                                                                    updatedHit != state.snapshot
                                                                ) {
                                                                    RealtimeRevalidation.Idle
                                                                } else {
                                                                    state.revalidation
                                                                }
                                                                emitStateLocked(
                                                                    RealtimeState(
                                                                        snapshot = updatedHit,
                                                                        retainedHit = updatedHit,
                                                                        revalidation = nextRevalidation,
                                                                    ),
                                                                )
                                                            }
                                                            AccountOwnership.AccountChangedOrMissing -> {
                                                                invalidateAccountLocked()
                                                            }
                                                            is AccountOwnership.StorageError -> {
                                                                emitSessionVerificationStorageFailureLocked(ownership.error)
                                                            }
                                                        }
                                                    }
                                                }
                                            } catch (error: CancellationException) {
                                                throw error
                                            } catch (error: Throwable) {
                                                stateLock.withLock {
                                                    if (accountInvalidated || unpersistedFallback !== fallback) return@withLock
                                                    if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                                    logger?.log(
                                                        LogLevel.Warning,
                                                        tag = cacheLogTag,
                                                        message = "未落库详情的有效用户态订阅读取失败：${error::class.simpleName}",
                                                        context = LogContext(domain = LogDomain.Library),
                                                    )
                                                    when (val ownership = checkAccountOwnership()) {
                                                        AccountOwnership.SameAccount -> emitStateLocked(
                                                            state.copy(
                                                                revalidation = RealtimeRevalidation.Failed(
                                                                    DomainError.StorageFailure(
                                                                        "Failed to observe effective user states after detail cache write failure.",
                                                                        error.message,
                                                                    ),
                                                                ),
                                                            ),
                                                        )
                                                        AccountOwnership.AccountChangedOrMissing -> invalidateAccountLocked()
                                                        is AccountOwnership.StorageError -> {
                                                            emitSessionVerificationStorageFailureLocked(ownership.error)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            is DomainResult.Failure -> {
                                stateLock.withLock {
                                    if (accountInvalidated) return@withLock
                                    if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                    when (val ownership = checkAccountOwnership()) {
                                        AccountOwnership.SameAccount -> emitStateLocked(
                                            state.copy(
                                                revalidation = RealtimeRevalidation.Failed(result.error),
                                            ),
                                        )
                                        AccountOwnership.AccountChangedOrMissing -> {
                                            invalidateAccountLocked(error = result.error)
                                        }
                                        is AccountOwnership.StorageError -> {
                                            emitSessionVerificationStorageFailureLocked(ownership.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }.collect { resource ->
                    if (resource != lastSent) {
                        lastSent = resource
                        send(resource)
                    }
                }
            }
        }
        return resources.retainResourceOnFailure(
            canRetain = {
                val expectedUserId = boundUserId ?: return@retainResourceOnFailure false
                readSession(serverId)?.user?.id == expectedUserId
            },
        ).flowOn(storageContext)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun <T> observeCachedResource(
        operation: String,
        sharedReads: SharedCacheReadSource<CacheReadIdentity, T>,
        kind: CachedContentKind,
        serverId: ServerId,
        cachePolicy: CachePolicy,
        cacheKey: (CacheScope) -> String,
        observeCached: suspend (CacheScope, String) -> Flow<CacheRead<T>>,
        readCached: suspend (CacheScope, String) -> CacheRead<T>,
        refresh: suspend (CacheRefreshContext) -> DomainResult<T>,
        maxAgeMs: Long = cacheMaxAgeMs,
        /**
         * ADR-0069 §4.7：本条读路径的 [observeCached] 是否依赖成员投影就绪状态。
         */
        resubscribeOnMembershipReady: Boolean = false,
    ): Flow<Resource<T>> {
        val resources = channelFlow {
            withNewTrace {
                val session = readSession(serverId)
                if (session == null) {
                    send(
                        Resource(
                            value = null,
                            origin = Resource.Origin.None,
                            lastLoadedAt = null,
                            isRevalidating = false,
                            lastFailure = DomainError.Unauthorized(
                                "No active Emby session for server: ${serverId.value}",
                            ),
                        ),
                    )
                    return@withNewTrace
                }
                val snapshot = SessionSnapshot(
                    session = session,
                    scope = CacheScope(serverId, session.user.id),
                    fingerprint = session.fingerprint(),
                )
                val key = cacheKey(snapshot.scope)
                // ADR-0069 §4.2: a live page must reselect its SQL source after its scope is cleared.
                sqlCacheLifecycle.observeReadGeneration(snapshot.scope).flatMapLatest { generation ->
                    if (generation.isClearing) return@flatMapLatest emptyFlow()
                    val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(snapshot.scope)
                    val identity = CacheIdentity(
                        serverId = serverId.value,
                        userId = snapshot.scope.userId.value,
                        kind = kind.name,
                        cacheKey = key,
                        sessionScope = SessionCoordinationKey.of(snapshot.fingerprint),
                        writeEpoch = WriteEpochCoordinationKey.of(writeEpoch),
                    )
                    channelFlow {
                        val sources = sharedReads.observe(CacheReadIdentity(identity, snapshot.fingerprint, generation)) {
                            if (resubscribeOnMembershipReady) {
                                sqlCacheLifecycle.observeMembershipReady(snapshot.scope)
                                    .flatMapLatest { observeCached(snapshot.scope, key) }
                            } else {
                                observeCached(snapshot.scope, key)
                            }
                        }
                        val snapshots = sources.shareIn(this, SharingStarted.Eagerly, replay = 1)
                        val initialRead = snapshots.first()
                        val intent = when {
                            cachePolicy == CachePolicy.CacheOnly -> null
                            cachePolicy == CachePolicy.ForceRefresh -> CacheRefreshIntent.ForceRefresh
                            initialRead is CacheRead.Hit && !isStale(initialRead.lastLoadedAtEpochMs, maxAgeMs) -> null
                            initialRead is CacheRead.Hit -> CacheRefreshIntent.StaleRevalidate
                            else -> CacheRefreshIntent.DefaultMiss
                        }
                        when {
                            cachePolicy == CachePolicy.ForceRefresh ->
                                refreshLogger.logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS, forceRefresh = true)
                            initialRead is CacheRead.Hit -> refreshLogger.logCacheResult(
                                operation = operation,
                                serverId = serverId,
                                cacheResult = if (intent == CacheRefreshIntent.StaleRevalidate) {
                                    LogContext.CACHE_RESULT_HIT_STALE
                                } else {
                                    LogContext.CACHE_RESULT_HIT_FRESH
                                },
                            )
                            cachePolicy != CachePolicy.CacheOnly && initialRead is CacheRead.Corrupt ->
                                refreshLogger.logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS, corruptReason = initialRead.reason)
                            cachePolicy != CachePolicy.CacheOnly ->
                                refreshLogger.logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS)
                        }
                        val observation = CacheObservation(
                            initial = initialRead,
                            refreshing = intent != null,
                            cacheOnly = cachePolicy == CachePolicy.CacheOnly,
                            readBack = { readCached(snapshot.scope, key) },
                        )
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            snapshots.collect { read ->
                                if (sqlCacheLifecycle.isCurrentReadGeneration(snapshot.scope, generation)) {
                                    observation.onRead(read)
                                }
                            }
                        }
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            observation.resources {
                                sqlCacheLifecycle.isCurrentReadGeneration(snapshot.scope, generation)
                            }.collect { send(it) }
                        }

                        val refreshTraceContext = traceIdContextElement(currentTraceId())
                        if (intent != null) launch(refreshTraceContext, start = CoroutineStart.ATOMIC) {
                            val result = try {
                                commits.measuredExecute(CacheParticipationSite.ResourceObserve, identity, intent) { commitIfCurrent, participation ->
                                    refresh(
                                        CacheRefreshContext(
                                            snapshot = snapshot,
                                            cacheKey = key,
                                            commitIfCurrent = commitIfCurrent,
                                            writeEpoch = writeEpoch,
                                            kind = kind,
                                            intent = intent,
                                            participationTiming = participation,
                                        ),
                                    )
                                }
                            } catch (error: CancellationException) {
                                if (intent == CacheRefreshIntent.StaleRevalidate) {
                                    refreshLogger.logBackgroundRefreshCancelled(operation)
                                }
                                throw error
                            } catch (error: Throwable) {
                                if (intent == CacheRefreshIntent.StaleRevalidate) {
                                    refreshLogger.logBackgroundRefreshCrashed(operation, error)
                                }
                                throw error
                            }
                            if (intent == CacheRefreshIntent.StaleRevalidate) {
                                refreshLogger.logBackgroundRefreshResult(operation, result)
                            }
                            when (result) {
                                is DomainResult.Success -> observation.onSuccess { read ->
                                    refreshLogger.logPostRefreshReadNotHit(operation, read)
                                    when (read) {
                                        is CacheRead.Hit -> null
                                        CacheRead.Miss -> DomainError.NotFound("Cache refresh completed but the cached snapshot was not found.")
                                        is CacheRead.Corrupt -> DomainError.Validation("Cache refresh completed but the cached snapshot could not be read back.")
                                    }
                                }
                                is DomainResult.Failure -> observation.onFailure(result.error)
                            }
                        }
                    }
                }.collect { send(it) }
            }
        }
        return resources.retainResourceOnFailure().flowOn(storageContext)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun observeGenresResource(
        query: GenreQuery,
        readCachedRows: (List<CachedGenreSnapshotRow>) -> CacheRead<List<Genre>>,
        readCached: suspend (CacheScope, String) -> CacheRead<List<Genre>>,
        refresh: suspend (CacheRefreshContext) -> DomainResult<List<Genre>>,
    ): Flow<Resource<List<Genre>>> = channelFlow {
        withNewTrace {
            val session = readSession(query.serverId)
            if (session == null) {
                send(
                    Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = DomainError.Unauthorized(
                            "No active Emby session for server: ${query.serverId.value}",
                        ),
                    ),
                )
                return@withNewTrace
            }
            val snapshot = SessionSnapshot(
                session = session,
                scope = CacheScope(query.serverId, session.user.id),
                fingerprint = session.fingerprint(),
            )
            val cacheKey = query.genresCacheKey(snapshot.scope)
            sqlCacheLifecycle.observeReadGeneration(snapshot.scope).flatMapLatest { generation ->
                if (generation.isClearing) return@flatMapLatest emptyFlow()
                val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(snapshot.scope)
                val identity = CacheIdentity(
                    serverId = query.serverId.value,
                    userId = snapshot.scope.userId.value,
                    kind = CachedContentKind.Genres.name,
                    cacheKey = cacheKey,
                    sessionScope = SessionCoordinationKey.of(snapshot.fingerprint),
                    writeEpoch = WriteEpochCoordinationKey.of(writeEpoch),
                )
                channelFlow {
                    val snapshots = cache.cachedGenreQueries.selectSnapshotByLibrary(
                        libraryId = query.libraryId.value,
                        cacheKey = cacheKey,
                        serverId = snapshot.scope.serverId.value,
                        userId = snapshot.scope.userId.value,
                        mapper = ::CachedGenreSnapshotRow,
                    ).asFlow()
                        .mapToList(storageContext)
                        .map(readCachedRows)
                        .shareIn(this, SharingStarted.Eagerly, replay = 1)
                    val initialRead = snapshots.first()
                    val intent = when {
                        query.cachePolicy == CachePolicy.CacheOnly -> null
                        query.cachePolicy == CachePolicy.ForceRefresh -> CacheRefreshIntent.ForceRefresh
                        initialRead is CacheRead.Hit && !isStale(
                            initialRead.lastLoadedAtEpochMs,
                            cacheMaxAgeMs,
                        ) -> null
                        initialRead is CacheRead.Hit -> CacheRefreshIntent.StaleRevalidate
                        else -> CacheRefreshIntent.DefaultMiss
                    }
                    when {
                        query.cachePolicy == CachePolicy.ForceRefresh ->
                            refreshLogger.logCacheResult("获取题材列表", query.serverId, LogContext.CACHE_RESULT_MISS, forceRefresh = true)
                        initialRead is CacheRead.Hit -> refreshLogger.logCacheResult(
                            operation = "获取题材列表",
                            serverId = query.serverId,
                            cacheResult = if (intent == CacheRefreshIntent.StaleRevalidate) {
                                LogContext.CACHE_RESULT_HIT_STALE
                            } else {
                                LogContext.CACHE_RESULT_HIT_FRESH
                            },
                        )
                        query.cachePolicy != CachePolicy.CacheOnly && initialRead is CacheRead.Corrupt ->
                            refreshLogger.logCacheResult(
                                "获取题材列表",
                                query.serverId,
                                LogContext.CACHE_RESULT_MISS,
                                corruptReason = initialRead.reason,
                            )
                        query.cachePolicy != CachePolicy.CacheOnly ->
                            refreshLogger.logCacheResult("获取题材列表", query.serverId, LogContext.CACHE_RESULT_MISS)
                    }
                    val observation = CacheObservation(
                        initial = initialRead,
                        refreshing = intent != null,
                        cacheOnly = query.cachePolicy == CachePolicy.CacheOnly,
                        readBack = { readCached(snapshot.scope, cacheKey) },
                    )
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        snapshots.collect { read ->
                            if (sqlCacheLifecycle.isCurrentReadGeneration(snapshot.scope, generation)) {
                                observation.onRead(read)
                            }
                        }
                    }
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        observation.resources {
                            sqlCacheLifecycle.isCurrentReadGeneration(snapshot.scope, generation)
                        }.collect { send(it) }
                    }

                    val refreshTraceContext = traceIdContextElement(currentTraceId())
                    if (intent != null) launch(refreshTraceContext, start = CoroutineStart.ATOMIC) {
                        val result = try {
                            commits.measuredExecute(CacheParticipationSite.GenresObserve, identity, intent) { commitIfCurrent, participation ->
                                refresh(
                                    CacheRefreshContext(
                                        snapshot = snapshot,
                                        cacheKey = cacheKey,
                                        commitIfCurrent = commitIfCurrent,
                                        writeEpoch = writeEpoch,
                                        kind = CachedContentKind.Genres,
                                        intent = intent,
                                        participationTiming = participation,
                                    ),
                                )
                            }
                        } catch (error: CancellationException) {
                            if (intent == CacheRefreshIntent.StaleRevalidate) {
                                refreshLogger.logBackgroundRefreshCancelled("获取题材列表")
                            }
                            throw error
                        } catch (error: Throwable) {
                            if (intent == CacheRefreshIntent.StaleRevalidate) {
                                refreshLogger.logBackgroundRefreshCrashed("获取题材列表", error)
                            }
                            throw error
                        }
                        if (intent == CacheRefreshIntent.StaleRevalidate) {
                            refreshLogger.logBackgroundRefreshResult("获取题材列表", result)
                        }
                        when (result) {
                            is DomainResult.Success -> observation.onSuccess { read ->
                                refreshLogger.logPostRefreshReadNotHit("获取题材列表", read)
                                when (read) {
                                    is CacheRead.Hit -> null
                                    CacheRead.Miss -> DomainError.NotFound("Cache refresh completed but the genre snapshot was not found.")
                                    is CacheRead.Corrupt -> DomainError.Validation("Cache refresh completed but the genre snapshot could not be read back.")
                                }
                            }
                            is DomainResult.Failure -> observation.onFailure(result.error)
                        }
                    }
                }
            }.collect { send(it) }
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

    internal fun launchBackgroundRefresh(
        operation: String,
        refresh: suspend () -> DomainResult<*>,
    ) {
        val traceContext = traceIdContextElement(currentTraceId())
        val pageContext = pageScopeContextElement(currentPageScope())
        refreshScope.launch(traceContext + pageContext, start = CoroutineStart.ATOMIC) {
            try {
                val result = refresh()
                refreshLogger.logBackgroundRefreshResult(operation, result)
            } catch (error: CancellationException) {
                refreshLogger.logBackgroundRefreshCancelled(operation)
                throw error
            } catch (error: Throwable) {
                refreshLogger.logBackgroundRefreshCrashed(operation, error)
                throw error
            }
        }
    }

    private fun <T> RealtimeState<T>.toResource(): Resource<T> = when (val state = revalidation) {
        is RealtimeRevalidation.Succeeded -> Resource(
            value = state.value,
            origin = Resource.Origin.Server,
            lastLoadedAt = state.loadedAt,
            isRevalidating = false,
            lastFailure = null,
        )
        RealtimeRevalidation.Running -> {
            val hit = (snapshot as? CacheRead.Hit<T>) ?: retainedHit
            if (hit != null) {
                Resource(
                    value = hit.value,
                    origin = Resource.Origin.Cache,
                    lastLoadedAt = Instant.fromEpochMilliseconds(hit.lastLoadedAtEpochMs),
                    isRevalidating = true,
                    lastFailure = null,
                )
            } else {
                Resource(
                    value = null,
                    origin = Resource.Origin.None,
                    lastLoadedAt = null,
                    isRevalidating = true,
                    lastFailure = null,
                )
            }
        }
        is RealtimeRevalidation.Failed -> {
            val hit = (snapshot as? CacheRead.Hit<T>) ?: retainedHit
            if (hit != null) {
                Resource(
                    value = hit.value,
                    origin = Resource.Origin.Cache,
                    lastLoadedAt = Instant.fromEpochMilliseconds(hit.lastLoadedAtEpochMs),
                    isRevalidating = false,
                    lastFailure = state.error,
                )
            } else {
                Resource(
                    value = null,
                    origin = Resource.Origin.None,
                    lastLoadedAt = null,
                    isRevalidating = false,
                    lastFailure = state.error,
                )
            }
        }
        RealtimeRevalidation.Idle -> when (val read = snapshot) {
            is CacheRead.Hit -> Resource(
                value = read.value,
                origin = Resource.Origin.Cache,
                lastLoadedAt = Instant.fromEpochMilliseconds(read.lastLoadedAtEpochMs),
                isRevalidating = false,
                lastFailure = null,
            )
            CacheRead.Miss -> {
                val hit = retainedHit
                if (hit != null) {
                    Resource(
                        value = hit.value,
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = Instant.fromEpochMilliseconds(hit.lastLoadedAtEpochMs),
                        isRevalidating = false,
                        lastFailure = DomainError.NotFound("Cached detail snapshot is no longer available."),
                    )
                } else {
                    Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = DomainError.NotFound("Cached detail snapshot is no longer available."),
                    )
                }
            }
            is CacheRead.Corrupt -> {
                val hit = retainedHit
                if (hit != null) {
                    Resource(
                        value = hit.value,
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = Instant.fromEpochMilliseconds(hit.lastLoadedAtEpochMs),
                        isRevalidating = false,
                        lastFailure = DomainError.Validation(read.reason),
                    )
                } else {
                    Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = DomainError.Validation(read.reason),
                    )
                }
            }
        }
    }

    private fun <T> Flow<Resource<T>>.retainResourceOnFailure(
        canRetain: suspend () -> Boolean = { true },
    ): Flow<Resource<T>> {
        var lastResource: Resource<T>? = null
        return onEach { resource -> lastResource = resource }
            .catch { error ->
                if (error is CancellationException) throw error
                val failure = DomainError.StorageFailure(
                    "Media repository storage failure.",
                    error.message,
                )
                val retainable = try {
                    canRetain()
                } catch (checkError: CancellationException) {
                    throw checkError
                } catch (_: Throwable) {
                    false
                }
                emit(
                    lastResource?.takeIf { retainable && it.value != null }
                        ?.copy(isRevalidating = false, lastFailure = failure)
                        ?: Resource(
                            value = null,
                            origin = Resource.Origin.None,
                            lastLoadedAt = null,
                            isRevalidating = false,
                            lastFailure = failure,
                        ),
                )
            }
    }

    private fun sessionVerificationStorageFailure(): DomainError.StorageFailure =
        DomainError.StorageFailure("Failed to verify active session from local storage.")

    private data class RealtimeState<T>(
        val snapshot: CacheRead<T>,
        val retainedHit: CacheRead.Hit<T>?,
        val revalidation: RealtimeRevalidation<T>,
    )

    private sealed interface RealtimeRevalidation<out T> {
        data object Idle : RealtimeRevalidation<Nothing>
        data object Running : RealtimeRevalidation<Nothing>
        data class Succeeded<T>(val value: T, val loadedAt: Instant) : RealtimeRevalidation<T>
        data class Failed(val error: DomainError) : RealtimeRevalidation<Nothing>
    }

    private data class UnpersistedFallback<T>(
        val serverValue: T,
        val loadedAtEpochMs: Long,
        val baselinePersistedEpochMs: Long?,
        val minConfirmedCachedAtEpochMs: Long,
    )

    private sealed interface AccountOwnership {
        data object SameAccount : AccountOwnership
        data object AccountChangedOrMissing : AccountOwnership
        data class StorageError(val error: Throwable) : AccountOwnership
    }
}

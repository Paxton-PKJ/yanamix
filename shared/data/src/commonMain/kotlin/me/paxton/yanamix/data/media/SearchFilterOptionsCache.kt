package me.paxton.yanamix.data.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery

internal class SearchFilterOptionsCache(
    private val datasource: MediaDatasource,
    private val refreshScope: CoroutineScope,
    private val clock: () -> Long,
    private val cacheMaxAgeMs: Long,
    private val readSession: suspend (ServerId) -> DatasourceAuthSession?,
) {
    private val filterOptionsMutex = Mutex()
    private val filterOptionsCache = mutableMapOf<FilterOptionsCacheKey, CachedFilterOptions>()
    private val inFlightFilterOptions = mutableMapOf<FilterOptionsCacheKey, InFlightFilterOptions>()
    private val filterOptionsServerGeneration = mutableMapOf<ServerId, Long>()

    internal suspend fun load(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> {
        val initialSession = readSession(query.serverId) ?: return unauthorized(query.serverId)
        val expectedFingerprint = initialSession.fingerprint()
        var currentSession = initialSession
        while (true) {
            val key = FilterOptionsCacheKey(
                scope = CacheScope(query.serverId, currentSession.user.id),
                sessionFingerprint = expectedFingerprint,
            )
            val (cached, entry, isProducer) = filterOptionsMutex.withLock {
                val existing = filterOptionsCache[key]
                if (existing != null && !isStale(existing.cachedAtEpochMs)) {
                    Triple(existing.value, null, false)
                } else {
                    if (existing != null) {
                        filterOptionsCache.remove(key)
                    }
                    val currentInFlight = inFlightFilterOptions[key]
                    if (currentInFlight != null) {
                        Triple(null, currentInFlight, false)
                    } else {
                        val generation = filterOptionsServerGeneration[query.serverId] ?: 0L
                        val created = InFlightFilterOptions(generation = generation)
                        inFlightFilterOptions[key] = created
                        Triple(null, created, true)
                    }
                }
            }
            if (cached != null) {
                return DomainResult.Success(cached)
            }
            val inFlight = checkNotNull(entry)
            if (isProducer) {
                try {
                    val dsResult = datasource.searchFilterOptions(currentSession, query)
                    val result = if (readSession(query.serverId)?.fingerprint() != expectedFingerprint) {
                        supersededSessionFailure("Search filter options were superseded by a session change.")
                    } else {
                        when (dsResult) {
                            is DatasourceResult.Success -> DomainResult.Success(dsResult.value)
                            is DatasourceResult.Failure -> DomainResult.Failure(dsResult.error.toDomainError())
                        }
                    }
                    withContext(NonCancellable) {
                        filterOptionsMutex.withLock {
                            if (inFlightFilterOptions[key] === inFlight) {
                                inFlightFilterOptions.remove(key)
                            }
                            val currentGeneration = filterOptionsServerGeneration[query.serverId] ?: 0L
                            if (result is DomainResult.Success && currentGeneration == inFlight.generation) {
                                filterOptionsCache[key] = CachedFilterOptions(
                                    value = result.value,
                                    cachedAtEpochMs = clock(),
                                )
                            }
                        }
                        inFlight.result.complete(result)
                    }
                    return result
                } catch (error: CancellationException) {
                    withContext(NonCancellable) {
                        filterOptionsMutex.withLock {
                            if (inFlightFilterOptions[key] === inFlight) {
                                inFlightFilterOptions.remove(key)
                            }
                        }
                        inFlight.result.cancel(error)
                    }
                    throw error
                } catch (error: Throwable) {
                    withContext(NonCancellable) {
                        filterOptionsMutex.withLock {
                            if (inFlightFilterOptions[key] === inFlight) {
                                inFlightFilterOptions.remove(key)
                            }
                        }
                        inFlight.result.completeExceptionally(error)
                    }
                    throw error
                }
            } else {
                try {
                    val result = inFlight.result.await()
                    if (readSession(query.serverId)?.fingerprint() != expectedFingerprint) {
                        return supersededSessionFailure("Search filter options were superseded by a session change.")
                    }
                    return result
                } catch (error: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw error
                    val refreshedSession = readSession(query.serverId)
                    if (refreshedSession == null || refreshedSession.fingerprint() != expectedFingerprint) {
                        return supersededSessionFailure("Search filter options were superseded by a session change.")
                    }
                    currentSession = refreshedSession
                }
            }
        }
    }

    internal fun evict(serverId: ServerId) {
        if (filterOptionsMutex.tryLock()) {
            try {
                evictLocked(serverId)
            } finally {
                filterOptionsMutex.unlock()
            }
        } else {
            refreshScope.launch(start = CoroutineStart.UNDISPATCHED) {
                filterOptionsMutex.withLock {
                    evictLocked(serverId)
                }
            }
        }
    }

    private fun evictLocked(serverId: ServerId) {
        filterOptionsServerGeneration[serverId] = (filterOptionsServerGeneration[serverId] ?: 0L) + 1L
        filterOptionsCache.keys.removeAll { it.scope.serverId == serverId }
        val evictedInFlight = inFlightFilterOptions.entries
            .filter { it.key.scope.serverId == serverId }
            .map { it.key to it.value }
        evictedInFlight.forEach { (key, entry) ->
            inFlightFilterOptions.remove(key)
            entry.result.cancel(CancellationException("Session updated for server ${serverId.value}"))
        }
    }

    private fun isStale(lastLoadedAtEpochMs: Long): Boolean =
        (clock() - lastLoadedAtEpochMs) >= cacheMaxAgeMs || cacheMaxAgeMs == 0L

    private fun supersededSessionFailure(message: String): DomainResult.Failure = DomainResult.Failure(
        DomainError.ExternalFailure(message, superseded = true),
    )

    private data class FilterOptionsCacheKey(
        val scope: CacheScope,
        val sessionFingerprint: SessionFingerprint,
    )

    private data class CachedFilterOptions(
        val value: SearchFilterOptions,
        val cachedAtEpochMs: Long,
    )

    private class InFlightFilterOptions(
        val generation: Long,
        val result: CompletableDeferred<DomainResult<SearchFilterOptions>> = CompletableDeferred(),
    )
}

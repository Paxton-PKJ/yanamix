package me.paxton.yanamix.data.media

import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.repository.Resource

/**
 * One collection owns the refresh result; other collections only share the SQL source.
 * A refresh and its confirmation read must become visible together. Two independent flows
 * can otherwise combine a pre-commit miss with a completed refresh.
 */
internal class CacheObservation<T>(
    initial: CacheRead<T>,
    refreshing: Boolean,
    cacheOnly: Boolean,
    private val readBack: suspend () -> CacheRead<T>,
) {
    private data class Snapshot<T>(
        val read: CacheRead<T>,
        val refreshing: Boolean,
        val failure: DomainError? = null,
        val confirmed: Boolean = false,
    )

    private val state = MutableStateFlow(Snapshot(initial, refreshing))
    private val cacheOnlyMiss = cacheOnly && initial !is CacheRead.Hit
    // Only this subscriber's local reads and publications are ordered, never network calls or writes.
    private val publication = Mutex()

    fun resources(isCurrent: () -> Boolean = { true }): Flow<Resource<T>> =
        state.mapNotNull { snapshot ->
            if (isCurrent()) snapshot.toResource() else null
        }.distinctUntilChanged()

    suspend fun onRead(read: CacheRead<T>) = publication.withLock {
        val current = state.value
        // An unrelated table notification can start a query before our commit and deliver
        // its miss after the successful confirmation. Check the same local projection before
        // replacing a confirmed hit. A real deletion or corrupt snapshot remains visible.
        val next = if (current.confirmed && current.read is CacheRead.Hit && read !is CacheRead.Hit) {
            readBack()
        } else {
            read
        }
        state.value = current.copy(read = next)
    }

    suspend fun onSuccess(failureFor: (CacheRead<T>) -> DomainError?) = publication.withLock {
        val read = readBack()
        state.value = Snapshot(read, refreshing = false, failure = failureFor(read), confirmed = read is CacheRead.Hit)
    }

    suspend fun onFailure(error: DomainError) = publication.withLock {
        state.value = state.value.copy(refreshing = false, failure = error)
    }

    private fun Snapshot<T>.toResource(): Resource<T> {
        val hit = read as? CacheRead.Hit<T>
        val error = failure ?: when (read) {
            is CacheRead.Hit -> null
            CacheRead.Miss -> if (refreshing) null else DomainError.NotFound("Not found")
            is CacheRead.Corrupt -> when {
                refreshing -> null
                cacheOnlyMiss -> DomainError.NotFound("Not found")
                else -> DomainError.Validation(read.reason)
            }
        }
        return Resource(
            value = hit?.value,
            origin = if (hit == null) Resource.Origin.None else Resource.Origin.Cache,
            lastLoadedAt = hit?.let { Instant.fromEpochMilliseconds(it.lastLoadedAtEpochMs) },
            isRevalidating = refreshing,
            lastFailure = error,
        )
    }
}

internal fun <T> CacheRead<T>.toLocalResource(): Resource<T> = when (this) {
    is CacheRead.Hit -> Resource(
        value = value,
        origin = Resource.Origin.Cache,
        lastLoadedAt = Instant.fromEpochMilliseconds(lastLoadedAtEpochMs),
        isRevalidating = false,
        lastFailure = null,
    )
    CacheRead.Miss -> Resource(
        value = null,
        origin = Resource.Origin.None,
        lastLoadedAt = null,
        isRevalidating = false,
        lastFailure = DomainError.NotFound("No cached summary is available."),
    )
    is CacheRead.Corrupt -> Resource(
        value = null,
        origin = Resource.Origin.None,
        lastLoadedAt = null,
        isRevalidating = false,
        lastFailure = DomainError.Validation(reason),
    )
}

internal fun <T, R> Flow<Resource<T>>.mapResourceValue(transform: (T) -> R): Flow<Resource<R>> =
    map { resource ->
        Resource(
            value = resource.value?.let(transform),
            origin = resource.origin,
            lastLoadedAt = resource.lastLoadedAt,
            isRevalidating = resource.isRevalidating,
            lastFailure = resource.lastFailure,
        )
    }

package me.paxton.yanamix.data.server

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import me.paxton.yanamix.domain.id.ServerId

/**
 * Tracks a monotonic, non-reusable auth session version per [ServerId], completely separate from
 * media cache invalidation ([me.paxton.yanamix.data.cache.SqlCacheLifecycle]).
 *
 * Auth mutations ([RealServerRepository.login], [RealServerRepository.logout],
 * [RealServerRepository.deleteServer], and session-changing [RealServerRepository.currentUser])
 * advance the server's version synchronously when session storage changes. Readers and writers
 * capture [currentVersion] before reading credentials and verify [isCurrent] synchronously
 * **after** their last suspending storage read (e.g. `TokenStore.read` / `SettingsStore.readString`),
 * closing the TOCTOU window where an already-sampled snapshot becomes obsolete before returning.
 *
 * Holds only opaque monotonic counters and never stores or exposes credentials.
 */
class AuthSessionLifecycle {
    private val versions = MutableStateFlow<Map<ServerId, Long>>(emptyMap())

    fun currentVersion(serverId: ServerId): Long = versions.value[serverId] ?: 0L

    fun isCurrent(serverId: ServerId, expectedVersion: Long): Boolean =
        currentVersion(serverId) == expectedVersion

    fun advance(serverId: ServerId): Long {
        var next = 0L
        versions.update { current ->
            next = (current[serverId] ?: 0L) + 1L
            current + (serverId to next)
        }
        return next
    }
}

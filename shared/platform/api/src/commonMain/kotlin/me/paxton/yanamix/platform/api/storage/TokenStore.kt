package me.paxton.yanamix.platform.api.storage

interface TokenStore {
    suspend fun read(key: String): String?

    suspend fun write(key: String, value: String?)

    /**
     * Evicts any cached value for [key] so the next [read] re-fetches from the backing store.
     * Implementations without an in-memory cache are no-ops.
     */
    suspend fun invalidate(key: String) = Unit

    /**
     * Evicts all cached values so subsequent [read] calls re-fetch from the backing store.
     * Implementations without an in-memory cache are no-ops.
     */
    suspend fun invalidateAll() = Unit
}

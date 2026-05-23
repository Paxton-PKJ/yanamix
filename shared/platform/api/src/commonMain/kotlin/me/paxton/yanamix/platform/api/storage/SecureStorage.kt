package me.paxton.yanamix.platform.api.storage

interface SecureStorage {
    suspend fun read(key: SecureStorageKey): String?

    suspend fun write(key: SecureStorageKey, value: String?)

    suspend fun remove(key: SecureStorageKey)
}

package me.paxton.yanamix.platform.api.storage

interface TokenStore {
    suspend fun read(key: String): String?

    suspend fun write(key: String, value: String?)
}

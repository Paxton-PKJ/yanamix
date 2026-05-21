package me.paxton.yanamix.platform.api

interface TokenStore {
    suspend fun read(key: String): String?

    suspend fun write(key: String, value: String?)
}

interface NetworkMonitor {
    val isOnline: Boolean
}

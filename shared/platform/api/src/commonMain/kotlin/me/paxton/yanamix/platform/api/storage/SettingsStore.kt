package me.paxton.yanamix.platform.api.storage

interface SettingsStore {
    suspend fun readString(key: String): String?

    suspend fun writeString(key: String, value: String?)

    suspend fun readBoolean(key: String): Boolean?

    suspend fun writeBoolean(key: String, value: Boolean?)
}

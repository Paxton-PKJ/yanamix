package me.paxton.yanamix.platform.api.storage

sealed interface SettingsStoreEntry {
    val key: String

    data class StringEntry(
        override val key: String,
        val value: String?,
    ) : SettingsStoreEntry

    data class BooleanEntry(
        override val key: String,
        val value: Boolean?,
    ) : SettingsStoreEntry
}

interface SettingsStore {
    suspend fun readString(key: String): String?

    suspend fun writeString(key: String, value: String?)

    suspend fun readBoolean(key: String): Boolean?

    suspend fun writeBoolean(key: String, value: Boolean?)

    suspend fun writeBatch(entries: List<SettingsStoreEntry>) {
        entries.forEach { entry ->
            when (entry) {
                is SettingsStoreEntry.StringEntry -> writeString(entry.key, entry.value)
                is SettingsStoreEntry.BooleanEntry -> writeBoolean(entry.key, entry.value)
            }
        }
    }
}

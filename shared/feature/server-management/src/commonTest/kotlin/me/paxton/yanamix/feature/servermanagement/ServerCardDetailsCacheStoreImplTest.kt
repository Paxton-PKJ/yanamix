package me.paxton.yanamix.feature.servermanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.storage.SettingsStore

class ServerCardDetailsCacheStoreImplTest {
    @Test
    fun measureBytesCountsOnlyKnownServerCardEntries() = runTest {
        val settings = MemorySettingsStore()
        val json = Json { ignoreUnknownKeys = true }
        val store = ServerCardDetailsCacheStoreImpl(settings, json)
        val cache = ServerCardDetailsCache(
            serverId = "server-1",
            username = "用户",
            serverVersion = "4.9.0",
            cachedAt = 123L,
        )
        store.write(cache)
        settings.writeString("unrelated_setting", "not cache bytes")

        assertEquals(
            json.encodeToString(cache).encodeToByteArray().size.toLong(),
            store.measureBytes(listOf(ServerId("server-1"), ServerId("server-2"))),
        )
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()

        override suspend fun readString(key: String): String? = strings[key]

        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }

        override suspend fun readBoolean(key: String): Boolean? = null

        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }
}

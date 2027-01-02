package me.paxton.yanamix.feature.servermanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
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

    @Test
    fun readCorruptJsonLogsWarningAndEvictsEntry() = runTest {
        val settings = MemorySettingsStore()
        val key = "server_card_details_cache_server-1"
        settings.writeString(key, "{corrupt json")
        val logged = mutableListOf<Triple<LogLevel, Throwable?, LogContext?>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logged += Triple(level, cause, context)
            }
        }
        val store = ServerCardDetailsCacheStoreImpl(settings, logger = logger)

        assertNull(store.read(ServerId("server-1"), UserId("user-1")))
        assertNull(settings.readString(key))
        assertEquals(1, logged.size)
        assertEquals(LogLevel.Warning, logged.single().first)
        assertTrue(logged.single().second is SerializationException)
        assertEquals(LogDomain.Server, logged.single().third?.domain)
    }

    @Test
    fun readPropagatesCancellationExceptionWithoutDeletingValidCache() = runTest {
        val backing = MemorySettingsStore()
        val key = "server_card_details_cache_server-1"
        val validJson = Json.encodeToString(
            ServerCardDetailsCache(
                serverId = "server-1",
                userId = "user-1",
                username = "用户",
                serverVersion = "4.9.0",
                cachedAt = 123L,
            ),
        )
        backing.writeString(key, validJson)
        val settings = object : SettingsStore by backing {
            override suspend fun readString(key: String): String? {
                throw CancellationException("cancelled")
            }
        }
        val store = ServerCardDetailsCacheStoreImpl(settings)

        assertFailsWith<CancellationException> {
            store.read(ServerId("server-1"), UserId("user-1"))
        }
        assertNotNull(backing.readString(key))
    }

    @Test
    fun readPropagatesStorageExceptionWithoutDeletingValidCache() = runTest {
        val backing = MemorySettingsStore()
        val key = "server_card_details_cache_server-1"
        val validJson = Json.encodeToString(
            ServerCardDetailsCache(
                serverId = "server-1",
                userId = "user-1",
                username = "用户",
                serverVersion = "4.9.0",
                cachedAt = 123L,
            ),
        )
        backing.writeString(key, validJson)
        val settings = object : SettingsStore by backing {
            override suspend fun readString(key: String): String? {
                throw IllegalStateException("transient storage I/O error")
            }
        }
        val store = ServerCardDetailsCacheStoreImpl(settings)

        assertFailsWith<IllegalStateException> {
            store.read(ServerId("server-1"), UserId("user-1"))
        }
        assertEquals(validJson, backing.readString(key))
    }

    @Test
    fun readReturnsEntryOnlyWhenUserIdMatches() = runTest {
        val settings = MemorySettingsStore()
        val store = ServerCardDetailsCacheStoreImpl(settings)
        val cache = ServerCardDetailsCache(
            serverId = "server-1",
            userId = "user-a",
            username = "Alice",
            serverVersion = "4.9.0",
            movieCount = 10,
            seriesCount = 5,
            cachedAt = 123L,
        )
        store.write(cache)

        assertEquals(cache, store.read(ServerId("server-1"), UserId("user-a")))
        assertNull(store.read(ServerId("server-1"), UserId("user-b")))
        assertNotNull(settings.readString("server_card_details_cache_server-1"))
    }

    @Test
    fun readTreatsLegacyEntryWithoutUserIdAsCacheMiss() = runTest {
        val settings = MemorySettingsStore()
        val key = "server_card_details_cache_server-1"
        settings.writeString(
            key,
            """{"serverId":"server-1","username":"LegacyAlice","serverVersion":"4.8.0","movieCount":3,"seriesCount":2,"cachedAt":123}""",
        )
        val store = ServerCardDetailsCacheStoreImpl(settings)

        assertNull(store.read(ServerId("server-1"), UserId("user-a")))
        assertNotNull(settings.readString(key))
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

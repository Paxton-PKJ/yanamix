package me.paxton.yanamix.data.image

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class ServerTokenResolverTest {
    @Test
    fun protectedUrlResolvesServerUserAndToken() = runTest {
        val stores = stores(
            serversJson = serversJson(
                server("server-1", "https://emby.example.test", "user-1"),
            ),
            tokens = mapOf("emby.token.server-1" to "token-1"),
        )

        val result = ServerTokenResolver(stores.settings, stores.tokens)
            .resolveRequest("https://emby.example.test/Items/movie-1/Images/Primary")

        val authenticated = assertIs<ServerImageRequestResolution.Authenticated>(result)
        assertEquals("server-1", authenticated.auth.serverId.value)
        assertEquals("user-1", authenticated.auth.userId.value)
        assertEquals("token-1", authenticated.auth.token)
    }

    @Test
    fun longestMatchingBaseUrlOwnsTheRequest() = runTest {
        val stores = stores(
            serversJson = serversJson(
                server("root", "https://example.test", "root-user"),
                server("emby", "https://example.test/emby", "emby-user"),
            ),
            tokens = mapOf(
                "emby.token.root" to "root-token",
                "emby.token.emby" to "emby-token",
            ),
        )

        val result = ServerTokenResolver(stores.settings, stores.tokens)
            .resolveRequest("https://example.test/emby/Items/movie-1/Images/Primary")

        val authenticated = assertIs<ServerImageRequestResolution.Authenticated>(result)
        assertEquals("emby", authenticated.auth.serverId.value)
        assertEquals("emby-user", authenticated.auth.userId.value)
    }

    @Test
    fun externalUrlIsPublic() = runTest {
        val stores = stores(
            serversJson = serversJson(server("server-1", "https://emby.example.test", "user-1")),
            tokens = mapOf("emby.token.server-1" to "token-1"),
        )

        val result = ServerTokenResolver(stores.settings, stores.tokens)
            .resolveRequest("https://cdn.example.test/public/icon.png")

        assertIs<ServerImageRequestResolution.Public>(result)
    }

    @Test
    fun matchingServerWithoutTokenIsExplicitlyUnavailable() = runTest {
        val stores = stores(
            serversJson = serversJson(server("server-1", "https://emby.example.test", "user-1")),
            tokens = emptyMap(),
        )

        val result = ServerTokenResolver(stores.settings, stores.tokens)
            .resolveRequest("https://emby.example.test/Items/movie-1/Images/Primary")

        val unavailable = assertIs<ServerImageRequestResolution.Unavailable>(result)
        assertEquals("server-1", unavailable.serverId.value)
        assertEquals("user-1", unavailable.userId?.value)
    }

    private fun server(id: String, baseUrl: String, userId: String): String =
        """{"id":"$id","baseUrl":"$baseUrl","session":{"sessionId":"session-$id","userId":"$userId"}}"""

    private fun serversJson(vararg servers: String): String =
        """{"servers":[${servers.joinToString(",")}]}"""

    private fun stores(serversJson: String, tokens: Map<String, String>): Stores {
        val settings = MemorySettingsStore().apply { strings["emby.servers"] = serversJson }
        val tokenStore = MemoryTokenStore().apply { values.putAll(tokens) }
        return Stores(settings, tokenStore)
    }

    private data class Stores(
        val settings: MemorySettingsStore,
        val tokens: MemoryTokenStore,
    )

    private class MemorySettingsStore : SettingsStore {
        val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()

        override suspend fun readString(key: String): String? = strings[key]

        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }

        override suspend fun readBoolean(key: String): Boolean? = booleans[key]

        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }

    private class MemoryTokenStore : TokenStore {
        val values = mutableMapOf<String, String>()

        override suspend fun read(key: String): String? = values[key]

        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}


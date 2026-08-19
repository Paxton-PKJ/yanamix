package me.paxton.yanamix.data.image

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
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

    /**
     * 服务器显示名随解析结果一并返回，供图片日志按服务器归组（ADR-0048 决策 23）。
     *
     * 名字本就在这份被完整解析的 `emby.servers` JSON 里（`RealServerRepository` 写入时带 `name`），
     * 此前只是本类的私有 DTO 未声明该字段、被 `ignoreUnknownKeys` 静默丢掉——故取它**不产生任何新增读取**。
     */
    @Test
    fun resolvedServerCarriesItsDisplayName() = runTest {
        val stores = stores(
            serversJson = serversJson(
                server("server-1", "https://emby.example.test", "user-1", name = "家庭影院"),
            ),
            tokens = mapOf("emby.token.server-1" to "token-1"),
        )

        val result = ServerTokenResolver(stores.settings, stores.tokens)
            .resolveRequest("https://emby.example.test/Items/movie-1/Images/Primary")

        val authenticated = assertIs<ServerImageRequestResolution.Authenticated>(result)
        assertEquals("家庭影院", authenticated.auth.serverName)
    }

    /**
     * 缺名或空白名一律返回 null，不编占位。
     *
     * 历史记录可能没有 `name`（该字段在本 DTO 里可空），而空白名会在日志折叠态渲染成一个空白 chip——
     * 用户看到一个不知所指的空标签，比不显示更糟。
     */
    @Test
    fun blankOrMissingServerNameResolvesToNull() = runTest {
        val stores = stores(
            serversJson = serversJson(
                server("blank", "https://blank.example.test", "user-1", name = "   "),
                server("missing", "https://missing.example.test", "user-2", name = null),
            ),
            tokens = mapOf(
                "emby.token.blank" to "token-blank",
                "emby.token.missing" to "token-missing",
            ),
        )
        val resolver = ServerTokenResolver(stores.settings, stores.tokens)

        val blank = assertIs<ServerImageRequestResolution.Authenticated>(
            resolver.resolveRequest("https://blank.example.test/Items/1/Images/Primary"),
        )
        val missing = assertIs<ServerImageRequestResolution.Authenticated>(
            resolver.resolveRequest("https://missing.example.test/Items/1/Images/Primary"),
        )

        assertNull(blank.auth.serverName)
        assertNull(missing.auth.serverName)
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

    /**
     * 实机抓到的真实缺陷：服务器记录里的 baseUrl 带**显式默认端口**（用户输入的原样，`normalizeServerUrl`
     * 只做 trim + 去尾斜杠），而请求 URL 经 Ktor `URLBuilder` 序列化时会省略默认端口。原先是纯字符串前缀
     * 匹配，于是这类服务器的**每一个**图片请求都被判为「公开内容」。
     *
     * 实机证据：探针显示 `PROBE-AUTH: 0 / PROBE-PUBLIC: 269`，9620 条图片日志中含 `server.name` 的为 0；
     * 该用户 10 台服务器全部存成 `https://host:443`。
     *
     * 三处同时静默失效：图片请求不带 `X-Emby-Token`（`tokenForUrl` 同一匹配）、图片缓存身份退化为公开形态
     * （ADR-0045 的按服务器+用户隔离未生效）、图片日志拿不到服务器名（服务器 chip 永不出现）。
     */
    @Test
    fun explicitDefaultPortInStoredBaseUrlStillOwnsPortlessRequestUrl() = runTest {
        val stores = stores(
            serversJson = serversJson(
                server("server-1", "https://emby.example.test:443", "user-1", name = "家庭影院"),
            ),
            tokens = mapOf("emby.token.server-1" to "token-1"),
        )

        val result = ServerTokenResolver(stores.settings, stores.tokens)
            .resolveRequest("https://emby.example.test/Items/movie-1/Images/Primary?Tag=abc")

        val authenticated = assertIs<ServerImageRequestResolution.Authenticated>(
            result,
            "带显式 :443 的服务器必须认领无端口的同源请求，否则图片无认证、无缓存隔离、无服务器名",
        )
        assertEquals("server-1", authenticated.auth.serverId.value)
        assertEquals("家庭影院", authenticated.auth.serverName)
        assertEquals("token-1", authenticated.auth.token)
    }

    /** 反向：请求 URL 带显式默认端口、记录不带，同样必须匹配上。 */
    @Test
    fun explicitDefaultPortInRequestUrlStillMatchesPortlessBaseUrl() = runTest {
        val stores = stores(
            serversJson = serversJson(server("server-1", "https://emby.example.test", "user-1")),
            tokens = mapOf("emby.token.server-1" to "token-1"),
        )

        val result = ServerTokenResolver(stores.settings, stores.tokens)
            .resolveRequest("https://emby.example.test:443/Items/movie-1/Images/Primary")

        assertIs<ServerImageRequestResolution.Authenticated>(result)
    }

    /** http 的默认端口是 80，同一套归一化必须同时覆盖它。 */
    @Test
    fun httpDefaultPortIsAlsoNormalized() = runTest {
        val stores = stores(
            serversJson = serversJson(server("server-1", "http://emby.example.test:80", "user-1")),
            tokens = mapOf("emby.token.server-1" to "token-1"),
        )

        val result = ServerTokenResolver(stores.settings, stores.tokens)
            .resolveRequest("http://emby.example.test/Items/movie-1/Images/Primary")

        assertIs<ServerImageRequestResolution.Authenticated>(result)
    }

    /**
     * 非默认端口**必须**仍然参与区分：归一化只能消除「默认端口写与不写」的差异，不能把端口一并忽略，
     * 否则同主机不同端口的两台服务器会互相认领对方的请求（连 token 都会串）。
     */
    @Test
    fun nonDefaultPortsStillDistinguishServers() = runTest {
        val stores = stores(
            serversJson = serversJson(
                server("a", "https://emby.example.test:8920", "user-a"),
                server("b", "https://emby.example.test:9443", "user-b"),
            ),
            tokens = mapOf("emby.token.a" to "token-a", "emby.token.b" to "token-b"),
        )
        val resolver = ServerTokenResolver(stores.settings, stores.tokens)

        val a = assertIs<ServerImageRequestResolution.Authenticated>(
            resolver.resolveRequest("https://emby.example.test:8920/Items/1/Images/Primary"),
        )
        val b = assertIs<ServerImageRequestResolution.Authenticated>(
            resolver.resolveRequest("https://emby.example.test:9443/Items/1/Images/Primary"),
        )

        assertEquals("a", a.auth.serverId.value)
        assertEquals("b", b.auth.serverId.value)
    }

    /** 归一化不得放宽主机边界：同后缀的不同主机不能被认领（否则 token 会发给第三方）。 */
    @Test
    fun similarHostnamesAreNotOwned() = runTest {
        val stores = stores(
            serversJson = serversJson(server("server-1", "https://emby.example.test", "user-1")),
            tokens = mapOf("emby.token.server-1" to "token-1"),
        )

        val result = ServerTokenResolver(stores.settings, stores.tokens)
            .resolveRequest("https://emby.example.test.evil.tld/Items/1/Images/Primary")

        assertIs<ServerImageRequestResolution.Public>(result)
    }

    private fun server(id: String, baseUrl: String, userId: String, name: String? = null): String {
        val nameField = name?.let { """"name":"$it",""" } ?: ""
        return """{"id":"$id",$nameField"baseUrl":"$baseUrl","session":{"sessionId":"session-$id","userId":"$userId"}}"""
    }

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


package me.paxton.yanamix.data.image

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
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
     * 空白名返回 null，不编占位：空白名会在日志折叠态渲染成一个空白 chip，用户看到一个不知所指的空标签，比不显示更糟。
     *
     * 缺 `name` 的记录不再被本类单独放行：写入方自首版起即要求 `name`，此前本类的私有 DTO 把它当可空，
     * 于是服务器仓储判为损坏的同一条记录在这里照常交出 token。现与仓储共用 [me.paxton.yanamix.data.server.ServerRecordStore]
     * 的契约，同样解码失败（分支 2 第 9 项）。
     */
    @Test
    fun blankServerNameResolvesToNullAndMissingNameIsRejectedLikeTheRepository() = runTest {
        val stores = stores(
            serversJson = serversJson(server("blank", "https://blank.example.test", "user-1", name = "   ")),
            tokens = mapOf("emby.token.blank" to "token-blank"),
        )
        val resolver = ServerTokenResolver(stores.settings, stores.tokens)

        val blank = assertIs<ServerImageRequestResolution.Authenticated>(
            resolver.resolveRequest("https://blank.example.test/Items/1/Images/Primary"),
        )
        assertNull(blank.auth.serverName)

        stores.settings.strings["emby.servers"] =
            """{"servers":[{"id":"missing","baseUrl":"https://missing.example.test","type":"Emby","session":{"userId":"u","userName":"u"}}]}"""
        assertFailsWith<SerializationException> {
            resolver.resolveRequest("https://missing.example.test/Items/1/Images/Primary")
        }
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

    @Test
    fun resolveAllRetainsRecordOrderAndSkipsUnavailableAccountsOnEachRead() = runTest {
        val stores = stores(
            serversJson(
                server("missing-user", "https://missing-user.test", ""),
                server("first", "https://first.test:443/", "first-user", "First"),
                server("missing-token", "https://missing-token.test", "user"),
                server("second", "https://second.test", "second-user"),
            ),
            mapOf("emby.token.first" to "first-token", "emby.token.second" to "second-token"),
        )
        val resolver = ServerTokenResolver(stores.settings, stores.tokens)
        val all = resolver.resolveAll()
        assertEquals(listOf("first", "second"), all.map { it.serverId.value })
        assertEquals(listOf("first-user", "second-user"), all.map { it.userId.value })
        assertEquals("https://first.test:443", all.first().baseUrl)
        assertEquals("First", all.first().serverName)
        stores.tokens.values["emby.token.first"] = "replacement-token"
        assertEquals("replacement-token", resolver.resolveAll().first().token)
    }

    @Test
    fun normalizedEqualLengthOwnersRetainFirstRecordAndOriginalBaseUrl() = runTest {
        val stores = stores(
            serversJson(
                server("first", "https://EXAMPLE.test/emby/", "user-first"),
                server("second", "https://example.test:443/emby", "user-second"),
            ),
            mapOf("emby.token.first" to "first-token", "emby.token.second" to "second-token"),
        )
        val result = ServerTokenResolver(stores.settings, stores.tokens)
            .resolveRequest("https://example.test/emby/Items/1?Tag=value#fragment")
        val auth = assertIs<ServerImageRequestResolution.Authenticated>(result).auth
        assertEquals("first", auth.serverId.value)
        assertEquals("https://EXAMPLE.test/emby", auth.baseUrl)
    }

    @Test
    fun similarPathPrefixDoesNotOwnRequestAndMissingUserRemainsUnavailable() = runTest {
        val stores = stores(
            serversJson(server("emby", "https://example.test/emby", "")),
            mapOf("emby.token.emby" to "token"),
        )
        val resolver = ServerTokenResolver(stores.settings, stores.tokens)
        assertIs<ServerImageRequestResolution.Public>(resolver.resolveRequest("https://example.test/emby-other/Items/1"))
        assertIs<ServerImageRequestResolution.Public>(resolver.resolveRequest("example.test/emby/Items/1"))
        val unavailable = assertIs<ServerImageRequestResolution.Unavailable>(
            resolver.resolveRequest("https://example.test/emby?query=value#fragment"),
        )
        assertEquals("emby", unavailable.serverId.value)
        assertNull(unavailable.userId)
        assertEquals("emby", resolver.serverIdForUrl("https://example.test/emby")?.value)
    }

    @Test
    fun uncachedCallsObserveChangedMetadataAndTokens() = runTest {
        val stores = stores(
            serversJson(server("emby", "https://example.test", "old-user", "Old")),
            mapOf("emby.token.emby" to "old-token"),
        )
        val resolver = ServerTokenResolver(stores.settings, stores.tokens)
        val old = assertIs<ServerImageRequestResolution.Authenticated>(resolver.resolveRequest("https://example.test/Items/1"))
        assertEquals("old-user", old.auth.userId.value)
        stores.settings.strings["emby.servers"] = serversJson(server("emby", "https://example.test", "new-user", "New"))
        stores.tokens.values["emby.token.emby"] = "new-token"
        val updated = assertIs<ServerImageRequestResolution.Authenticated>(resolver.resolveRequest("https://example.test/Items/1"))
        assertEquals("new-user", updated.auth.userId.value)
        assertEquals("new-token", updated.auth.token)
        assertEquals("New", updated.auth.serverName)
        stores.tokens.values.clear()
        assertIs<ServerImageRequestResolution.Unavailable>(resolver.resolveRequest("https://example.test/Items/1"))
        stores.settings.strings["emby.servers"] = serversJson()
        assertIs<ServerImageRequestResolution.Public>(resolver.resolveRequest("https://example.test/Items/1"))
    }

    @Test
    fun metadataAndTokenFailuresPropagateWithoutPublicFallback() = runTest {
        val stores = stores("not-json", emptyMap())
        val resolver = ServerTokenResolver(stores.settings, stores.tokens)
        assertFailsWith<SerializationException> { resolver.resolveRequest("invalid-url") }
        assertFailsWith<SerializationException> { resolver.resolveAll() }

        stores.settings.strings["emby.servers"] = serversJson(server("emby", "https://example.test", "user"))
        val failure = IllegalStateException("Synthetic token-store failure")
        val failingTokens = object : TokenStore {
            override suspend fun read(key: String): String? = throw failure
            override suspend fun write(key: String, value: String?) = error("Unused")
        }
        val tokenResolver = ServerTokenResolver(stores.settings, failingTokens)
        assertSame(failure, assertFailsWith<IllegalStateException> { tokenResolver.resolveRequest("https://example.test/Items/1") })
    }

    @Test
    fun cancellationBeforeCpuWorkDoesNotReadTokenOrReturnAResolution() = runTest {
        val stores = stores(serversJson(server("emby", "https://example.test", "user")), emptyMap())
        val cpuScheduler = testScheduler
        var tokenReads = 0
        val tokens = object : TokenStore {
            override suspend fun read(key: String): String {
                tokenReads++
                return "token"
            }
            override suspend fun write(key: String, value: String?) = error("Unused")
        }
        val resolver = ServerTokenResolver(stores.settings, tokens, StandardTestDispatcher(cpuScheduler), ::urlOwnershipPrefix)
        val requests = listOf(
            async(start = CoroutineStart.UNDISPATCHED) { resolver.resolveRequest("https://example.test/Items/1") },
            async(start = CoroutineStart.UNDISPATCHED) { resolver.resolveAll() },
        )
        assertTrue(requests.all { it.isActive }, "Both parsing entry points suspend before CPU work")
        requests.forEach { it.cancel() }
        cpuScheduler.runCurrent()
        requests.forEach {
            it.join()
            assertTrue(it.isCancelled)
        }
        assertEquals(0, tokenReads)
    }

    @Test
    fun reusesDecodedRecordsAndNormalizedPrefixesWhenRawIsUnchangedAndInvalidatesOnOutOfBandMutation() = runTest {
        me.paxton.yanamix.data.server.ServerRecordStore.resetDecodeCacheForTest()
        val initialRaw = serversJson(
            server("first", "https://first.test:443", "user-1", "First"),
            server("second", "https://second.test/emby", "user-2", "Second"),
        )
        val stores = stores(
            initialRaw,
            mapOf("emby.token.first" to "token-1", "emby.token.second" to "token-2"),
        )
        val normalizedUrls = mutableListOf<String>()
        val resolver = ServerTokenResolver(
            settingsStore = stores.settings,
            tokenStore = stores.tokens,
            cpuDispatcher = StandardTestDispatcher(testScheduler),
            ownershipPrefix = { url ->
                normalizedUrls += url
                urlOwnershipPrefix(url)
            },
        )

        repeat(5) { idx ->
            val resolved = assertIs<ServerImageRequestResolution.Authenticated>(
                resolver.resolveRequest("https://first.test/Items/$idx/Images/Primary"),
            )
            assertEquals("first", resolved.auth.serverId.value)
        }
        assertEquals(1, me.paxton.yanamix.data.server.ServerRecordStore.jsonDecodeCountForTest())
        assertEquals(1, normalizedUrls.count { it == "https://first.test:443" })
        assertEquals(1, normalizedUrls.count { it == "https://second.test/emby" })

        // Out-of-band mutation to raw JSON immediately invalidates both decoded records and normalized prefixes.
        stores.settings.strings["emby.servers"] = serversJson(
            server("first", "https://first.test:443", "user-1-updated", "First Updated"),
        )
        val updated = assertIs<ServerImageRequestResolution.Authenticated>(
            resolver.resolveRequest("https://first.test/Items/99/Images/Primary"),
        )
        assertEquals("user-1-updated", updated.auth.userId.value)
        assertEquals("First Updated", updated.auth.serverName)
        assertEquals(2, me.paxton.yanamix.data.server.ServerRecordStore.jsonDecodeCountForTest())
        assertEquals(2, normalizedUrls.count { it == "https://first.test:443" })

        // Corrupt JSON is never cached and still throws SerializationException on every call.
        stores.settings.strings["emby.servers"] = "{corrupt-json"
        assertFailsWith<SerializationException> { resolver.resolveRequest("https://first.test/Items/1") }
        assertFailsWith<SerializationException> { resolver.resolveRequest("https://first.test/Items/1") }
        stores.settings.strings["emby.servers"] = initialRaw
        assertIs<ServerImageRequestResolution.Authenticated>(resolver.resolveRequest("https://first.test/Items/1"))
    }

    @Test
    fun resolveRequestAndResolveAllReconcileAccountSwitchAndLogoutDuringSuspendedTokenRead() = runTest {
        val capturedForRequest = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseForRequest = kotlinx.coroutines.CompletableDeferred<Unit>()
        var readCalls = 0
        val settings = MemorySettingsStore().apply {
            strings["emby.servers"] = serversJson(server("emby", "https://example.test", "user-a", "Emby"))
        }
        val backingTokens = object : TokenStore {
            val values = mutableMapOf("emby.token.emby" to "synthetic-token-a")
            override suspend fun read(key: String): String? {
                val captured = values[key]
                if (++readCalls == 1) {
                    capturedForRequest.complete(Unit)
                    releaseForRequest.await()
                }
                return captured
            }

            override suspend fun write(key: String, value: String?) {
                if (value == null) values.remove(key) else values[key] = value
            }
        }
        me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens).use { cachingTokens ->
            val resolver = ServerTokenResolver(
                settingsStore = settings,
                tokenStore = cachingTokens,
                cpuDispatcher = StandardTestDispatcher(testScheduler),
                ownershipPrefix = ::urlOwnershipPrefix,
            )

            // 1. Account switch while resolveRequest is suspended in tokenStore.read after reading user-a's record.
            val inFlightRequest = async(start = CoroutineStart.UNDISPATCHED) {
                resolver.resolveRequest("https://example.test/Items/1/Images/Primary")
            }
            testScheduler.runCurrent()
            capturedForRequest.await()

            cachingTokens.write("emby.token.emby", "synthetic-token-b")
            settings.strings["emby.servers"] = serversJson(server("emby", "https://example.test", "user-b", "Emby"))
            releaseForRequest.complete(Unit)

            val afterSwitch = assertIs<ServerImageRequestResolution.Authenticated>(inFlightRequest.await()).auth
            assertEquals("user-b", afterSwitch.userId.value)
            assertEquals("synthetic-token-b", afterSwitch.token)

            // 2. Logout while resolveAll and resolveRequest are both suspended on the same cold token read.
            val capturedForAll = kotlinx.coroutines.CompletableDeferred<Unit>()
            val releaseForAll = kotlinx.coroutines.CompletableDeferred<Unit>()
            val logoutBacking = object : TokenStore {
                val values = mutableMapOf("emby.token.emby" to "synthetic-token-b")
                var calls = 0
                override suspend fun read(key: String): String? {
                    val captured = values[key]
                    if (++calls == 1) {
                        capturedForAll.complete(Unit)
                        releaseForAll.await()
                    }
                    return captured
                }

                override suspend fun write(key: String, value: String?) {
                    if (value == null) values.remove(key) else values[key] = value
                }
            }
            me.paxton.yanamix.platform.api.storage.CachingTokenStore(logoutBacking).use { logoutCaching ->
                val logoutResolver = ServerTokenResolver(
                    settingsStore = settings,
                    tokenStore = logoutCaching,
                    cpuDispatcher = StandardTestDispatcher(testScheduler),
                    ownershipPrefix = ::urlOwnershipPrefix,
                )
                val inFlightAll = async(start = CoroutineStart.UNDISPATCHED) { logoutResolver.resolveAll() }
                val inFlightReq = async(start = CoroutineStart.UNDISPATCHED) {
                    logoutResolver.resolveRequest("https://example.test/Items/2/Images/Primary")
                }
                testScheduler.runCurrent()
                capturedForAll.await()

                logoutCaching.write("emby.token.emby", null)
                settings.strings["emby.servers"] =
                    """{"servers":[{"id":"emby","name":"Emby","baseUrl":"https://example.test","type":"Emby"}]}"""
                releaseForAll.complete(Unit)

                assertEquals(emptyList(), inFlightAll.await())
                val unavailable = assertIs<ServerImageRequestResolution.Unavailable>(inFlightReq.await())
                assertEquals("emby", unavailable.serverId.value)
                assertNull(unavailable.userId)
            }
        }
    }

    // 字段集与写入方 RealServerRepository 一致（name/type/session.userName 必填，分支 2 第 9 项）。
    private fun server(id: String, baseUrl: String, userId: String, name: String = id): String =
        """{"id":"$id","name":"$name","baseUrl":"$baseUrl","type":"Emby","session":{"sessionId":"session-$id","userId":"$userId","userName":"$userId"}}"""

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


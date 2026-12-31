package me.paxton.yanamix.appshell.image

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.coroutines.cancellation.CancellationException

class EmbyImageInterceptorTest {
    @Test
    fun requestSnapshotTokenPreventsDynamicResolverLookup() = runTest {
        var resolverCalled = false

        val token = resolveImageTokenToAppend(
            existingToken = "snapshot-token",
            url = "https://emby.example.test/Items/movie-1/Images/Primary",
            resolveToken = {
                resolverCalled = true
                "new-session-token"
            },
        )

        assertNull(token)
        assertFalse(resolverCalled)
    }

    @Test
    fun requestWithoutSnapshotTokenUsesCompatibleDynamicResolution() = runTest {
        var resolvedUrl: String? = null
        val url = "https://emby.example.test/Items/movie-1/Images/Primary"

        val token = resolveImageTokenToAppend(
            existingToken = null,
            url = url,
            resolveToken = { requestUrl ->
                resolvedUrl = requestUrl
                "current-session-token"
            },
        )

        assertEquals("current-session-token", token)
        assertEquals(url, resolvedUrl)
    }

    @Test
    fun missingTokenAddsNoAuthenticationHeaders() = runTest {
        var policyCalled = false
        val policy = object : ImageRequestPolicy by TestImageRequestPolicy {
            override fun authenticationHeaders(accessToken: String): Map<String, String> {
                policyCalled = true
                error("No token is available")
            }
        }
        val headers = resolveImageHeadersToAppend(
            existingHeader = { null },
            url = "https://images.example.test/image",
            requestPolicy = policy,
            resolveToken = { null },
        )
        assertEquals(emptyMap(), headers)
        assertFalse(policyCalled)
    }

    @Test
    fun suppliedAuthenticationHeaderSkipsResolverAndPolicy() = runTest {
        val policy = object : ImageRequestPolicy by TestImageRequestPolicy {
            override fun authenticationHeaders(accessToken: String): Map<String, String> =
                error("The request already has its snapshot authentication")
        }
        val headers = resolveImageHeadersToAppend(
            existingHeader = { name -> if (name == policy.accessTokenHeaderName) "snapshot-token" else null },
            url = "https://images.example.test/image",
            requestPolicy = policy,
            resolveToken = { error("The request snapshot must retain its token") },
        )
        assertEquals(emptyMap(), headers)
    }

    @Test
    fun injectedHeaderPolicyPreservesEveryExistingHeader() = runTest {
        val policy = object : ImageRequestPolicy by TestImageRequestPolicy {
            override fun authenticationHeaders(accessToken: String): Map<String, String> =
                mapOf(accessTokenHeaderName to "formatted:$accessToken", "X-Existing" to "replacement")
        }
        val url = "https://images.example.test/image"
        val headers = resolveImageHeadersToAppend(
            existingHeader = { name -> if (name == "X-Existing") "original" else null },
            url = url,
            requestPolicy = policy,
            resolveToken = { requestedUrl -> assertEquals(url, requestedUrl); "current-token" },
        )
        assertEquals(mapOf("X-Test-Token" to "formatted:current-token"), headers)
    }

    @Test
    fun timeoutConfigurationUsesInjectedValuesWithoutTotalRequestLimit() {
        val config = HttpTimeoutConfig().apply { applyImageRequestPolicy(TestImageRequestPolicy) }
        assertEquals(1_234L, config.connectTimeoutMillis)
        assertEquals(5_678L, config.socketTimeoutMillis)
        assertNull(config.requestTimeoutMillis)
    }

    @Test
    fun cancellationFromTokenResolutionPropagatesUnchanged() = runTest {
        val cancellation = CancellationException("left composition")
        val thrown = assertFailsWith<CancellationException> {
            resolveImageHeadersToAppend(
                existingHeader = { null },
                url = "https://images.example.test/image",
                requestPolicy = TestImageRequestPolicy,
                resolveToken = { throw cancellation },
            )
        }
        assertSame(cancellation, thrown)
    }

    @Test
    fun crossOriginImageRedirectsStripAuthenticationHeadersAndLogEachHop() = runTest {
        val markerToken = "marker-token-123"
        val resolver = resolverFor(
            serversJson = """{"servers":[{"id":"server-a","name":"ServerA","baseUrl":"https://emby.example.test","type":"Emby","session":{"sessionId":"s1","userId":"u1","userName":"alice"}}]}""",
            tokens = mapOf("emby.token.server-a" to markerToken),
        )
        for (redirectStatus in listOf(HttpStatusCode.Found, HttpStatusCode.TemporaryRedirect, HttpStatusCode.PermanentRedirect)) {
            val logs = mutableListOf<String>()
            val logger = object : AppLogger {
                override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                    logs += message
                }
            }
            var targetTokenHeader: String? = "unset"
            var targetAuthHeader: String? = "unset"
            val engine = MockEngine { request ->
                when (request.url.host) {
                    "emby.example.test" -> {
                        assertEquals(markerToken, request.headers[TestImageRequestPolicy.accessTokenHeaderName])
                        respond(
                            content = "",
                            status = redirectStatus,
                            headers = headersOf(HttpHeaders.Location, "https://cdn.evil.test/sink/image"),
                        )
                    }
                    else -> {
                        targetTokenHeader = request.headers[TestImageRequestPolicy.accessTokenHeaderName]
                        targetAuthHeader = request.headers["X-Emby-Authorization"]
                        respond(content = "ok", status = HttpStatusCode.OK)
                    }
                }
            }
            val client = createImageHttpClient(resolver, TestImageRequestPolicy, logger, engine)
            try {
                val response = client.get("https://emby.example.test/Items/1/Images/Primary") {
                    header("X-Emby-Authorization", "Emby Client=\"Yanamix\"")
                }
                assertEquals(HttpStatusCode.OK, response.status)
                assertNull(targetTokenHeader, "HTTP ${redirectStatus.value} must strip access token header on cross-origin redirect")
                assertNull(targetAuthHeader, "HTTP ${redirectStatus.value} must strip auth headers on cross-origin redirect")
                assertEquals(2, logs.size)
                assertTrue(logs[0].endsWith("→ ${redirectStatus.value}"))
                assertTrue(logs[1].endsWith("→ 200"))
                assertTrue(logs.none { it.contains(markerToken) })
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun crossServerImageRedirectStripsCredentialsEvenWhenTargetIsConfigured() = runTest {
        val resolver = resolverFor(
            serversJson = """{"servers":[
                {"id":"server-a","name":"ServerA","baseUrl":"https://shared.example.test/a","type":"Emby","session":{"sessionId":"sa","userId":"ua","userName":"alice"}},
                {"id":"server-b","name":"ServerB","baseUrl":"https://shared.example.test/b","type":"Emby","session":{"sessionId":"sb","userId":"ub","userName":"bob"}}
            ]}""",
            tokens = mapOf(
                "emby.token.server-a" to "token-a",
                "emby.token.server-b" to "token-b",
            ),
        )
        var targetTokenHeader: String? = "unset"
        val engine = MockEngine { request ->
            if (request.url.encodedPath.startsWith("/a/")) {
                assertEquals("token-a", request.headers[TestImageRequestPolicy.accessTokenHeaderName])
                respond(
                    content = "",
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "https://shared.example.test/b/Items/1/Images/Primary"),
                )
            } else {
                targetTokenHeader = request.headers[TestImageRequestPolicy.accessTokenHeaderName]
                respond(content = "ok", status = HttpStatusCode.OK)
            }
        }
        val client = createImageHttpClient(resolver, TestImageRequestPolicy, logger = null, engine = engine)
        try {
            val response = client.get("https://shared.example.test/a/Items/1/Images/Primary")
            assertEquals(HttpStatusCode.OK, response.status)
            assertNull(targetTokenHeader, "Redirect to a different configured server must strip auth headers")
        } finally {
            client.close()
        }
    }

    @Test
    fun sameOriginSubpathAndHttpToHttpsUpgradePreserveImageToken() = runTest {
        val markerToken = "token-upgrade"
        val resolver = resolverFor(
            serversJson = """{"servers":[{"id":"server-a","name":"ServerA","baseUrl":"http://emby.example.test","type":"Emby","session":{"sessionId":"s1","userId":"u1","userName":"alice"}}]}""",
            tokens = mapOf("emby.token.server-a" to markerToken),
        )
        var finalTokenHeader: String? = null
        val engine = MockEngine { request ->
            if (request.url.protocol.name == "http") {
                assertEquals(markerToken, request.headers[TestImageRequestPolicy.accessTokenHeaderName])
                respond(
                    content = "",
                    status = HttpStatusCode.TemporaryRedirect,
                    headers = headersOf(HttpHeaders.Location, "https://emby.example.test/emby/Items/1/Images/Primary"),
                )
            } else {
                finalTokenHeader = request.headers[TestImageRequestPolicy.accessTokenHeaderName]
                respond(content = "ok", status = HttpStatusCode.OK)
            }
        }
        val client = createImageHttpClient(resolver, TestImageRequestPolicy, logger = null, engine = engine)
        try {
            val response = client.get("http://emby.example.test/Items/1/Images/Primary")
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(markerToken, finalTokenHeader)
        } finally {
            client.close()
        }
    }

    @Test
    fun httpsToHttpDowngradeImageRedirectIsNotFollowed() = runTest {
        val resolver = resolverFor(
            serversJson = """{"servers":[{"id":"server-a","name":"ServerA","baseUrl":"https://emby.example.test","type":"Emby","session":{"sessionId":"s1","userId":"u1","userName":"alice"}}]}""",
            tokens = mapOf("emby.token.server-a" to "token-a"),
        )
        var downgradedContacted = false
        val engine = MockEngine { request ->
            if (request.url.protocol.name == "https") {
                respond(
                    content = "",
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "http://emby.example.test/Items/1/Images/Primary"),
                )
            } else {
                downgradedContacted = true
                respond(content = "downgraded", status = HttpStatusCode.OK)
            }
        }
        val client = createImageHttpClient(resolver, TestImageRequestPolicy, logger = null, engine = engine)
        try {
            val response = client.get("https://emby.example.test/Items/1/Images/Primary")
            assertEquals(HttpStatusCode.Found, response.status)
            assertFalse(downgradedContacted, "allowHttpsDowngrade = false must prevent HTTPS -> HTTP image redirect")
        } finally {
            client.close()
        }
    }

    private fun resolverFor(serversJson: String, tokens: Map<String, String>): ServerTokenResolver {
        val settings = object : SettingsStore {
            override suspend fun readString(key: String): String? = if (key == "emby.servers") serversJson else null
            override suspend fun writeString(key: String, value: String?) = Unit
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val tokenStore = object : TokenStore {
            override suspend fun read(key: String): String? = tokens[key]
            override suspend fun write(key: String, value: String?) = Unit
        }
        return ServerTokenResolver(settings, tokenStore)
    }
}

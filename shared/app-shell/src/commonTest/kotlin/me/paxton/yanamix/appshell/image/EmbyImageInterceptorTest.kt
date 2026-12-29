package me.paxton.yanamix.appshell.image

import kotlinx.coroutines.test.runTest
import io.ktor.client.plugins.HttpTimeoutConfig
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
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
}

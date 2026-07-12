package me.paxton.yanamix.ui.foundation.image

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ImagePreloadExecutorContractTest {
    @Test
    fun resolvedAuthenticatedSourceIsReusedWithinIdentityRevision() = runTest {
        val cache = ImageSourceResolutionCache()
        var calls = 0
        val resolver = ImageSourceIdentityResolver { url ->
            calls++
            ImageSourceResolution.Ready(
                source = ImageSourceIdentity.Authenticated(url, "server", "user"),
                httpHeaders = mapOf("X-Test" to "token-not-in-key"),
            )
        }

        val first = resolveImageSource("https://example.invalid/image", null, 7, cache, resolver)
        val second = resolveImageSource("https://example.invalid/image", null, 7, cache, resolver)

        assertEquals(1, calls)
        assertEquals(first, second)
    }

    @Test
    fun revisionChangeResolvesTheSameUrlAgain() = runTest {
        val cache = ImageSourceResolutionCache()
        var calls = 0
        val resolver = ImageSourceIdentityResolver { url ->
            calls++
            ImageSourceResolution.Ready(ImageSourceIdentity.Authenticated(url, "server", "user-$calls"))
        }

        resolveImageSource("https://example.invalid/image", null, 1, cache, resolver)
        val next = resolveImageSource("https://example.invalid/image", null, 2, cache, resolver)

        assertEquals(2, calls)
        assertEquals("user-2", (assertIs<ImageSourceResolution.Ready>(next).source as ImageSourceIdentity.Authenticated).userId)
    }

    @Test
    fun publicContentBypassesAuthenticatedResolver() = runTest {
        val cache = ImageSourceResolutionCache()
        val resolution = resolveImageSource(
            url = "file:///icon.png",
            publicContentKey = "icon-generation-2",
            identityRevision = 4,
            cache = cache,
            resolver = ImageSourceIdentityResolver { error("resolver must not run") },
        )

        val ready = assertIs<ImageSourceResolution.Ready>(resolution)
        assertEquals("icon-generation-2", (ready.source as ImageSourceIdentity.Public).contentKey)
    }

    @Test
    fun resolverFailureRemainsExplicitUnavailable() = runTest {
        val failure = IllegalStateException("resolution failed")
        val resolution = resolveImageSource(
            url = "https://example.invalid/image",
            publicContentKey = null,
            identityRevision = 1,
            cache = ImageSourceResolutionCache(),
            resolver = ImageSourceIdentityResolver { throw failure },
        )

        assertEquals(failure, assertIs<ImageSourceResolution.Unavailable>(resolution).cause)
    }

    @Test
    fun resolverCancellationPropagates() = runTest {
        assertFailsWith<CancellationException> {
            resolveImageSource(
                url = "https://example.invalid/image",
                publicContentKey = null,
                identityRevision = 1,
                cache = ImageSourceResolutionCache(),
                resolver = ImageSourceIdentityResolver { throw CancellationException("cancel") },
            )
        }
    }

    @Test
    fun preloadEventsExposeNoSourceOrAuthenticationFields() {
        val event = ImagePreloadEvent.Started(
            requestId = "opaque-id",
            role = ImagePreloadRole.VerticalSpeculative,
        )

        assertEquals("opaque-id", event.requestId)
        assertEquals(ImagePreloadRole.VerticalSpeculative, event.role)
        assertEquals("Started(requestId=opaque-id, role=VerticalSpeculative)", event.toString())
    }
}

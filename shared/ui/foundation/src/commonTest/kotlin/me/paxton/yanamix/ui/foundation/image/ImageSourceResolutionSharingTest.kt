package me.paxton.yanamix.ui.foundation.image

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ImageSourceResolutionSharingTest {
    @Test
    fun concurrentMissesEnterResolverOnceAndReturnTheSameResult() = runTest {
        val cache = ImageSourceResolutionCache()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val ready = ready(url)
        val resolver = ImageSourceIdentityResolver {
            calls++
            release.await()
            ready
        }

        val first = async { resolveImageSource(url, null, 7, cache, resolver) }
        val second = async { resolveImageSource(url, null, 7, cache, resolver) }
        runCurrent()

        assertEquals(1, calls, "concurrent consumers must share the production resolver entry")
        release.complete(Unit)
        assertSame(ready, first.await())
        assertSame(ready, second.await())
    }

    @Test
    fun cancellingTheFirstWaiterDoesNotCancelTheOtherConsumer() = runTest {
        val cache = ImageSourceResolutionCache()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        var sourceFinished = false
        val ready = ready(url)
        val resolver = ImageSourceIdentityResolver {
            calls++
            try {
                release.await()
                ready
            } finally {
                sourceFinished = true
            }
        }
        val first = async { resolveImageSource(url, null, 7, cache, resolver) }
        val second = async { resolveImageSource(url, null, 7, cache, resolver) }
        runCurrent()

        first.cancelAndJoin()
        assertFalse(sourceFinished)
        release.complete(Unit)

        assertSame(ready, second.await())
        assertEquals(1, calls)
        assertTrue(sourceFinished)
    }

    @Test
    fun cancellingAllWaitersCancelsSourceAndAllowsAFreshRequest() = runTest {
        val cache = ImageSourceResolutionCache()
        var calls = 0
        var sourceCancelled = false
        val resolver = ImageSourceIdentityResolver {
            calls++
            try {
                awaitCancellation()
            } finally {
                sourceCancelled = true
            }
        }
        val first = async { resolveImageSource(url, null, 7, cache, resolver) }
        val second = async { resolveImageSource(url, null, 7, cache, resolver) }
        runCurrent()
        second.cancelAndJoin()
        assertFalse(sourceCancelled)
        first.cancelAndJoin()
        runCurrent()

        assertTrue(sourceCancelled)
        assertEquals(1, calls)
        assertNull(initialImageSourceResolution(url, null, 7, cache))
        val fresh = ready(url, "fresh")
        assertSame(fresh, resolveImageSource(url, null, 7, cache, ImageSourceIdentityResolver { fresh }))
    }

    @Test
    fun cancellationBeforeSourceDispatchNeverEntersResolverAndReleasesTheEntry() = runTest {
        val cache = ImageSourceResolutionCache()
        var calls = 0
        val resolver = ImageSourceIdentityResolver {
            calls++
            ready(url)
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { resolveImageSource(url, null, 7, cache, resolver) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { resolveImageSource(url, null, 7, cache, resolver) }
        first.cancel()
        second.cancel()
        runCurrent()

        assertEquals(0, calls)
        assertTrue(first.isCancelled)
        assertTrue(second.isCancelled)
        assertIs<ImageSourceResolution.Ready>(resolveImageSource(url, null, 7, cache, resolver))
        assertEquals(1, calls)
    }

    @Test
    fun failedSharedResolutionPreservesItsCauseAndIsNotCached() = runTest {
        val cache = ImageSourceResolutionCache()
        val release = CompletableDeferred<Unit>()
        val failure = IllegalStateException("synthetic source failure")
        var calls = 0
        val resolver = ImageSourceIdentityResolver {
            calls++
            release.await()
            throw failure
        }
        val first = async { resolveImageSource(url, null, 7, cache, resolver) }
        val second = async { resolveImageSource(url, null, 7, cache, resolver) }
        runCurrent()
        release.complete(Unit)

        val unavailable = assertIs<ImageSourceResolution.Unavailable>(first.await())
        assertSame(failure, unavailable.cause)
        assertSame(unavailable, second.await())
        assertEquals(1, calls)
        assertNull(initialImageSourceResolution(url, null, 7, cache))
        assertIs<ImageSourceResolution.Unavailable>(resolveImageSource(url, null, 7, cache, resolver))
        assertEquals(2, calls)
    }

    @Test
    fun returnedUnavailableAlsoAllowsTheNextRequestToResolveAgain() = runTest {
        val cache = ImageSourceResolutionCache()
        var calls = 0
        val unavailable = ImageSourceResolution.Unavailable()
        val resolver = ImageSourceIdentityResolver { calls++; unavailable }

        assertSame(unavailable, resolveImageSource(url, null, 7, cache, resolver))
        assertSame(unavailable, resolveImageSource(url, null, 7, cache, resolver))
        assertEquals(2, calls)
    }

    @Test
    fun resolverCancellationPropagatesToBothWaitersWithoutCachingAnUnavailable() = runTest {
        val cache = ImageSourceResolutionCache()
        val release = CompletableDeferred<Unit>()
        val cancellation = CancellationException("synthetic source cancellation")
        var calls = 0
        val resolver = ImageSourceIdentityResolver {
            calls++
            release.await()
            throw cancellation
        }
        val first = async { resolveImageSource(url, null, 7, cache, resolver) }
        val second = async { resolveImageSource(url, null, 7, cache, resolver) }
        runCurrent()
        release.complete(Unit)

        assertEquals(cancellation.message, assertFailsWith<CancellationException> { first.await() }.message)
        assertEquals(cancellation.message, assertFailsWith<CancellationException> { second.await() }.message)
        assertEquals(1, calls)
        assertNull(initialImageSourceResolution(url, null, 7, cache))
        val fresh = ready(url)
        assertSame(fresh, resolveImageSource(url, null, 7, cache, ImageSourceIdentityResolver { fresh }))
    }

    @Test
    fun oneCancelledWaiterBeforeDispatchDoesNotPreventTheRemainingOwnerFromResolving() = runTest {
        val cache = ImageSourceResolutionCache()
        var calls = 0
        val ready = ready(url)
        val resolver = ImageSourceIdentityResolver { calls++; ready }
        val first = async(start = CoroutineStart.UNDISPATCHED) { resolveImageSource(url, null, 7, cache, resolver) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { resolveImageSource(url, null, 7, cache, resolver) }
        first.cancel()

        assertSame(ready, second.await())
        assertTrue(first.isCancelled)
        assertEquals(1, calls)
    }

    @Test
    fun revisionChangeCancelsOldSourceAndKeepsTheNewIdentityHot() = runTest {
        val cache = ImageSourceResolutionCache()
        var cancelled = false
        val first = async {
            resolveImageSource(url, null, 7, cache, ImageSourceIdentityResolver {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            })
        }
        runCurrent()
        val next = ready(url, "new-user")

        assertSame(next, resolveImageSource(url, null, 8, cache, ImageSourceIdentityResolver { next }))
        runCurrent()
        assertTrue(cancelled)
        assertTrue(first.isCancelled)
        assertSame(next, initialImageSourceResolution(url, null, 8, cache))
    }

    @Test
    fun lateCancelledSourceCannotOverwriteOrRemoveItsSameRevisionReplacement() = runTest {
        val cache = ImageSourceResolutionCache()
        val oldRelease = CompletableDeferred<Unit>()
        val oldFinished = CompletableDeferred<Unit>()
        val nextRelease = CompletableDeferred<Unit>()
        var calls = 0
        val next = ready(url, "fresh-user")
        val resolver = ImageSourceIdentityResolver {
            calls++
            if (calls == 1) {
                try {
                    withContext(NonCancellable) { oldRelease.await() }
                    ready(url, "old-user")
                } finally {
                    oldFinished.complete(Unit)
                }
            } else {
                nextRelease.await()
                next
            }
        }
        val old = async { resolveImageSource(url, null, 7, cache, resolver) }
        runCurrent()
        old.cancelAndJoin()
        val replacement = async { resolveImageSource(url, null, 7, cache, resolver) }
        runCurrent()
        oldRelease.complete(Unit)
        oldFinished.await()
        runCurrent()

        assertNull(initialImageSourceResolution(url, null, 7, cache))
        val third = async { resolveImageSource(url, null, 7, cache, resolver) }
        runCurrent()
        assertEquals(2, calls, "old finally must not remove the replacement source")
        nextRelease.complete(Unit)
        assertSame(next, replacement.await())
        assertSame(next, third.await())
        assertSame(next, initialImageSourceResolution(url, null, 7, cache))
    }

    @Test
    fun lateOldRevisionCannotRepopulateCacheEvenWhenTheRevisionValueReturns() = runTest {
        val cache = ImageSourceResolutionCache()
        val oldRelease = CompletableDeferred<Unit>()
        val oldFinished = CompletableDeferred<Unit>()
        val old = async {
            resolveImageSource(url, null, 7, cache, ImageSourceIdentityResolver {
                try {
                    withContext(NonCancellable) { oldRelease.await() }
                    ready(url, "old-user")
                } finally {
                    oldFinished.complete(Unit)
                }
            })
        }
        runCurrent()
        cache.activateRevision(8)
        val newRelease = CompletableDeferred<Unit>()
        var calls = 0
        val current = ready(url, "current-user")
        val resolver = ImageSourceIdentityResolver { calls++; newRelease.await(); current }
        val replacement = async { resolveImageSource(url, null, 7, cache, resolver) }
        runCurrent()
        oldRelease.complete(Unit)
        oldFinished.await()
        runCurrent()

        assertTrue(old.isCancelled)
        assertNull(initialImageSourceResolution(url, null, 7, cache))
        val third = async { resolveImageSource(url, null, 7, cache, resolver) }
        runCurrent()
        assertEquals(1, calls)
        newRelease.complete(Unit)
        assertSame(current, replacement.await())
        assertSame(current, third.await())
        assertSame(current, initialImageSourceResolution(url, null, 7, cache))
    }

    @Test
    fun differentUrlsResolveIndependently() = runTest {
        val cache = ImageSourceResolutionCache()
        val release = CompletableDeferred<Unit>()
        val entered = mutableListOf<String>()
        val resolver = ImageSourceIdentityResolver { entered.add(it); release.await(); ready(it) }
        val otherUrl = "$url/other"
        val first = async { resolveImageSource(url, null, 7, cache, resolver) }
        val second = async { resolveImageSource(otherUrl, null, 7, cache, resolver) }
        runCurrent()

        assertEquals(listOf(url, otherUrl), entered)
        release.complete(Unit)
        assertEquals(url, assertIs<ImageSourceResolution.Ready>(first.await()).source.url)
        assertEquals(otherUrl, assertIs<ImageSourceResolution.Ready>(second.await()).source.url)
    }

    @Test
    fun separateCachesDoNotShareInFlightCredentials() = runTest {
        val firstCache = ImageSourceResolutionCache()
        val secondCache = ImageSourceResolutionCache()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val resolver = ImageSourceIdentityResolver {
            val user = "user-${++calls}"
            release.await()
            ready(url, user)
        }
        val first = async { resolveImageSource(url, null, 7, firstCache, resolver) }
        val second = async { resolveImageSource(url, null, 7, secondCache, resolver) }
        runCurrent()

        assertEquals(2, calls)
        release.complete(Unit)
        assertEquals("user-1", (assertIs<ImageSourceResolution.Ready>(first.await()).source as ImageSourceIdentity.Authenticated).userId)
        assertEquals("user-2", (assertIs<ImageSourceResolution.Ready>(second.await()).source as ImageSourceIdentity.Authenticated).userId)
    }

    @Test
    fun successfulSharedResultIsAvailableSynchronouslyOnRemount() = runTest {
        val cache = ImageSourceResolutionCache()
        val ready = ready(url)
        val resolver = ImageSourceIdentityResolver { ready }
        assertSame(ready, resolveImageSource(url, null, 7, cache, resolver))

        assertSame(ready, initialImageSourceResolution(url, null, 7, cache))
        assertSame(ready, resolveImageSource(url, null, 7, cache, ImageSourceIdentityResolver { error("hot hit must be synchronous") }))
        assertNull(initialImageSourceResolution(url, null, 8, cache))
    }

    @Test
    fun publicContentIsReadyWhileAuthenticatedResolutionIsStillSuspended() = runTest {
        val cache = ImageSourceResolutionCache()
        val release = CompletableDeferred<Unit>()
        val authenticated = ready(url)
        val first = async {
            resolveImageSource(url, null, 7, cache, ImageSourceIdentityResolver { release.await(); authenticated })
        }
        runCurrent()
        val resolver = ImageSourceIdentityResolver { error("public identity must bypass source resolution") }
        val public = assertIs<ImageSourceResolution.Ready>(resolveImageSource(url, "public-generation", 7, cache, resolver))

        assertEquals(ImageSourceIdentity.Public(url, "public-generation"), public.source)
        assertEquals(public, initialImageSourceResolution(url, "public-generation", 7, cache))
        assertFalse(first.isCompleted)
        release.complete(Unit)
        assertSame(authenticated, first.await())
    }

    private fun ready(url: String, user: String = "user") = ImageSourceResolution.Ready(
        ImageSourceIdentity.Authenticated(url, "server", user),
        httpHeaders = mapOf("X-Test" to "synthetic-token-$user"),
    )

    private companion object {
        const val url = "https://example.invalid/image"
    }
}

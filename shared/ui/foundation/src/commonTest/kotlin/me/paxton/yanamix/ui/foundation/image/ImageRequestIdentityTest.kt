package me.paxton.yanamix.ui.foundation.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class ImageRequestIdentityTest {
    @Test
    fun hotResolvedImageStartsReadyOnRemountWithinSameIdentityRevision() {
        val cache = ImageSourceResolutionCache()
        val ready = ImageSourceResolution.Ready(
            source = ImageSourceIdentity.Authenticated(
                url = url,
                serverId = "server-1",
                userId = "user-1",
            ),
            httpHeaders = mapOf("X-Emby-Token" to "token-1"),
        )
        assertNull(
            initialImageSourceResolution(
                url = url,
                publicContentKey = null,
                identityRevision = 7,
                cache = cache,
            ),
        )

        cache.record(identityRevision = 7, url = url, resolution = ready)

        assertSame(
            ready,
            initialImageSourceResolution(
                url = url,
                publicContentKey = null,
                identityRevision = 7,
                cache = cache,
            ),
        )
    }

    @Test
    fun identityRevisionDoesNotReusePriorUserOrTokenResolution() {
        val cache = ImageSourceResolutionCache()
        val userOne = ImageSourceResolution.Ready(
            source = ImageSourceIdentity.Authenticated(
                url = url,
                serverId = "server-1",
                userId = "user-1",
            ),
            httpHeaders = mapOf("X-Emby-Token" to "token-1"),
        )
        cache.record(identityRevision = 7, url = url, resolution = userOne)

        assertNull(
            initialImageSourceResolution(
                url = url,
                publicContentKey = null,
                identityRevision = 8,
                cache = cache,
            ),
        )
    }

    @Test
    fun latePriorRevisionResultCannotRepopulateCurrentRevision() {
        val cache = ImageSourceResolutionCache()
        val prior = ImageSourceResolution.Ready(
            source = ImageSourceIdentity.Authenticated(
                url = url,
                serverId = "server-1",
                userId = "user-1",
            ),
            httpHeaders = mapOf("X-Emby-Token" to "token-1"),
        )
        cache.activateRevision(8)

        cache.record(identityRevision = 7, url = url, resolution = prior)

        assertNull(cache.ready(identityRevision = 8, url = url))
    }

    @Test
    fun unavailableResolutionIsNotRememberedAsHotContent() {
        val cache = ImageSourceResolutionCache()

        cache.record(
            identityRevision = 7,
            url = url,
            resolution = ImageSourceResolution.Unavailable(),
        )

        assertNull(
            initialImageSourceResolution(
                url = url,
                publicContentKey = null,
                identityRevision = 7,
                cache = cache,
            ),
        )
    }

    private val url = "https://emby.example.test/Items/movie-1/Images/Backdrop?Tag=abc"

    @Test
    fun authenticatedKeysSeparateUsersForTheSameProtectedUrl() {
        val userOne = ImageRequestIdentity.authenticated(
            url = url,
            serverId = "server-1",
            userId = "user-1",
            decodeClass = ImageDecodeClass.Constrained,
        )
        val userTwo = ImageRequestIdentity.authenticated(
            url = url,
            serverId = "server-1",
            userId = "user-2",
            decodeClass = ImageDecodeClass.Constrained,
        )

        assertNotEquals(userOne.memoryCacheKey, userTwo.memoryCacheKey)
        assertNotEquals(userOne.diskCacheKey, userTwo.diskCacheKey)
        assertNotEquals(userOne.failureKey, userTwo.failureKey)
    }

    @Test
    fun constrainedAndFullDecodeClassesHaveIndependentMemoryAndFailureState() {
        val constrained = ImageRequestIdentity.authenticated(
            url = url,
            serverId = "server-1",
            userId = "user-1",
            decodeClass = ImageDecodeClass.Constrained,
        )
        val full = constrained.withDecodeClass(ImageDecodeClass.Full)

        assertNotEquals(constrained.memoryCacheKey, full.memoryCacheKey)
        assertNotEquals(constrained.failureKey, full.failureKey)
        assertEquals(constrained.diskCacheKey, full.diskCacheKey)
    }

    @Test
    fun publicIdentityUsesContentGenerationWithoutUserScope() {
        val first = ImageRequestIdentity.public(
            url = "file:///cache/icon-packs/pack-a/generation-2/icon.png",
            contentKey = "pack-a/generation-2/icon.png",
            decodeClass = ImageDecodeClass.Constrained,
        )
        val sameContent = ImageRequestIdentity.public(
            url = "file:///cache/icon-packs/pack-a/generation-2/icon.png",
            contentKey = "pack-a/generation-2/icon.png",
            decodeClass = ImageDecodeClass.Constrained,
        )
        val nextGeneration = ImageRequestIdentity.public(
            url = "file:///cache/icon-packs/pack-a/generation-3/icon.png",
            contentKey = "pack-a/generation-3/icon.png",
            decodeClass = ImageDecodeClass.Constrained,
        )

        assertEquals(first, sameContent)
        assertNotEquals(first.memoryCacheKey, nextGeneration.memoryCacheKey)
        assertNotEquals(first.diskCacheKey, nextGeneration.diskCacheKey)
        assertNotEquals(first.failureKey, nextGeneration.failureKey)
    }

    @Test
    fun structuredKeyEncodingDoesNotCollideWhenValuesContainSeparators() {
        val first = ImageRequestIdentity.authenticated(
            url = "https://example.test/a:b",
            serverId = "server:a",
            userId = "user",
            decodeClass = ImageDecodeClass.Constrained,
        )
        val second = ImageRequestIdentity.authenticated(
            url = "https://example.test/b",
            serverId = "server",
            userId = "a:user",
            decodeClass = ImageDecodeClass.Constrained,
        )

        assertNotEquals(first.memoryCacheKey, second.memoryCacheKey)
        assertNotEquals(first.diskCacheKey, second.diskCacheKey)
        assertNotEquals(first.failureKey, second.failureKey)
    }
}

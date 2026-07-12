package me.paxton.yanamix.appshell.image

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class EmbyImageInterceptorTest {
    @Test
    fun requestSnapshotTokenPreventsDynamicResolverLookup() = runTest {
        var resolverCalled = false

        val token = resolveEmbyTokenToAppend(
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

        val token = resolveEmbyTokenToAppend(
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
}

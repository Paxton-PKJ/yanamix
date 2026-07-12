package me.paxton.yanamix.ui.foundation.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FailedImageRegistryTest {
    private val identity = ImageRequestIdentity.authenticated(
        url = "https://emby.example.test/Items/movie-1/Images/Primary",
        serverId = "server-1",
        userId = "user-1",
        decodeClass = ImageDecodeClass.Constrained,
    )

    @Test
    fun failureLifecycleSupportsRetryExhaustionRecoveryAndIdentityChange() {
        val registry = FailedImageRegistry()
        val failureKey = identity.failureKey

        assertEquals(0, registry.count(failureKey))
        assertFalse(registry.isGivenUp(failureKey))

        repeat(ImageRetrySpec.maxRetries - 1) { failureIndex ->
            assertEquals(failureIndex + 1, registry.increment(failureKey))
            assertFalse(registry.isGivenUp(failureKey))
        }
        assertEquals(ImageRetrySpec.maxRetries, registry.increment(failureKey))
        assertTrue(registry.isGivenUp(failureKey))

        registry.markSuccess(failureKey)
        assertEquals(0, registry.count(failureKey))
        assertFalse(registry.isGivenUp(failureKey))

        repeat(ImageRetrySpec.maxRetries) { registry.increment(failureKey) }
        registry.retry(failureKey)
        assertEquals(0, registry.count(failureKey))
        assertFalse(registry.isGivenUp(failureKey))

        val otherUser = ImageRequestIdentity.authenticated(
            url = identity.url,
            serverId = "server-1",
            userId = "user-2",
            decodeClass = ImageDecodeClass.Constrained,
        )
        repeat(ImageRetrySpec.maxRetries) { registry.increment(failureKey) }
        assertTrue(registry.isGivenUp(failureKey))
        assertEquals(0, registry.count(otherUser.failureKey))
        assertFalse(registry.isGivenUp(otherUser.failureKey))
    }

    @Test
    fun mountingAnotherConsumerDoesNotResetSharedFailureState() {
        val registry = FailedImageRegistry()
        repeat(ImageRetrySpec.maxRetries) {
            registry.increment(identity.failureKey)
        }

        // 第二个 consumer 只读取同一共享 identity；mount 本身没有 reset 事件。
        registry.isGivenUp(identity.failureKey)

        assertTrue(registry.isGivenUp(identity.failureKey))
        assertEquals(ImageRetrySpec.maxRetries, registry.count(identity.failureKey))
    }

    @Test
    fun successClearsOnlyTheMatchingIdentity() {
        val registry = FailedImageRegistry()
        val full = identity.withDecodeClass(ImageDecodeClass.Full)
        registry.increment(identity.failureKey)
        registry.increment(full.failureKey)

        registry.markSuccess(identity.failureKey)

        assertEquals(0, registry.count(identity.failureKey))
        assertEquals(1, registry.count(full.failureKey))
    }

    @Test
    fun explicitRetryClearsOnlyTheMatchingIdentity() {
        val registry = FailedImageRegistry()
        val otherUser = ImageRequestIdentity.authenticated(
            url = identity.url,
            serverId = "server-1",
            userId = "user-2",
            decodeClass = ImageDecodeClass.Constrained,
        )
        repeat(ImageRetrySpec.maxRetries) {
            registry.increment(identity.failureKey)
            registry.increment(otherUser.failureKey)
        }

        registry.retry(identity.failureKey)

        assertFalse(registry.isGivenUp(identity.failureKey))
        assertTrue(registry.isGivenUp(otherUser.failureKey))
    }

    @Test
    fun identityChangeNaturallyUsesIndependentFailureState() {
        val registry = FailedImageRegistry()
        repeat(ImageRetrySpec.maxRetries) {
            registry.increment(identity.failureKey)
        }
        val otherUser = ImageRequestIdentity.authenticated(
            url = identity.url,
            serverId = "server-1",
            userId = "user-2",
            decodeClass = ImageDecodeClass.Constrained,
        )

        assertTrue(registry.isGivenUp(identity.failureKey))
        assertFalse(registry.isGivenUp(otherUser.failureKey))
    }
    @Test
    fun terminalFailureMatchesTheExistingAutomaticRetryContract() {
        assertFalse(imageFailureIsTerminal(ImageRequestMode.Standard, ImageRetrySpec.maxRetries - 1))
        assertTrue(imageFailureIsTerminal(ImageRequestMode.Standard, ImageRetrySpec.maxRetries))
        assertTrue(imageFailureIsTerminal(ImageRequestMode.CacheOnlyProbe, failureCount = 0))
    }
}

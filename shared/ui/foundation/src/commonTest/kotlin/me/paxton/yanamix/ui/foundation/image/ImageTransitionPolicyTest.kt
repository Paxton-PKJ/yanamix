package me.paxton.yanamix.ui.foundation.image

import coil3.decode.DataSource
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ImageTransitionPolicyTest {
    @Test
    fun pendingWhenVisibleAnimatesAnyAsyncSuccessSource() {
        DataSource.entries.forEach { source ->
            assertTrue(shouldAnimateImageTransition(ImageTransitionPolicy.PendingWhenVisible, source))
        }
    }

    @Test
    fun preloadNeverAnimates() {
        DataSource.entries.forEach { source ->
            assertFalse(shouldAnimateImageTransition(ImageTransitionPolicy.Preload, source))
        }
    }

    @Test
    fun standardPolicyKeepsExistingNonMemoryBehavior() {
        assertFalse(shouldAnimateImageTransition(ImageTransitionPolicy.Standard, DataSource.MEMORY_CACHE))
        assertTrue(shouldAnimateImageTransition(ImageTransitionPolicy.Standard, DataSource.MEMORY))
        assertTrue(shouldAnimateImageTransition(ImageTransitionPolicy.Standard, DataSource.DISK))
        assertTrue(shouldAnimateImageTransition(ImageTransitionPolicy.Standard, DataSource.NETWORK))
    }
}

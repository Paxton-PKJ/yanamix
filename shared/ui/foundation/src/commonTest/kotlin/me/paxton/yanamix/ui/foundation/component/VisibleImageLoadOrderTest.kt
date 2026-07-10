package me.paxton.yanamix.ui.foundation.component

import kotlin.test.Test
import kotlin.test.assertEquals

class VisibleImageLoadOrderTest {
    @Test
    fun appendsVisibleKeysInViewportOrder() {
        val keys = appendVisibleImageLoadKeys(
            loadedKeys = emptyList(),
            visibleKeys = listOf("media-2", "media-3", "media-4"),
        )

        assertEquals(listOf("media-2", "media-3", "media-4"), keys)
    }

    @Test
    fun keepsLoadedKeysAndAppendsNewlyVisibleKeysWhenViewportExpands() {
        val keys = appendVisibleImageLoadKeys(
            loadedKeys = listOf("media-2", "media-3"),
            visibleKeys = listOf("media-2", "media-3", "media-4", "media-5"),
        )

        assertEquals(listOf("media-2", "media-3", "media-4", "media-5"), keys)
    }

    @Test
    fun doesNotDuplicateLoadedKeysWhenVisibleOrderChanges() {
        val keys = appendVisibleImageLoadKeys(
            loadedKeys = listOf("media-2", "media-3", "media-4"),
            visibleKeys = listOf("media-4", "media-3", "media-5"),
        )

        assertEquals(listOf("media-2", "media-3", "media-4", "media-5"), keys)
    }
}

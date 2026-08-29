package me.paxton.yanamix.danmaku.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class DanmakuRenderCacheTest {

    @Test
    fun repeatedFramesReuseMeasuredLayoutForSameTextAndStyle() {
        val cache = DanmakuLayoutCache<Int>(maxEntries = 10)
        val style = DanmakuLayoutStyle(
            fontSizeBits = 24f.toRawBits(),
            fontId = null,
            bold = false,
        )
        var measurements = 0

        repeat(120) {
            assertEquals(
                42,
                cache.getOrPut(style, "same danmaku") {
                    measurements++
                    42
                },
            )
        }

        assertEquals(1, measurements)
    }

    @Test
    fun layoutAffectingStyleChangesCreateIndependentEntries() {
        val cache = DanmakuLayoutCache<Int>(maxEntries = 10)
        var measurements = 0
        val styles = listOf(
            DanmakuLayoutStyle(24f.toRawBits(), null, false),
            DanmakuLayoutStyle(30f.toRawBits(), null, false),
            DanmakuLayoutStyle(24f.toRawBits(), "custom-font", false),
            DanmakuLayoutStyle(24f.toRawBits(), null, true),
        )

        styles.forEachIndexed { index, style ->
            assertEquals(
                index,
                cache.getOrPut(style, "same danmaku") {
                    measurements++
                    index
                },
            )
        }

        assertEquals(styles.size, measurements)
    }

    @Test
    fun capacityClearMakesTheNextAccessMeasureAgain() {
        var clears = 0
        var measurements = 0
        val cache = DanmakuLayoutCache<Int>(
            maxEntries = 2,
            onCleared = { clears++ },
        )
        val style = DanmakuLayoutStyle(24f.toRawBits(), null, false)

        cache.getOrPut(style, "a") { measurements++; 1 }
        cache.getOrPut(style, "b") { measurements++; 2 }
        cache.getOrPut(style, "c") { measurements++; 3 }
        cache.getOrPut(style, "a") { measurements++; 4 }

        assertEquals(1, clears)
        assertEquals(4, measurements)
    }

}

package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MpvStatsOverlayTest {

    @Test
    fun template_isAsciiOnly_soBundledFontHasEveryGlyph() {
        // The bundled LGPL libmpv font lacks decorative glyphs (e.g. U+25A0); any non-ASCII char in the
        // template would render as a fallback/garbage ("io"-like). Property names and separators must
        // stay ASCII. (The ${property} VALUES at runtime may be non-ASCII; only the template is checked.)
        val nonAscii = MPV_STATS_OVERLAY_OSD_TEMPLATE.filter { it.code > 0x7F }
        assertTrue(nonAscii.isEmpty(), "stats template must be ASCII-only, found: $nonAscii")
    }

    @Test
    fun fontSize_fitsWithinThreeQuartersHeight() {
        // 720-unit OSD canvas, 3/4 budget = 540, line height factor 1.4.
        val lines = 31
        val size = statsOverlayFontSize(lines)
        assertTrue(size in 8..18, "font size $size out of clamp range")
        assertTrue(lines * size * 1.4f <= 720f * 0.75f + 0.5f, "block exceeds 3/4 canvas height")
    }

    @Test
    fun fontSize_shrinksAsLinesGrow() {
        assertTrue(statsOverlayFontSize(60) < statsOverlayFontSize(20))
    }

    @Test
    fun fontSize_clampsToMaxForFewLines() {
        assertEquals(18, statsOverlayFontSize(1))
        assertEquals(18, statsOverlayFontSize(0))
    }

    @Test
    fun fontSize_clampsToMinForManyLines() {
        assertEquals(8, statsOverlayFontSize(1000))
    }
}

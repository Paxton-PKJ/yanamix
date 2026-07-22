package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MpvStatsOverlayTest {

    @Test
    fun template_doesNotExpandSensitiveMediaIdentityProperties() {
        listOf(
            "filename",
            "media-title",
            "path",
            "stream-open-filename",
            "http-header-fields",
        ).forEach { property ->
            assertFalse(
                MPV_STATS_OVERLAY_OSD_TEMPLATE.contains("\${$property}"),
                "stats template must not expand sensitive property $property",
            )
        }
    }

    @Test
    fun template_isAsciiOnly_soBundledFontHasEveryGlyph() {
        // The bundled LGPL libmpv font lacks decorative glyphs (e.g. U+25A0); any non-ASCII char in the
        // template would render as a fallback/garbage ("io"-like). Property names and separators must
        // stay ASCII. (The ${property} VALUES at runtime may be non-ASCII; only the template is checked.)
        val nonAscii = MPV_STATS_OVERLAY_OSD_TEMPLATE.filter { it.code > 0x7F }
        assertTrue(nonAscii.isEmpty(), "stats template must be ASCII-only, found: $nonAscii")
    }

    @Test
    fun template_hasNoAssEscapeCodes_soNothingRendersAsLiteralGarbage() {
        // The ${osd-ass-cc}{\fs} route never applied in this LGPL build and left literal escape text at
        // the top; font size now goes through the native osd-font-size property. The template must carry
        // no ASS control codes.
        assertFalse(MPV_STATS_OVERLAY_OSD_TEMPLATE.contains("osd-ass-cc"), "template must not use osd-ass-cc")
        assertFalse(MPV_STATS_OVERLAY_OSD_TEMPLATE.contains("\\fs"), "template must not embed ASS \\fs")
    }

    @Test
    fun osdFontSize_isTheFittedSizeForTheTemplate() {
        assertTrue(statsOverlayOsdFontSize() in 8..18)
    }

    @Test
    fun fontSize_fitsWithinThreeQuartersHeight() {
        // 720-unit OSD canvas, 3/4 budget = 540, line height factor 1.1 (实测标定的 libass 真实行高).
        val lines = 31
        val size = statsOverlayFontSize(lines)
        assertTrue(size in 8..18, "font size $size out of clamp range")
        assertTrue(lines * size * 1.1f <= 720f * 0.75f + 0.5f, "block exceeds 3/4 canvas height")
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

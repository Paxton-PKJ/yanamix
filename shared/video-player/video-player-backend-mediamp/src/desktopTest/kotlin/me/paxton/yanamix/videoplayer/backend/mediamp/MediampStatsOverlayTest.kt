package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MediampStatsOverlayTest {
    @Test
    fun templateDoesNotExpandSensitiveMediaIdentityProperties() {
        listOf(
            "filename",
            "media-title",
            "path",
            "stream-open-filename",
            "http-header-fields",
        ).forEach { property ->
            assertFalse(
                MEDIAMP_STATS_OVERLAY_OSD_TEMPLATE.contains("\${$property}"),
                "stats template must not expand sensitive property $property",
            )
        }
    }

    @Test
    fun templateRetainsNonIdentityPlaybackDetails() {
        assertTrue(MEDIAMP_STATS_OVERLAY_OSD_TEMPLATE.contains("\${file-format}"))
        assertTrue(MEDIAMP_STATS_OVERLAY_OSD_TEMPLATE.contains("\${video-codec}"))
        assertTrue(MEDIAMP_STATS_OVERLAY_OSD_TEMPLATE.contains("\${audio-codec}"))
    }
}

package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerRenderPath
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

class MediampLoadSessionTest {
    @Test
    fun ordinalMapFollowsNumericStreamIndexOrder() {
        val map = listOf("3", "1", "7").datasourceToMpvOrdinalMap()
        assertEquals("1", map["1"])
        assertEquals("2", map["3"])
        assertEquals("3", map["7"])
    }

    @Test
    fun ordinalMapEmptyWhenIdsNotNumeric() {
        assertTrue(listOf("3", "abc").datasourceToMpvOrdinalMap().isEmpty())
    }

    @Test
    fun sessionSeparatesEmbeddedAndExternalSubtitles() {
        val embedded = PlayerSubtitleTrack(id = "4", language = "chi")
        val external = PlayerSubtitleTrack(
            id = "ext-1",
            language = "eng",
            url = "https://example.com/sub.ass",
            isExternal = true,
        )
        val source = PlayerMediaSource(
            id = "s1",
            uri = "https://example.com/v.mkv",
            tracks = PlayerTracks(subtitles = listOf(embedded, external)),
            selectedTracks = SelectedTrackState(subtitleTrackId = "4", sourceId = "s1"),
        )
        val media = PlayerMedia(id = "m1", sources = listOf(source))

        val session = buildMediampLoadSession(media, source, startPosition = null)

        assertEquals(listOf(external), session.externalSubtitles)
        // 单条内嵌字幕 → 序数 1；外挂字幕无序数（null 触发 sub-add 路径）。
        assertEquals("1", session.mpvSubtitleId("4"))
        assertNull(session.mpvSubtitleId("ext-1"))
        assertEquals("s1", session.selectedTracks.sourceId)
    }

    @Test
    fun windowsCapabilitiesDeclareComposeCanvasRenderPath() {
        val capabilities = mediampWindowsCapabilities()
        assertEquals(setOf(PlayerSurfaceHost.DesktopComposeCanvas), capabilities.surfaceCapabilities.supportedHosts)
        assertEquals(setOf(PlayerRenderPath.ComposeCanvas), capabilities.surfaceCapabilities.renderPaths)
        assertTrue(capabilities.supportsExternalSubtitles)
        assertTrue(capabilities.supportsStatsOverlay)
        assertTrue(capabilities.playbackProfile.network.supportsCustomHttpHeaders)
    }

    @Test
    fun statsOverlayFontSizeStaysWithinBounds() {
        assertEquals(18, mediampStatsOverlayFontSize(0))
        assertTrue(mediampStatsOverlayOsdFontSize() in 8..18)
    }
}

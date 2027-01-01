package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.PlayerAudioCodec
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaContainer
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerRenderPath
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoDecoder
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
    fun buildMediampLoadSessionMergesMediaLevelTracksAndClassifiesUrlSubtitlesAsExternal() {
        val sourceVideo = me.paxton.yanamix.videoplayer.api.PlayerVideoTrack(id = "0", width = 1920)
        val mediaVideoDuplicate = me.paxton.yanamix.videoplayer.api.PlayerVideoTrack(id = "0", width = 640)
        val mediaAudio = me.paxton.yanamix.videoplayer.api.PlayerAudioTrack(id = "2", language = "jpn")
        val mediaEmbeddedSub = PlayerSubtitleTrack(id = "4", language = "chi")
        val mediaUrlOnlyExternalSub = PlayerSubtitleTrack(
            id = "9",
            language = "eng",
            url = "https://example.com/sub.vtt",
            isExternal = false,
        )
        val source = PlayerMediaSource(
            id = "s1",
            uri = "https://example.com/v.mkv",
            delivery = me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery.Transcoded,
            tracks = PlayerTracks(video = listOf(sourceVideo)),
            selectedTracks = SelectedTrackState(videoTrackId = "0", audioTrackId = "2", sourceId = "s1"),
        )
        val media = PlayerMedia(
            id = "m1",
            sources = listOf(source),
            tracks = PlayerTracks(
                video = listOf(mediaVideoDuplicate),
                audio = listOf(mediaAudio),
                subtitles = listOf(mediaEmbeddedSub, mediaUrlOnlyExternalSub),
            ),
        )

        val session = buildMediampLoadSession(media, source, startPosition = null)

        assertEquals(listOf(sourceVideo), session.tracks.video)
        assertEquals(listOf(mediaAudio), session.tracks.audio)
        assertEquals(listOf("4", "9"), session.tracks.subtitles.map { it.id })
        assertEquals(listOf(mediaUrlOnlyExternalSub), session.externalSubtitles)
        assertEquals("1", session.mpvSubtitleId("4"))
        assertNull(session.mpvSubtitleId("9"))
        assertEquals(me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery.Transcoded, session.delivery)
        assertEquals(session.selectedTracks, session.negotiatedTracks)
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

    /**
     * MediaMP 0.3.0 的 runtime（FFmpeg 8 / avcodec-62）放宽了 decoder 白名单。能力申报必须与
     * runtime 实际启用的 decoder/demuxer 一致：多报会让 Emby direct play 后解码失败（0.2.0 时代
     * eac3 无声即此类），少报则白白转码。
     */
    @Test
    fun windowsCapabilitiesMatchThe030RuntimeWhitelist() {
        val profile = mediampWindowsCapabilities().playbackProfile

        // ac3/eac3/dca/truehd/vorbis/alac 在 0.3.0 起已启用。
        assertTrue(
            profile.audio.decoders.containsAll(
                setOf(
                    PlayerAudioCodec.Ac3,
                    PlayerAudioCodec.Eac3,
                    PlayerAudioCodec.Dts,
                    PlayerAudioCodec.TrueHd,
                    PlayerAudioCodec.Vorbis,
                    PlayerAudioCodec.Alac,
                ),
            ),
            "0.3.0 runtime enables ac3/eac3/dca/truehd/vorbis/alac; got ${profile.audio.decoders}",
        )
        // mpeg2video/vc1 同样已启用。
        assertTrue(
            profile.video.decoders.containsAll(setOf(PlayerVideoDecoder.Mpeg2, PlayerVideoDecoder.Vc1)),
            "0.3.0 runtime enables mpeg2video/vc1; got ${profile.video.decoders}",
        )
        // avi/asf demuxer 已启用；flv 仍未启用，不得申报。
        assertTrue(
            profile.containers.containsAll(setOf(PlayerMediaContainer.Avi, PlayerMediaContainer.Asf)),
            "0.3.0 runtime enables the avi/asf demuxers; got ${profile.containers}",
        )
        assertTrue(
            PlayerMediaContainer.Flv !in profile.containers,
            "the flv demuxer is still not enabled in the 0.3.0 runtime and must not be declared",
        )
    }

    @Test
    fun statsOverlayFontSizeStaysWithinBounds() {
        assertEquals(18, mediampStatsOverlayFontSize(0))
        assertTrue(mediampStatsOverlayOsdFontSize() in 8..18)
    }

    @Test
    fun buildMediampLoadSessionAcceptsValidRfc9110HeadersAndUserAgentRefererCommas() {
        val headers = mapOf(
            "User-Agent" to "Yanamix/1.0 (Windows NT 10.0), Desktop",
            "Referer" to "https://example.test/watch?tags=a,b",
            "X-Emby-Token" to "clean-token-123",
            "X-Custom-Header" to "safe-value",
        )
        val source = PlayerMediaSource(
            id = "s1",
            uri = "https://example.test/v.mkv",
            requiredHttpHeaders = headers,
        )
        val media = PlayerMedia(id = "m1", sources = listOf(source))

        val session = buildMediampLoadSession(media, source, startPosition = null)

        assertEquals(headers, session.httpHeaders)
    }

    @Test
    fun buildMediampLoadSessionRejectsCrLfNulColonNamesAndCommasInMpvHeadersWithoutLeakingValues() {
        val secret = "desktop-secret-token"
        val malformedCases = listOf(
            mapOf("X-Test" to "$secret\r\nX-Injected: marker"),
            mapOf("X-Test" to "$secret\rX-Injected: marker"),
            mapOf("X-Test" to "$secret\nX-Injected: marker"),
            mapOf("X-Null" to "$secret\u0000after"),
            mapOf("Bad:Name" to secret),
            mapOf("Bad:Name\r\nX-Name-Injected" to secret),
            mapOf("X-Comma" to "$secret,X-Comma-Injected: marker"),
            mapOf("Authorization" to "MediaBrowser Token=$secret, Client=Yanamix"),
            mapOf("user-agent" to "$secret,X-Comma-Injected: marker"),
            mapOf("referer" to "https://example.test/$secret,X-Comma-Injected: marker"),
        )

        for (headers in malformedCases) {
            val source = PlayerMediaSource(
                id = "s1",
                uri = "https://example.test/v.mkv",
                requiredHttpHeaders = headers,
            )
            val media = PlayerMedia(id = "m1", sources = listOf(source))
            val error = assertFailsWith<IllegalArgumentException> {
                buildMediampLoadSession(media, source, startPosition = null)
            }
            val message = error.message.orEmpty()
            assertFalse(message.contains(secret), "Raw header value must not appear in exception message")
            assertFalse(message.contains("X-Injected"))
            assertFalse(message.contains("X-Comma-Injected"))
            assertFalse(message.contains("X-Name-Injected"))
        }
    }
}

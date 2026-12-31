package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack

class MediampTrackResolutionTest {

    @Test
    fun mergeMediampTracksCombinesSourceAndMediaAndPrefersSourceOnDuplicateIds() {
        val source = PlayerMediaSource(
            id = "s1",
            uri = "https://example.test/video.mkv",
            tracks = PlayerTracks(
                video = listOf(PlayerVideoTrack(id = "v1", width = 1920)),
                audio = listOf(PlayerAudioTrack(id = "a1", language = "jpn")),
                subtitles = listOf(
                    PlayerSubtitleTrack(id = "sub1", language = "chi", url = "https://example.test/source.ass"),
                ),
            ),
        )
        val media = PlayerMedia(
            id = "m1",
            sources = listOf(source),
            tracks = PlayerTracks(
                video = listOf(PlayerVideoTrack(id = "v1", width = 1280), PlayerVideoTrack(id = "v2", width = 3840)),
                audio = listOf(PlayerAudioTrack(id = "a1", language = "eng"), PlayerAudioTrack(id = "a2", language = "eng")),
                subtitles = listOf(
                    PlayerSubtitleTrack(id = "sub1", language = "eng"),
                    PlayerSubtitleTrack(id = "sub2", language = "eng", url = "https://example.test/media.srt"),
                ),
            ),
        )

        val merged = mergeMediampTracks(media, source)

        assertEquals(listOf("v1", "v2"), merged.video.map { it.id })
        assertEquals(1920, merged.video.first().width)
        assertEquals(listOf("a1", "a2"), merged.audio.map { it.id })
        assertEquals("jpn", merged.audio.first().language)
        assertEquals(listOf("sub1", "sub2"), merged.subtitles.map { it.id })
        assertEquals("https://example.test/source.ass", merged.subtitles.first().url)
    }

    @Test
    fun isMediampExternalSubtitleMatchesFlagOrUrl() {
        assertFalse(PlayerSubtitleTrack(id = "embedded", isExternal = false, url = null).isMediampExternalSubtitle())
        assertTrue(PlayerSubtitleTrack(id = "flag-only", isExternal = true, url = null).isMediampExternalSubtitle())
        assertTrue(
            PlayerSubtitleTrack(
                id = "url-only",
                isExternal = false,
                url = "https://example.test/sub.srt",
            ).isMediampExternalSubtitle(),
        )
        assertTrue(
            PlayerSubtitleTrack(
                id = "both",
                isExternal = true,
                url = "https://example.test/sub.ass",
            ).isMediampExternalSubtitle(),
        )
    }

    @Test
    fun shouldRejectTranscodedTrackSwitchGuardsSingleGroupTranscodedStreams() {
        // Non-negotiated track on single-group transcoded stream must be rejected.
        assertTrue(
            shouldRejectTranscodedTrackSwitch(
                delivery = PlayerMediaDelivery.Transcoded,
                requestedTrackId = "a2",
                negotiatedTrackId = "a1",
                availableTrackCount = 2,
                nativeTrackCount = 1,
            ),
        )
        // Missing negotiated identity with multiple available tracks must not guess.
        assertTrue(
            shouldRejectTranscodedTrackSwitch(
                delivery = PlayerMediaDelivery.Transcoded,
                requestedTrackId = "a1",
                negotiatedTrackId = null,
                availableTrackCount = 2,
                nativeTrackCount = 1,
            ),
        )
        // Selecting the already-negotiated track is allowed.
        assertFalse(
            shouldRejectTranscodedTrackSwitch(
                delivery = PlayerMediaDelivery.Transcoded,
                requestedTrackId = "a1",
                negotiatedTrackId = "a1",
                availableTrackCount = 2,
                nativeTrackCount = 1,
            ),
        )
        // Single available track with no explicit negotiated ID is unambiguous and allowed.
        assertFalse(
            shouldRejectTranscodedTrackSwitch(
                delivery = PlayerMediaDelivery.Transcoded,
                requestedTrackId = "a1",
                negotiatedTrackId = null,
                availableTrackCount = 1,
                nativeTrackCount = 1,
            ),
        )
        // Multi-group transcoded streams allow local switching.
        assertFalse(
            shouldRejectTranscodedTrackSwitch(
                delivery = PlayerMediaDelivery.Transcoded,
                requestedTrackId = "a2",
                negotiatedTrackId = "a1",
                availableTrackCount = 2,
                nativeTrackCount = 2,
            ),
        )
        // Direct / Remuxed streams are not guarded.
        assertFalse(
            shouldRejectTranscodedTrackSwitch(
                delivery = PlayerMediaDelivery.Direct,
                requestedTrackId = "a2",
                negotiatedTrackId = "a1",
                availableTrackCount = 2,
                nativeTrackCount = 1,
            ),
        )
    }
}

package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

class AndroidMediampUrlSecurityTest {
    @Test
    fun mediaDataExcludesUnsafeAndCrossOriginSubtitlesAndRejectsMalformedHeaders() {
        val tracks = PlayerTracks(
            subtitles = listOf(
                PlayerSubtitleTrack("1", codec = "srt", url = "https://emby.example.test/sub.srt", isExternal = true),
                PlayerSubtitleTrack("2", codec = "srt", url = "https://external-sub.invalid/sub.srt", isExternal = true),
                PlayerSubtitleTrack("3", codec = "srt", url = "http://127.0.0.1:9999/sub.srt", isExternal = true),
                PlayerSubtitleTrack("4", codec = "srt", url = "http://192.168.1.50/sub.srt", isExternal = true),
                PlayerSubtitleTrack("5", codec = "srt", url = "file:///etc/passwd", isExternal = true),
                PlayerSubtitleTrack("6", codec = "srt", url = "data://text/plain,hello", isExternal = true),
                PlayerSubtitleTrack("7", codec = "srt", url = "ftp://emby.example.test/sub.srt", isExternal = true),
                PlayerSubtitleTrack("8", codec = "srt", url = "//evil.test/sub.srt", isExternal = true),
                PlayerSubtitleTrack("9", codec = "srt", url = "https://user:pass@emby.example.test/sub.srt", isExternal = true),
            ),
        )
        val source = PlayerMediaSource(
            id = "src-1",
            uri = "https://emby.example.test/Videos/1/stream.mp4",
            delivery = PlayerMediaDelivery.Direct,
            tracks = tracks,
            requiredHttpHeaders = mapOf(
                "X-Emby-Token" to "ok-token",
            ),
        )

        val mapping = AndroidMediampTrackMapping(source, tracks)
        val data = mapping.mediaData()

        assertEquals("https://emby.example.test/Videos/1/stream.mp4", data.uri)
        assertEquals(mapOf("X-Emby-Token" to "ok-token"), data.headers)
        assertEquals(listOf("https://emby.example.test/sub.srt"), data.extraFiles.subtitles.map { it.uri })

        val resolution = mapping.resolve(
            tracks = tracks,
            selected = SelectedTrackState(subtitleTrackId = "2"),
            groups = emptyList(),
        )
        assertEquals(
            AndroidMediampTrackProblem.InvalidSubtitleUri,
            (resolution as AndroidMediampTrackResolution.Failure).issue.problem,
        )

        val badHeaderMaps = listOf(
            mapOf("X-Emby-Token" to "ok-token", "X-Injected" to "bad\r\nHeader: evil"),
            mapOf("Bad Name" to "value"),
        )
        badHeaderMaps.forEach { badHeaders ->
            assertFailsWith<IllegalArgumentException> {
                AndroidMediampTrackMapping(source.copy(requiredHttpHeaders = badHeaders), tracks).mediaData()
            }
        }
    }

    @Test
    fun mediaDataRejectsInvalidSourceUrisBeforeExoPlayerSetMediaData() {
        val invalidUris = listOf(
            "",
            "file:///etc/passwd",
            "data://text/plain,abc",
            "ftp://emby.example.test/video.mkv",
            "//evil.example.test/video.mkv",
            "https://user:pass@emby.example.test/video.mkv",
            "https://emby.example.test/video.mkv\r\nX-Injected: 1",
        )

        invalidUris.forEach { uri ->
            val tracks = PlayerTracks()
            val source = PlayerMediaSource(
                id = "src-bad",
                uri = uri,
                delivery = PlayerMediaDelivery.Direct,
                tracks = tracks,
            )
            assertFailsWith<IllegalArgumentException>("Expected rejection for source URI: $uri") {
                AndroidMediampTrackMapping(source, tracks).mediaData()
            }
        }
    }
}

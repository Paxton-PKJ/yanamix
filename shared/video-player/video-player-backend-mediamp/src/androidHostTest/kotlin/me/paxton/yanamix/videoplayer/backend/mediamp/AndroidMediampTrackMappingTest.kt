package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

/** These exercise the production mapping and MediaMP data objects, never Android stub methods. */
class AndroidMediampTrackMappingTest {
    @Test
    fun mediaDataPreservesAuthenticationAndSubtitleMetadata() {
        val headers = mutableMapOf("Authorization" to "Bearer fixture", "User-Agent" to "Yanamix")
        val tracks = PlayerTracks(
            subtitles = listOf(
                PlayerSubtitleTrack("5", codec = "ass", language = "zho", displayName = "Chinese", url = "https://fixture/sub.ass"),
                PlayerSubtitleTrack("9", codec = "srt", language = "eng", title = "English", url = "https://fixture/sub.srt", isExternal = true),
            ),
        )
        val source = source(tracks).copy(requiredHttpHeaders = headers)
        val data = AndroidMediampTrackMapping(source, tracks).mediaData()
        assertEquals(source.uri, data.uri)
        assertEquals(headers, data.headers)
        headers["Authorization"] = "changed"
        assertEquals("Bearer fixture", data.headers["Authorization"])
        assertEquals(listOf("https://fixture/sub.ass", "https://fixture/sub.srt"), data.extraFiles.subtitles.map { it.uri })
        assertEquals(listOf("text/x-ssa", "application/x-subrip"), data.extraFiles.subtitles.map { it.mimeType })
        assertEquals(listOf("zho", "eng"), data.extraFiles.subtitles.map { it.language })
        assertEquals(listOf("Chinese", "English"), data.extraFiles.subtitles.map { it.label })
    }

    @Test
    fun deliveredSubtitleExtensionWinsOriginalCodecAndIgnoresQuery() {
        val track = PlayerSubtitleTrack("7", codec = "pgs", url = "https://fixture/subtitle.SRT?api_key=fixture#fragment")
        assertEquals("application/x-subrip", androidMediampSubtitleMimeType(track))
        assertEquals("text/vtt", androidMediampSubtitleMimeType(track.copy(url = "https://fixture/stream", codec = "webvtt")))
        assertEquals("application/ttml+xml", androidMediampSubtitleMimeType(track.copy(url = "https://fixture/sub.dfxp")))
        assertNull(androidMediampSubtitleMimeType(track.copy(url = "https://fixture/sub.sup", codec = "pgs")))
    }

    @Test
    fun sparseEmbyIdsMapByTypeOrdinalWithoutTrustingNativeFormatIds() {
        val tracks = PlayerTracks(
            video = listOf(PlayerVideoTrack("10"), PlayerVideoTrack("0")),
            audio = listOf(PlayerAudioTrack("9"), PlayerAudioTrack("2")),
            subtitles = listOf(PlayerSubtitleTrack("12"), PlayerSubtitleTrack("4")),
        )
        val groups = listOf(
            group(0, "video-a", AndroidMediampTrackKind.Video),
            group(1, "video-b", AndroidMediampTrackKind.Video),
            group(2, "audio-a", AndroidMediampTrackKind.Audio).copy(formatIds = listOf("9")),
            group(3, "audio-b", AndroidMediampTrackKind.Audio).copy(formatIds = listOf("2")),
            group(4, "sub-a", AndroidMediampTrackKind.Subtitle),
            group(5, "sub-b", AndroidMediampTrackKind.Subtitle),
        )
        val selected = SelectedTrackState(videoTrackId = "10", audioTrackId = "9", subtitleTrackId = "4")
        val plan = success(AndroidMediampTrackMapping(source(tracks), tracks).resolve(tracks, selected, groups))
        assertEquals(1, plan.video?.index)
        assertEquals(3, plan.audio?.index)
        assertEquals(4, plan.subtitle?.index)
    }

    @Test
    fun duplicateExternalLabelsCannotRedirectSelectionOrShiftEmbeddedOrdinals() {
        val tracks = PlayerTracks(
            audio = listOf(PlayerAudioTrack("1")),
            subtitles = listOf(
                PlayerSubtitleTrack("4"),
                PlayerSubtitleTrack("6", codec = "srt", displayName = "Same", url = "https://fixture/a.srt"),
                PlayerSubtitleTrack("8", codec = "srt", displayName = "Same", url = "https://fixture/b.srt"),
            ),
        )
        val mapping = AndroidMediampTrackMapping(source(tracks), tracks)
        assertEquals(listOf("Same", "Same"), mapping.mediaData().extraFiles.subtitles.map { it.label })
        val groups = listOf(
            group(0, "2:0", AndroidMediampTrackKind.Subtitle),
            group(1, "0:embedded", AndroidMediampTrackKind.Subtitle),
            group(2, "1:0", AndroidMediampTrackKind.Subtitle),
            group(3, "0:audio", AndroidMediampTrackKind.Audio),
        )
        val external = success(mapping.resolve(tracks, SelectedTrackState(audioTrackId = "1", subtitleTrackId = "8"), groups))
        assertEquals(0, external.subtitle?.index)
        assertEquals(3, external.audio?.index)
        val embedded = success(mapping.resolve(tracks, SelectedTrackState(subtitleTrackId = "4"), groups))
        assertEquals(1, embedded.subtitle?.index)
    }

    @Test
    fun unsupportedSidecarDoesNotConsumeMergingSourceIndex() {
        val tracks = PlayerTracks(subtitles = listOf(
            PlayerSubtitleTrack("3", codec = "pgs", url = "https://fixture/sub.sup"),
            PlayerSubtitleTrack("9", codec = "vtt", url = "https://fixture/sub.vtt"),
        ))
        val mapping = AndroidMediampTrackMapping(source(tracks), tracks)
        assertEquals(listOf("https://fixture/sub.vtt"), mapping.mediaData().extraFiles.subtitles.map { it.uri })
        val groups = listOf(group(0, "1:0", AndroidMediampTrackKind.Subtitle))
        assertEquals(0, success(mapping.resolve(tracks, SelectedTrackState(subtitleTrackId = "9"), groups)).subtitle?.index)
        assertProblem(AndroidMediampTrackProblem.UnsupportedSubtitleFormat,
            mapping.resolve(tracks, SelectedTrackState(subtitleTrackId = "3"), groups))
    }

    @Test
    fun externalWithoutUriFailsExplicitlyInsteadOfSelectingAnEmbeddedTrack() {
        val tracks = PlayerTracks(subtitles = listOf(PlayerSubtitleTrack("4", codec = "srt", isExternal = true)))
        val mapping = AndroidMediampTrackMapping(source(tracks), tracks)
        assertEquals(emptyList(), mapping.mediaData().extraFiles.subtitles)
        assertProblem(AndroidMediampTrackProblem.MissingSubtitleUri,
            mapping.resolve(tracks, SelectedTrackState(subtitleTrackId = "4"), listOf(group(0, "embedded", AndroidMediampTrackKind.Subtitle))))
    }

    @Test
    fun transcodedSingleAudioAcceptsOnlyNegotiatedOriginalTrack() {
        val tracks = PlayerTracks(audio = listOf(PlayerAudioTrack("2"), PlayerAudioTrack("17")))
        val source = source(tracks).copy(
            delivery = PlayerMediaDelivery.Transcoded,
            selectedTracks = SelectedTrackState(audioTrackId = "17", sourceId = "source"),
        )
        val mapping = AndroidMediampTrackMapping(source, tracks)
        val groups = listOf(group(0, "stream-audio", AndroidMediampTrackKind.Audio))
        assertEquals(0, success(mapping.resolve(tracks, source.selectedTracks, groups)).audio?.index)
        assertProblem(AndroidMediampTrackProblem.TranscodedTrackChange,
            mapping.resolve(tracks, source.selectedTracks.copy(audioTrackId = "2"), groups))
    }

    @Test
    fun transcodedSingleAudioWithoutNegotiatedIdentityDoesNotGuess() {
        val tracks = PlayerTracks(audio = listOf(PlayerAudioTrack("2"), PlayerAudioTrack("17")))
        val mapping = AndroidMediampTrackMapping(source(tracks).copy(delivery = PlayerMediaDelivery.Transcoded), tracks)
        assertProblem(AndroidMediampTrackProblem.TranscodedTrackChange,
            mapping.resolve(tracks, SelectedTrackState(audioTrackId = "2"), listOf(group(0, "audio", AndroidMediampTrackKind.Audio))))
    }

    @Test
    fun differentTrackCountsNeverGuessAnOrdinal() {
        val tracks = PlayerTracks(audio = listOf(PlayerAudioTrack("2"), PlayerAudioTrack("17")))
        val mapping = AndroidMediampTrackMapping(source(tracks), tracks)
        assertProblem(AndroidMediampTrackProblem.AmbiguousTrackMapping,
            mapping.resolve(tracks, SelectedTrackState(audioTrackId = "2"), listOf(group(0, "audio", AndroidMediampTrackKind.Audio))))
    }

    @Test
    fun unsupportedNativeGroupFailsAndAdaptiveGroupKeepsSupportedRepresentations() {
        val tracks = PlayerTracks(video = listOf(PlayerVideoTrack("0")))
        val mapping = AndroidMediampTrackMapping(source(tracks), tracks)
        val selected = SelectedTrackState(videoTrackId = "0")
        assertProblem(AndroidMediampTrackProblem.UnsupportedNativeTrack,
            mapping.resolve(tracks, selected, listOf(group(0, "video", AndroidMediampTrackKind.Video).copy(supportedTrackIndices = emptyList()))))
        val plan = success(mapping.resolve(tracks, selected,
            listOf(group(0, "video", AndroidMediampTrackKind.Video).copy(supportedTrackIndices = listOf(0, 2)))))
        assertEquals(listOf(0, 2), plan.video?.supportedTrackIndices)
    }

    @Test
    fun nonNumericProviderIdsRequireUniqueNativeIdentity() {
        val tracks = PlayerTracks(audio = listOf(PlayerAudioTrack("japanese"), PlayerAudioTrack("english")))
        val mapping = AndroidMediampTrackMapping(source(tracks), tracks)
        val groups = listOf(
            group(0, "english", AndroidMediampTrackKind.Audio),
            group(1, "japanese", AndroidMediampTrackKind.Audio),
        )
        assertEquals(1, success(mapping.resolve(tracks, SelectedTrackState(audioTrackId = "japanese"), groups)).audio?.index)
        assertProblem(AndroidMediampTrackProblem.AmbiguousTrackMapping,
            mapping.resolve(tracks, SelectedTrackState(audioTrackId = "japanese"), groups + groups.last().copy(index = 2)))
    }

    @Test
    fun subtitleNullIsExplicitOffAndVideoAudioNullStayAutomatic() {
        val tracks = PlayerTracks(subtitles = listOf(PlayerSubtitleTrack("4", isDefault = true, isForced = true)))
        val plan = success(AndroidMediampTrackMapping(source(tracks), tracks).resolve(tracks, SelectedTrackState(), emptyList()))
        assertNull(plan.video)
        assertNull(plan.audio)
        assertNull(plan.subtitle)
    }

    @Test
    fun missingSelectionAndDifferentSourceAreReported() {
        val tracks = PlayerTracks(audio = listOf(PlayerAudioTrack("2")))
        val mapping = AndroidMediampTrackMapping(source(tracks), tracks)
        assertProblem(AndroidMediampTrackProblem.MissingTrack,
            mapping.resolve(tracks, SelectedTrackState(audioTrackId = "99"), emptyList()))
        assertProblem(AndroidMediampTrackProblem.MissingNativeTrack,
            mapping.resolve(tracks, SelectedTrackState(audioTrackId = "2"), emptyList()))
        assertProblem(AndroidMediampTrackProblem.DifferentSource,
            mapping.resolve(tracks, SelectedTrackState(sourceId = "other"), emptyList()))
    }

    @Test
    fun newSessionDoesNotInheritExternalAttachments() {
        val firstTracks = PlayerTracks(subtitles = listOf(PlayerSubtitleTrack("4", codec = "srt", url = "https://fixture/first.srt")))
        val first = AndroidMediampTrackMapping(source(firstTracks), firstTracks)
        assertEquals(1, first.mediaData().extraFiles.subtitles.size)
        val nextTracks = PlayerTracks(subtitles = listOf(PlayerSubtitleTrack("4")))
        val next = AndroidMediampTrackMapping(source(nextTracks).copy(id = "next"), nextTracks)
        assertEquals(emptyList(), next.mediaData().extraFiles.subtitles)
        assertEquals(0, success(next.resolve(nextTracks, SelectedTrackState(subtitleTrackId = "4", sourceId = "next"),
            listOf(group(0, "embedded", AndroidMediampTrackKind.Subtitle)))).subtitle?.index)
    }

    @Test
    fun mediaDataAcceptsValidCustomRfc9110HeadersIncludingCommas() {
        val headers = mapOf(
            "Authorization" to "MediaBrowser Token=fixture-token, Client=Yanamix",
            "X-Custom-Header" to "a, b",
            "User-Agent" to "Yanamix/1.0",
        )
        val tracks = PlayerTracks()
        val data = AndroidMediampTrackMapping(source(tracks).copy(requiredHttpHeaders = headers), tracks).mediaData()
        assertEquals(headers, data.headers)
    }

    @Test
    fun mediaDataRejectsCrLfNulControlAndColonBearingHeadersWithoutLeakingValues() {
        val secret = "android-secret-token"
        val malformedCases = listOf(
            mapOf("X-Test" to "$secret\r\nX-Injected: marker"),
            mapOf("X-Test" to "$secret\rX-Injected: marker"),
            mapOf("X-Test" to "$secret\nX-Injected: marker"),
            mapOf("X-Null" to "$secret\u0000after"),
            mapOf("X-Ctrl" to "$secret\u0007bell"),
            mapOf("Bad:Name" to secret),
            mapOf("Bad:Name\r\nX-Name-Injected" to secret),
            mapOf("" to secret),
        )
        val tracks = PlayerTracks()
        for (headers in malformedCases) {
            val mapping = AndroidMediampTrackMapping(source(tracks).copy(requiredHttpHeaders = headers), tracks)
            val error = assertFailsWith<IllegalArgumentException> {
                mapping.mediaData()
            }
            val message = error.message.orEmpty()
            assertFalse(message.contains(secret), "Raw header value must not appear in exception message")
            assertFalse(message.contains("X-Injected"))
            assertFalse(message.contains("X-Name-Injected"))
        }
    }

    private fun source(tracks: PlayerTracks) = PlayerMediaSource(
        id = "source",
        uri = "https://fixture/video.mkv",
        delivery = PlayerMediaDelivery.Direct,
        tracks = tracks,
    )

    private fun group(index: Int, id: String, kind: AndroidMediampTrackKind) = AndroidMediampTrackGroup(
        index = index,
        id = id,
        kind = kind,
        supportedTrackIndices = listOf(0),
    )

    private fun success(resolution: AndroidMediampTrackResolution) =
        assertIs<AndroidMediampTrackResolution.Success>(resolution).plan

    private fun assertProblem(problem: AndroidMediampTrackProblem, resolution: AndroidMediampTrackResolution) {
        assertEquals(problem, assertIs<AndroidMediampTrackResolution.Failure>(resolution).issue.problem)
    }
}

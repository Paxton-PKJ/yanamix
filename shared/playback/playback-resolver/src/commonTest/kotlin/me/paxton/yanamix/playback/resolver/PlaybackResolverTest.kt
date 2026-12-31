package me.paxton.yanamix.playback.resolver

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.datasource.api.DatasourceSubtitleTrack
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.playback.testing.datasourcePlaybackFixture
import me.paxton.yanamix.playback.testing.directPlaybackSourceFixture
import me.paxton.yanamix.playback.testing.fakePlayerCapabilities
import me.paxton.yanamix.playback.testing.transcodePlaybackSourceFixture
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery

class PlaybackResolverTest {
    private val resolver = DefaultPlaybackResolver()

    @Test
    fun directSourceMapsToPlayerMedia() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(sources = listOf(directPlaybackSourceFixture())),
            capabilities = fakePlayerCapabilities(),
        )

        val media = assertIs<DomainResult.Success<PlayerMedia>>(result).value
        val source = media.sources.single()
        assertEquals("media-1", media.id)
        assertEquals(120.minutes, media.duration)
        assertEquals("direct-1", source.id)
        assertEquals(PlayerMediaDelivery.Direct, source.delivery)
        assertEquals("https://media.example.invalid/direct.mp4", source.uri)
        assertEquals("mp4", source.container)
        assertEquals("h264", source.tracks.video.single().codec)
        assertEquals(1920, source.tracks.video.single().width)
        assertEquals("1080p H.264", source.tracks.video.single().displayName)
        assertEquals(2, source.tracks.audio.size)
        assertEquals("Japanese", source.tracks.audio.first().displayName)
        assertEquals("Chinese", source.tracks.subtitles.single().displayName)
    }

    @Test
    fun transcodeSourceMapsToPlayerMediaAndPreservesSourceIdentity() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(sources = listOf(transcodePlaybackSourceFixture())),
            capabilities = fakePlayerCapabilities(),
        )

        val source = assertIs<DomainResult.Success<PlayerMedia>>(result).value.sources.single()
        assertEquals("transcode-1", source.id)
        assertEquals(PlayerMediaDelivery.Transcoded, source.delivery)
        assertEquals("https://media.example.invalid/transcode.m3u8", source.uri)
        assertEquals("m3u8", source.container)
    }

    @Test
    fun requiredHttpHeadersArePreservedOnPlayerMediaSource() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(
                sources = listOf(
                    directPlaybackSourceFixture(
                        requiredHttpHeaders = mapOf(
                            "Authorization" to "MediaBrowser Token=test-token",
                            "X-Required" to "true",
                        ),
                    )
                ),
            ),
            capabilities = fakePlayerCapabilities(),
        )

        val source = assertIs<DomainResult.Success<PlayerMedia>>(result).value.sources.single()
        assertEquals(
            mapOf(
                "Authorization" to "MediaBrowser Token=test-token",
                "X-Required" to "true",
            ),
            source.requiredHttpHeaders,
        )
    }

    @Test
    fun audioSubtitleAndVideoTracksKeepCommonFields() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(sources = listOf(directPlaybackSourceFixture())),
            capabilities = fakePlayerCapabilities(),
        )

        val tracks = assertIs<DomainResult.Success<PlayerMedia>>(result).value.tracks
        assertEquals("video-1", tracks.video.single().id)
        assertEquals("h264", tracks.video.single().codec)
        assertEquals("und", tracks.video.single().language)
        assertEquals(1920, tracks.video.single().width)
        assertEquals(1080, tracks.video.single().height)
        assertEquals("1080p H.264", tracks.video.single().displayName)
        assertEquals(2, tracks.audio.size)
        assertEquals("audio-1", tracks.audio.first().id)
        assertEquals("aac", tracks.audio.first().codec)
        assertEquals("jpn", tracks.audio.first().language)
        assertEquals("subtitle-1", tracks.subtitles.single().id)
        assertEquals("srt", tracks.subtitles.single().codec)
        assertEquals("zho", tracks.subtitles.single().language)
        assertEquals(false, tracks.subtitles.single().isExternal)
    }

    @Test
    fun preferenceChoosesSourceAndDefaultAudioTrackWhenCapabilitiesAllowSelection() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(
                sources = listOf(
                    directPlaybackSourceFixture(id = "direct-1"),
                    transcodePlaybackSourceFixture(id = "transcode-1"),
                ),
            ),
            preference = PlaybackPreference(
                preferredSourceId = "transcode-1",
                preferredAudioLanguage = "eng",
                preferredSubtitleLanguage = "eng",
            ),
            capabilities = fakePlayerCapabilities(),
        )

        val media = assertIs<DomainResult.Success<PlayerMedia>>(result).value
        assertEquals("transcode-1", media.sources.first().id)
        assertEquals("eng", media.sources.first().tracks.audio.first().language)
        assertEquals(true, media.sources.first().tracks.audio.first().isDefault)
        assertEquals("audio-transcode-1", media.sources.first().selectedTracks.audioTrackId)
        assertEquals("subtitle-transcode", media.sources.first().selectedTracks.subtitleTrackId)
    }

    @Test
    fun languageAliasesMatchSystemLanguageTags() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(sources = listOf(directPlaybackSourceFixture())),
            preference = PlaybackPreference(preferredSubtitleLanguage = "zh-CN"),
            capabilities = fakePlayerCapabilities(),
        )

        val source = assertIs<DomainResult.Success<PlayerMedia>>(result).value.sources.single()
        assertEquals("subtitle-1", source.selectedTracks.subtitleTrackId)
    }

    @Test
    fun preferenceWithoutMatchingSubtitleKeepsSubtitleSelectionOff() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(sources = listOf(directPlaybackSourceFixture())),
            preference = PlaybackPreference(preferredSubtitleLanguage = "rus"),
            capabilities = fakePlayerCapabilities(),
        )

        val source = assertIs<DomainResult.Success<PlayerMedia>>(result).value.sources.single()
        assertEquals(null, source.selectedTracks.subtitleTrackId)
    }

    @Test
    fun preferenceWithoutMatchingTracksUsesDefaultMarkedTracks() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(
                sources = listOf(
                    directPlaybackSourceFixture(
                        audioTracks = listOf(
                            me.paxton.yanamix.datasource.api.DatasourceAudioTrack(
                                id = "audio-jpn",
                                codec = "aac",
                                language = "jpn",
                                displayName = "Japanese",
                            ),
                            me.paxton.yanamix.datasource.api.DatasourceAudioTrack(
                                id = "audio-eng-default",
                                codec = "aac",
                                language = "eng",
                                displayName = "English",
                                isDefault = true,
                            ),
                        ),
                        subtitleTracks = listOf(
                            DatasourceSubtitleTrack(
                                id = "subtitle-jpn",
                                codec = "srt",
                                language = "jpn",
                                displayName = "Japanese",
                                external = false,
                            ),
                            DatasourceSubtitleTrack(
                                id = "subtitle-eng-default",
                                codec = "srt",
                                language = "eng",
                                displayName = "English",
                                external = false,
                                isDefault = true,
                            ),
                        ),
                    )
                ),
            ),
            preference = PlaybackPreference(
                preferredAudioLanguage = "rus",
                preferredSubtitleLanguage = "rus",
            ),
            capabilities = fakePlayerCapabilities(),
        )

        val source = assertIs<DomainResult.Success<PlayerMedia>>(result).value.sources.single()
        assertEquals("audio-eng-default", source.selectedTracks.audioTrackId)
        assertEquals("subtitle-eng-default", source.selectedTracks.subtitleTrackId)
    }

    @Test
    fun capabilitiesWithoutExternalSubtitleSupportPreferEmbeddedSubtitlesFirst() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(
                sources = listOf(
                    directPlaybackSourceFixture(
                        subtitleTracks = listOf(
                            DatasourceSubtitleTrack(
                                "external-subtitle",
                                "srt",
                                "eng",
                                "English External",
                                url = "https://example.test/subtitles/english.srt",
                                external = true,
                            ),
                            DatasourceSubtitleTrack("embedded-subtitle", "srt", "zho", "Chinese Embedded", external = false),
                        ),
                    )
                ),
            ),
            preference = PlaybackPreference(preferredSubtitleLanguage = "eng"),
            capabilities = fakePlayerCapabilities(supportsExternalSubtitles = false),
        )

        val media = assertIs<DomainResult.Success<PlayerMedia>>(result).value
        val subtitles = media.tracks.subtitles
        assertEquals("embedded-subtitle", subtitles.first().id)
        assertEquals("external-subtitle", subtitles.last().id)
        assertEquals("https://example.test/subtitles/english.srt", subtitles.last().url)
        assertEquals(null, media.sources.single().selectedTracks.subtitleTrackId)
    }

    @Test
    fun emptySourceListReturnsResolverFailure() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(sources = emptyList()),
            capabilities = fakePlayerCapabilities(),
        )

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ResolverFailure>(failure.error)
    }

    @Test
    fun userSelectionOverridesLanguagePreferenceAndDefaultTracks() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(sources = listOf(directPlaybackSourceFixture())),
            preference = PlaybackPreference(
                preferredAudioLanguage = "eng",
                preferredSubtitleLanguage = "zho",
            ),
            capabilities = fakePlayerCapabilities(),
            userSelection = UserTrackSelection(
                videoTrackId = "video-1",
                audioTrackId = "audio-1",
                subtitleTrackId = "subtitle-1",
            ),
        )

        val source = assertIs<DomainResult.Success<PlayerMedia>>(result).value.sources.single()
        assertEquals("video-1", source.selectedTracks.videoTrackId)
        assertEquals("audio-1", source.selectedTracks.audioTrackId)
        assertEquals("subtitle-1", source.selectedTracks.subtitleTrackId)
    }

    @Test
    fun userSelectionWithNullSubtitlePreservesSubtitlesOff() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(sources = listOf(directPlaybackSourceFixture())),
            preference = PlaybackPreference(preferredSubtitleLanguage = "zho"),
            capabilities = fakePlayerCapabilities(),
            userSelection = UserTrackSelection(audioTrackId = "audio-1", subtitleTrackId = null),
        )

        val source = assertIs<DomainResult.Success<PlayerMedia>>(result).value.sources.single()
        assertEquals("audio-1", source.selectedTracks.audioTrackId)
        assertEquals(null, source.selectedTracks.subtitleTrackId)
    }

    @Test
    fun nullUserSelectionFallsBackToLanguagePreferenceThenDefault() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(sources = listOf(directPlaybackSourceFixture())),
            preference = PlaybackPreference(preferredAudioLanguage = "eng"),
            capabilities = fakePlayerCapabilities(),
            userSelection = null,
        )

        val source = assertIs<DomainResult.Success<PlayerMedia>>(result).value.sources.single()
        // "eng" matches audio-2; subtitle has no eng so falls back to default-marked (none) → null.
        assertEquals("audio-2", source.selectedTracks.audioTrackId)
    }

    @Test
    fun rejectsMalformedRequiredHttpHeadersWithoutLeakingValues() {
        val secret = "resolver-secret-token"
        val malformedCases = listOf(
            mapOf("X-Test" to "$secret\r\nX-Injected: marker"),
            mapOf("X-Test" to "$secret\rX-Injected: marker"),
            mapOf("X-Test" to "$secret\nX-Injected: marker"),
            mapOf("X-Null" to "$secret\u0000after"),
            mapOf("X-Ctrl" to "$secret\u001Fctrl"),
            mapOf("Bad:Name" to secret),
            mapOf("Bad:Name\r\nX-Name-Injected" to secret),
            mapOf("" to secret),
        )

        for (headers in malformedCases) {
            val result = resolver.resolve(
                playback = datasourcePlaybackFixture(
                    sources = listOf(directPlaybackSourceFixture(requiredHttpHeaders = headers)),
                ),
                capabilities = fakePlayerCapabilities(),
            )
            val failure = assertIs<DomainResult.Failure>(result)
            val error = assertIs<PlaybackError.ResolverFailure>(failure.error)
            assertFalse(error.message.contains(secret), "Raw header value must not appear in failure message")
            assertFalse(error.message.contains("X-Injected"))
            assertFalse(error.message.contains("X-Name-Injected"))
        }
    }

    @Test
    fun preservesValidCustomRfc9110HeadersIncludingCommas() {
        val headers = mapOf(
            "X-Reverse-Proxy_Auth" to "token-1, token-2",
            "User-Agent" to "Yanamix/1.0 (Linux; Android 14)",
        )
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(
                sources = listOf(directPlaybackSourceFixture(requiredHttpHeaders = headers)),
            ),
            capabilities = fakePlayerCapabilities(),
        )

        val source = assertIs<DomainResult.Success<PlayerMedia>>(result).value.sources.single()
        assertEquals(headers, source.requiredHttpHeaders)
    }
}

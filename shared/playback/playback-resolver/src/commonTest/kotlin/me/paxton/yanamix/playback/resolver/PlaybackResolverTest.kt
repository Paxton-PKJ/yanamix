package me.paxton.yanamix.playback.resolver

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.datasource.api.DatasourceAudioTrack
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackSource
import me.paxton.yanamix.datasource.api.DatasourceSubtitleTrack
import me.paxton.yanamix.datasource.api.DatasourceVideoTrack
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery

class PlaybackResolverTest {
    private val resolver = DefaultPlaybackResolver()

    @Test
    fun directSourceMapsToPlayerMedia() {
        val result = resolver.resolve(
            playback = playback(sources = listOf(directSource())),
            capabilities = fullCapabilities(),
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
        assertEquals(2, source.tracks.audio.size)
        assertEquals("Japanese", source.tracks.audio.first().displayName)
        assertEquals("Chinese", source.tracks.subtitles.single().displayName)
    }

    @Test
    fun transcodeSourceMapsToPlayerMediaAndPreservesSourceIdentity() {
        val result = resolver.resolve(
            playback = playback(sources = listOf(transcodeSource())),
            capabilities = fullCapabilities(),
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
            playback = playback(
                sources = listOf(
                    directSource(
                        requiredHttpHeaders = mapOf(
                            "Authorization" to "MediaBrowser Token=test-token",
                            "X-Required" to "true",
                        ),
                    )
                ),
            ),
            capabilities = fullCapabilities(),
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
            playback = playback(sources = listOf(directSource())),
            capabilities = fullCapabilities(),
        )

        val tracks = assertIs<DomainResult.Success<PlayerMedia>>(result).value.tracks
        assertEquals("video-1", tracks.video.single().id)
        assertEquals("h264", tracks.video.single().codec)
        assertEquals("und", tracks.video.single().language)
        assertEquals(1920, tracks.video.single().width)
        assertEquals(1080, tracks.video.single().height)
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
            playback = playback(
                sources = listOf(
                    directSource(id = "direct-1"),
                    transcodeSource(id = "transcode-1"),
                ),
            ),
            preference = PlaybackPreference(
                preferredSourceId = "transcode-1",
                preferredAudioLanguage = "eng",
            ),
            capabilities = fullCapabilities(),
        )

        val media = assertIs<DomainResult.Success<PlayerMedia>>(result).value
        assertEquals("transcode-1", media.sources.first().id)
        assertEquals("eng", media.sources.first().tracks.audio.first().language)
        assertEquals(true, media.sources.first().tracks.audio.first().isDefault)
    }

    @Test
    fun capabilitiesWithoutExternalSubtitleSupportPreferEmbeddedSubtitlesFirst() {
        val result = resolver.resolve(
            playback = playback(
                sources = listOf(
                    directSource(
                        subtitleTracks = listOf(
                            DatasourceSubtitleTrack("external-subtitle", "srt", "eng", "English External", external = true),
                            DatasourceSubtitleTrack("embedded-subtitle", "srt", "zho", "Chinese Embedded", external = false),
                        ),
                    )
                ),
            ),
            preference = PlaybackPreference(preferredSubtitleLanguage = "eng"),
            capabilities = fullCapabilities().copy(supportsExternalSubtitles = false),
        )

        val subtitles = assertIs<DomainResult.Success<PlayerMedia>>(result).value.tracks.subtitles
        assertEquals("embedded-subtitle", subtitles.first().id)
        assertEquals("external-subtitle", subtitles.last().id)
    }

    @Test
    fun emptySourceListReturnsResolverFailure() {
        val result = resolver.resolve(
            playback = playback(sources = emptyList()),
            capabilities = fullCapabilities(),
        )

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<PlaybackError.ResolverFailure>(failure.error)
    }

    private fun playback(
        sources: List<DatasourcePlaybackSource>,
    ): DatasourcePlayback = DatasourcePlayback(
        serverId = ServerId("server-1"),
        mediaId = MediaId("media-1"),
        duration = 120.minutes,
        playSessionId = "play-session-1",
        sources = sources,
    )

    private fun directSource(
        id: String = "direct-1",
        requiredHttpHeaders: Map<String, String> = emptyMap(),
        subtitleTracks: List<DatasourceSubtitleTrack> = listOf(
            DatasourceSubtitleTrack("subtitle-1", "srt", "zho", "Chinese", external = false),
        ),
    ): DatasourcePlaybackSource = DatasourcePlaybackSource(
        id = id,
        uri = "https://media.example.invalid/direct.mp4",
        delivery = PlaybackDelivery.Direct,
        container = "mp4",
        mediaSourceId = "media-source-direct",
        requiredHttpHeaders = requiredHttpHeaders,
        videoTracks = listOf(DatasourceVideoTrack("video-1", "h264", "und", width = 1920, height = 1080)),
        audioTracks = listOf(
            DatasourceAudioTrack("audio-1", "aac", "jpn", "Japanese"),
            DatasourceAudioTrack("audio-2", "aac", "eng", "English"),
        ),
        subtitleTracks = subtitleTracks,
    )

    private fun transcodeSource(id: String = "transcode-1"): DatasourcePlaybackSource = DatasourcePlaybackSource(
        id = id,
        uri = "https://media.example.invalid/transcode.m3u8",
        delivery = PlaybackDelivery.Transcoded,
        container = "m3u8",
        mediaSourceId = "media-source-transcode",
        videoTracks = listOf(DatasourceVideoTrack("video-transcode", "h264", width = 1280, height = 720)),
        audioTracks = listOf(
            DatasourceAudioTrack("audio-transcode-1", "aac", "eng", "English"),
            DatasourceAudioTrack("audio-transcode-2", "aac", "jpn", "Japanese"),
        ),
        subtitleTracks = listOf(DatasourceSubtitleTrack("subtitle-transcode", "webvtt", "eng", "English")),
    )

    private fun fullCapabilities(): PlayerCapabilities = PlayerCapabilities(
        supportsSeek = true,
        supportsMultipleAudioTracks = true,
        supportsMultipleSubtitleTracks = true,
        supportsExternalSubtitles = true,
        supportsVideoTrackSelection = true,
        supportsSourceSelection = true,
        supportsPlaybackSpeedChange = true,
        supportsSurfaceBinding = true,
    )
}

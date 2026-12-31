package me.paxton.yanamix.playback.resolver

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import me.paxton.yanamix.datasource.api.DatasourceSubtitleTrack
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.playback.testing.datasourcePlaybackFixture
import me.paxton.yanamix.playback.testing.directPlaybackSourceFixture
import me.paxton.yanamix.playback.testing.fakePlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerMedia

class PlaybackResolverSecurityTest {
    private val resolver = DefaultPlaybackResolver()

    @Test
    fun rejectsNonHttpProtocolRelativeAndUserinfoSourceUris() {
        val unsafeUris = listOf(
            "file:///etc/passwd",
            "data://text/plain;base64,SGVsbG8=",
            "ftp://media.example.invalid/video.mkv",
            "//evil.example.invalid/video.mkv",
            "https://user:pass@media.example.invalid/video.mkv",
            "https://media.example.invalid/video.mkv\r\nX-Injected: 1",
        )

        unsafeUris.forEach { uri ->
            val result = resolver.resolve(
                playback = datasourcePlaybackFixture(
                    sources = listOf(directPlaybackSourceFixture(uri = uri)),
                ),
                capabilities = fakePlayerCapabilities(),
            )
            val failure = assertIs<DomainResult.Failure>(result, "Expected ResolverFailure for $uri")
            assertIs<PlaybackError.ResolverFailure>(failure.error)
        }
    }

    @Test
    fun filtersUnvalidatedExternalSubtitlesWhilePreservingValidHeaders() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(
                sources = listOf(
                    directPlaybackSourceFixture(
                        uri = "https://emby.example.test/Videos/1/stream.mp4",
                        subtitleTracks = listOf(
                            DatasourceSubtitleTrack("embedded", "pgssub", "zho", "Embedded", external = false),
                            DatasourceSubtitleTrack("valid-ext", "srt", "eng", "Valid", url = "https://emby.example.test/sub.srt", external = true),
                            DatasourceSubtitleTrack("file-ext", "srt", "eng", "File", url = "file:///etc/passwd", external = true),
                            DatasourceSubtitleTrack("proto-rel", "srt", "eng", "ProtoRel", url = "//evil.test/sub.srt", external = true),
                            DatasourceSubtitleTrack("userinfo", "srt", "eng", "Userinfo", url = "https://user:pass@emby.example.test/sub.srt", external = true),
                            DatasourceSubtitleTrack("cross-origin", "srt", "eng", "CrossOrigin", url = "https://external-sub.invalid/sub.srt", external = true),
                        ),
                        requiredHttpHeaders = mapOf(
                            "X-Emby-Token" to "valid-token",
                        ),
                    ),
                ),
            ).copy(originUrl = "https://emby.example.test"),
            capabilities = fakePlayerCapabilities(),
        )

        val media = assertIs<DomainResult.Success<PlayerMedia>>(result).value
        val source = media.sources.single()
        assertEquals(mapOf("X-Emby-Token" to "valid-token"), source.requiredHttpHeaders)
        assertEquals(listOf("embedded", "valid-ext"), source.tracks.subtitles.map { it.id })
    }

    @Test
    fun rejectsMalformedHeadersFailClosedInsteadOfSilentlyFiltering() {
        val malformedHeaders = listOf(
            mapOf("X-Emby-Token" to "valid-token", "X-CrLf" to "good\r\nEvil: injected"),
            mapOf("X-Lf" to "good\nEvil: injected"),
            mapOf("Bad Header" to "value"),
        )
        malformedHeaders.forEach { headers ->
            val result = resolver.resolve(
                playback = datasourcePlaybackFixture(
                    sources = listOf(
                        directPlaybackSourceFixture(
                            uri = "https://emby.example.test/Videos/1/stream.mp4",
                            requiredHttpHeaders = headers,
                        ),
                    ),
                ).copy(originUrl = "https://emby.example.test"),
                capabilities = fakePlayerCapabilities(),
            )
            val failure = assertIs<DomainResult.Failure>(result)
            assertIs<PlaybackError.ResolverFailure>(failure.error)
        }
    }

    @Test
    fun allowsExplicitlyConfiguredLanOriginForStreamAndSubtitles() {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(
                sources = listOf(
                    directPlaybackSourceFixture(
                        uri = "http://192.168.1.50:8096/Videos/1/stream.mp4",
                        subtitleTracks = listOf(
                            DatasourceSubtitleTrack("lan-ext", "srt", "zho", "LAN", url = "http://192.168.1.50:8096/sub.srt", external = true),
                            DatasourceSubtitleTrack("other-lan", "srt", "eng", "OtherLAN", url = "http://192.168.1.51:8096/sub.srt", external = true),
                        ),
                        requiredHttpHeaders = mapOf("X-Emby-Token" to "lan-token"),
                    ),
                ),
            ).copy(originUrl = "http://192.168.1.50:8096"),
            capabilities = fakePlayerCapabilities(),
        )

        val media = assertIs<DomainResult.Success<PlayerMedia>>(result).value
        val source = media.sources.single()
        assertEquals("http://192.168.1.50:8096/Videos/1/stream.mp4", source.uri)
        assertEquals(mapOf("X-Emby-Token" to "lan-token"), source.requiredHttpHeaders)
        assertEquals(listOf("lan-ext"), source.tracks.subtitles.map { it.id })
    }

    @Test
    fun rejectsCrossOriginLoopbackAndPrivateIpSourcesWhenOriginUrlIsConfigured() {
        val crossOriginSources = listOf(
            "http://127.0.0.1:9999/internal-probe",
            "http://192.168.1.50:8096/stream.mp4",
            "https://other.example.test/stream.mp4",
        )

        crossOriginSources.forEach { uri ->
            val result = resolver.resolve(
                playback = datasourcePlaybackFixture(
                    sources = listOf(
                        directPlaybackSourceFixture(
                            uri = uri,
                            requiredHttpHeaders = mapOf("X-Emby-Token" to "marker-token"),
                        ),
                    ),
                ).copy(originUrl = "https://emby.example.test"),
                capabilities = fakePlayerCapabilities(),
            )
            val failure = assertIs<DomainResult.Failure>(result, "Expected ResolverFailure for $uri")
            assertIs<PlaybackError.ResolverFailure>(failure.error)
        }
    }

    @Test
    fun scopePlaybackSensitiveHeadersDropsSensitiveHeadersOffOrigin() {
        val targetOrigin = parsePlaybackHttpOrigin("https://cdn.example.invalid/stream.mp4")!!
        val allowedOrigin = parsePlaybackHttpOrigin("https://emby.example.test")!!
        val scoped = scopePlaybackSensitiveHeaders(
            headers = mapOf(
                "X-Emby-Token" to "secret",
                "Authorization" to "Bearer secret",
                "Cookie" to "sid=secret",
                "Accept" to "*/*",
            ),
            targetOrigin = targetOrigin,
            allowedOrigin = allowedOrigin,
        )
        assertEquals(mapOf("Accept" to "*/*"), scoped)
    }
}

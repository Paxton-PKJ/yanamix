package me.paxton.yanamix.datasource.emby.mapper

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.emby.dto.EmbyMediaSourceInfoDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackInfoResponseDto
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId

class EmbyPlaybackMapperTest {
    private val ref = MediaRef(ServerId("server-1"), MediaId("item-1"))
    private val resolveUrl: (String) -> String = { path -> "https://emby.example.test$path" }

    @Test
    fun acceptsValidCustomRfc9110Headers() {
        val headers = mapOf(
            "Authorization" to "MediaBrowser Token=valid-token",
            "X-Emby-Token" to "emby-secret",
            "X-Custom-Header" to "value-1, value-2",
        )
        val result = playbackInfo(headers).toDatasourcePlayback(ref, resolveUrl)

        val playback = assertIs<DatasourceResult.Success<DatasourcePlayback>>(result).value
        assertEquals(headers, playback.sources.single().requiredHttpHeaders)
    }

    @Test
    fun rejectsCrLfNulControlAndColonBearingHeadersWithoutLeakingValues() {
        val secret = "secret-emby-token-value"
        val malformedCases = listOf(
            mapOf("X-Test" to "$secret\r\nX-Injected: marker"),
            mapOf("X-Test" to "$secret\rX-Injected: marker"),
            mapOf("X-Test" to "$secret\nX-Injected: marker"),
            mapOf("X-Null" to "$secret\u0000after"),
            mapOf("X-Ctrl" to "$secret\u0007bell"),
            mapOf("Bad:Name" to secret),
            mapOf("Bad:Name\r\nX-Name-Injected" to secret),
            mapOf("Bad Name" to secret),
            mapOf("" to secret),
        )

        for (headers in malformedCases) {
            val result = playbackInfo(headers).toDatasourcePlayback(ref, resolveUrl)
            val failure = assertIs<DatasourceResult.Failure>(result)
            val error = assertIs<DatasourceError.ResponseFailure>(failure.error)
            assertFalse(error.message.contains(secret), "Raw header value must not appear in failure message")
            assertFalse(error.message.contains("X-Injected"))
            assertFalse(error.message.contains("X-Name-Injected"))
        }
    }

    private fun playbackInfo(headers: Map<String, String>) = EmbyPlaybackInfoResponseDto(
        playSessionId = "session-1",
        mediaSources = listOf(
            EmbyMediaSourceInfoDto(
                id = "src-1",
                container = "mkv",
                directStreamUrl = "/Videos/item-1/stream.mkv",
                requiredHttpHeaders = headers,
            ),
        ),
    )
}

package me.paxton.yanamix.playback.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.PlaybackError

class DatasourcePlaybackErrorTest {
    @Test
    fun authenticationFailurePreservesMessageAsAuthenticationExpired() {
        val error = DatasourceError.AuthenticationFailed("Authentication failed")

        assertEquals(PlaybackError.AuthenticationExpired(error.message), error.toPlaybackError())
    }

    @Test
    fun invalidSessionPreservesMessageAsAuthenticationExpired() {
        val error = DatasourceError.InvalidSession("Session expired")

        assertEquals(PlaybackError.AuthenticationExpired(error.message), error.toPlaybackError())
    }

    @Test
    fun permissionDeniedPreservesMessageAsAuthenticationExpired() {
        val error = DatasourceError.PermissionDenied("Permission denied")

        assertEquals(PlaybackError.AuthenticationExpired(error.message), error.toPlaybackError())
    }

    @Test
    fun networkFailurePreservesCauseAndPlaybackErrorType() {
        val error = DatasourceError.NetworkFailure("Network unavailable", cause = "Connection reset")
        val mapped: DomainError = error.toPlaybackError()

        assertEquals(PlaybackError.NetworkFailure(error.message, error.cause), mapped)
        assertFalse(mapped is DomainError.NetworkFailure)
    }

    @Test
    fun networkFailureWithoutCauseKeepsNullCause() {
        val error = DatasourceError.NetworkFailure("Network unavailable")

        assertEquals(PlaybackError.NetworkFailure(error.message, cause = null), error.toPlaybackError())
    }

    @Test
    fun responseFailureDiscardsStatusCodeAndKeepsPlaybackErrorType() {
        // Playback responses keep their existing type rather than acquiring DomainError retry eligibility.
        for (statusCode in listOf(null, 400, 401, 403, 404, 408, 429, 500, 503)) {
            val error = DatasourceError.ResponseFailure("Response failed", statusCode)
            val mapped: DomainError = error.toPlaybackError()

            assertEquals(PlaybackError.ResponseFailure(error.message), mapped, "statusCode=$statusCode")
            assertFalse(mapped is DomainError.ResponseFailure, "statusCode=$statusCode")
        }
    }

    @Test
    fun unsupportedPreservesMessageAsReporterUnsupported() {
        val error = DatasourceError.Unsupported("Reporter unsupported")

        assertEquals(PlaybackError.ReporterUnsupported(error.message), error.toPlaybackError())
    }
}

package me.paxton.yanamix.playback.session

import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.domain.error.PlaybackError

/**
 * Shared boundary mapping for playback negotiation and reporting.
 * Keeps the existing PlaybackError types and response mapping, which discards statusCode.
 */
fun DatasourceError.toPlaybackError(): PlaybackError = when (this) {
    is DatasourceError.AuthenticationFailed,
    is DatasourceError.InvalidSession,
    is DatasourceError.PermissionDenied,
    -> PlaybackError.AuthenticationExpired(message)
    is DatasourceError.NetworkFailure -> PlaybackError.NetworkFailure(message, cause)
    is DatasourceError.ResponseFailure -> PlaybackError.ResponseFailure(message)
    is DatasourceError.Unsupported -> PlaybackError.ReporterUnsupported(message)
}

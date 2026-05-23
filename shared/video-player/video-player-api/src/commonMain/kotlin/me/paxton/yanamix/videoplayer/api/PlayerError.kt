package me.paxton.yanamix.videoplayer.api

enum class PlayerErrorCode {
    MediaLoadFailed,
    PlaybackFailed,
    SurfaceBindingFailed,
    UnsupportedOperation,
    InvalidState,
    BackendFailure,
}

sealed interface PlayerError {
    val code: PlayerErrorCode
    val message: String

    data class MediaLoadFailed(
        override val message: String,
        val cause: String? = null,
    ) : PlayerError {
        override val code: PlayerErrorCode = PlayerErrorCode.MediaLoadFailed
    }

    data class PlaybackFailed(
        override val message: String,
        val cause: String? = null,
    ) : PlayerError {
        override val code: PlayerErrorCode = PlayerErrorCode.PlaybackFailed
    }

    data class SurfaceBindingFailed(
        override val message: String,
        val cause: String? = null,
    ) : PlayerError {
        override val code: PlayerErrorCode = PlayerErrorCode.SurfaceBindingFailed
    }

    data class UnsupportedOperation(
        override val message: String,
    ) : PlayerError {
        override val code: PlayerErrorCode = PlayerErrorCode.UnsupportedOperation
    }

    data class InvalidState(
        override val message: String,
    ) : PlayerError {
        override val code: PlayerErrorCode = PlayerErrorCode.InvalidState
    }

    data class BackendFailure(
        override val message: String,
        val cause: String? = null,
    ) : PlayerError {
        override val code: PlayerErrorCode = PlayerErrorCode.BackendFailure
    }
}

sealed interface PlayerResult<out T> {
    data class Success<T>(
        val value: T,
    ) : PlayerResult<T>

    data class Failure(
        val error: PlayerError,
    ) : PlayerResult<Nothing>
}

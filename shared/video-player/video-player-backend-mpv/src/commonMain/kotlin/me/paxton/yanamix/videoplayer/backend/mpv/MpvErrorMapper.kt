package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerError

internal class MpvErrorMapper {
    fun map(failure: MpvEngineFailure): PlayerError = when (failure.operation) {
        MpvEngineOperation.Load -> PlayerError.MediaLoadFailed(
            message = failure.message,
            cause = failure.cause,
        )
        MpvEngineOperation.BindSurface,
        MpvEngineOperation.UnbindSurface,
        -> PlayerError.SurfaceBindingFailed(
            message = failure.message,
            cause = failure.cause,
        )
        MpvEngineOperation.Play,
        MpvEngineOperation.Pause,
        MpvEngineOperation.Stop,
        MpvEngineOperation.Seek,
        MpvEngineOperation.SelectAudioTrack,
        MpvEngineOperation.SelectSubtitleTrack,
        MpvEngineOperation.SelectVideoTrack,
        MpvEngineOperation.SelectSource,
        MpvEngineOperation.SetPlaybackSpeed,
        MpvEngineOperation.ToggleStatsOverlay,
        -> PlayerError.PlaybackFailed(
            message = failure.message,
            cause = failure.cause,
        )
        MpvEngineOperation.Initialize,
        MpvEngineOperation.Release,
        -> PlayerError.BackendFailure(
            message = failure.message,
            cause = failure.cause,
        )
    }
}

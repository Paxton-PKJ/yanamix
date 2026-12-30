package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

class MediampSessionEventMapperTest {
    @Test
    fun mapsStopLoadFailurePlaybackErrorCompletionAndProgressWithCapturedOriginEpoch() {
        val originEpoch = 7L
        val position = PlayerPosition(42.seconds, 120.seconds)

        val stopEvent = MediampSessionEventMapper.stopTransition(originEpoch, from = PlayerState.Playing)
        assertEquals(PlayerState.Playing, stopEvent.from)
        assertEquals(PlayerState.Stopped, stopEvent.to)
        assertEquals(originEpoch, stopEvent.sessionEpoch)

        val loadError = PlayerError.MediaLoadFailed("http 404")
        val loadFailureEvents = MediampSessionEventMapper.loadFailureEvents(
            originEpoch = originEpoch,
            from = PlayerState.Loading,
            error = loadError,
        )
        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Error, sessionEpoch = originEpoch),
                PlayerEvent.ErrorOccurred(loadError, sessionEpoch = originEpoch),
            ),
            loadFailureEvents,
        )

        val playbackError = PlayerError.PlaybackFailed("decoder reset")
        val playbackErrorEvents = MediampSessionEventMapper.playbackErrorEvents(
            originEpoch = originEpoch,
            from = PlayerState.Playing,
            error = playbackError,
        )
        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Error, sessionEpoch = originEpoch),
                PlayerEvent.ErrorOccurred(playbackError, sessionEpoch = originEpoch),
            ),
            playbackErrorEvents,
        )

        val completionEvents = MediampSessionEventMapper.completionEvents(
            originEpoch = originEpoch,
            from = PlayerState.Playing,
        )
        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Completed, sessionEpoch = originEpoch),
                PlayerEvent.PlaybackCompleted(sessionEpoch = originEpoch),
            ),
            completionEvents,
        )

        assertEquals(
            originEpoch,
            MediampSessionEventMapper.positionChanged(originEpoch, position).sessionEpoch,
        )
        assertEquals(
            originEpoch,
            MediampSessionEventMapper.seekCompleted(originEpoch, position).sessionEpoch,
        )
        assertEquals(
            originEpoch,
            MediampSessionEventMapper.pauseCheckpoint(originEpoch, position).sessionEpoch,
        )
        assertEquals(
            originEpoch,
            MediampSessionEventMapper.tracksChanged(
                originEpoch = originEpoch,
                tracks = PlayerTracks(),
                selected = SelectedTrackState(),
                origin = TrackChangeOrigin.User,
            ).sessionEpoch,
        )
        assertEquals(
            PlayerEvent.FirstFrameRendered(sessionEpoch = originEpoch),
            MediampSessionEventMapper.firstFrameRendered(originEpoch),
        )
        assertEquals(
            PlayerEvent.SourceChanged(sourceId = "src-2", sessionEpoch = originEpoch),
            MediampSessionEventMapper.sourceChanged(originEpoch, "src-2"),
        )
        val buffering = me.paxton.yanamix.videoplayer.api.PlayerBufferingState(isBuffering = true)
        assertEquals(
            PlayerEvent.BufferingChanged(buffering = buffering, sessionEpoch = originEpoch),
            MediampSessionEventMapper.bufferingChanged(originEpoch, buffering),
        )
        val actionError = PlayerError.InvalidState("subtitle rejected")
        assertEquals(
            PlayerEvent.ActionFailed(error = actionError, sessionEpoch = originEpoch),
            MediampSessionEventMapper.actionFailed(originEpoch, actionError),
        )
    }
}

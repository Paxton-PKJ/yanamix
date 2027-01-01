package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks

/**
 * Merges source-level and media-level tracks, deduplicating by datasource track ID.
 * Source metadata wins duplicate IDs; media-level tracks fill missing entries.
 */
internal fun mergeMediampTracks(media: PlayerMedia, source: PlayerMediaSource): PlayerTracks = PlayerTracks(
    video = (source.tracks.video + media.tracks.video).distinctBy { it.id },
    audio = (source.tracks.audio + media.tracks.audio).distinctBy { it.id },
    subtitles = (source.tracks.subtitles + media.tracks.subtitles).distinctBy { it.id },
)

/**
 * Classifies whether a subtitle track is external (delivered outside the primary media container).
 * Consistent across Desktop and Android backends: either explicitly marked external or carrying a URL.
 */
internal fun PlayerSubtitleTrack.isMediampExternalSubtitle(): Boolean = isExternal || url != null

/**
 * Returns `true` when switching a video or audio track to [requestedTrackId] must be rejected on a
 * single-group [PlayerMediaDelivery.Transcoded] stream.
 *
 * A server-transcoded stream with only a single native track/group carries only the server-negotiated
 * track; switching to a different original datasource track ID requires server renegotiation rather
 * than a local ordinal guess.
 */
internal fun shouldRejectTranscodedTrackSwitch(
    delivery: PlayerMediaDelivery?,
    requestedTrackId: String,
    negotiatedTrackId: String?,
    availableTrackCount: Int,
    nativeTrackCount: Int,
): Boolean {
    if (delivery != PlayerMediaDelivery.Transcoded || nativeTrackCount != 1) return false
    return requestedTrackId != negotiatedTrackId && (availableTrackCount != 1 || negotiatedTrackId != null)
}

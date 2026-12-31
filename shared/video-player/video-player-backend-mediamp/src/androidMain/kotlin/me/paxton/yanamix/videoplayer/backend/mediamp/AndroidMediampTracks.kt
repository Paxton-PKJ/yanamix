@file:OptIn(org.openani.mediamp.InternalMediampApi::class)

package me.paxton.yanamix.videoplayer.backend.mediamp

import androidx.annotation.MainThread
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import org.openani.mediamp.exoplayer.ExoPlayerMediampPlayer
import org.openani.mediamp.features.subtitleTracks
import org.openani.mediamp.metadata.SubtitleTrack
import org.openani.mediamp.metadata.TrackLabel
import org.openani.mediamp.source.UriMediaData

/** Main-thread only, with exactly one mapping per open; clear before load and on unload. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class AndroidMediampTracks(private val delegate: ExoPlayerMediampPlayer) {
    private var mapping: AndroidMediampTrackMapping? = null

    @MainThread
    fun mediaData(source: PlayerMediaSource, tracks: PlayerTracks): UriMediaData {
        val next = AndroidMediampTrackMapping(source, tracks)
        val data = next.mediaData()
        mapping = next
        return data
    }

    /** Apply only after MediaMP's open has reached Ready (its first non-empty onTracksChanged). */
    @MainThread
    fun apply(tracks: PlayerTracks, selected: SelectedTrackState): PlayerResult<Unit> {
        val activeMapping = mapping ?: return failure(AndroidMediampTrackIssue(AndroidMediampTrackProblem.NoMedia))
        val native = delegate.impl
        val nativeGroups = native.currentTracks.groups
        val groups = nativeGroups.mapIndexedNotNull { index, group ->
            val kind = when (group.type) {
                C.TRACK_TYPE_VIDEO -> AndroidMediampTrackKind.Video
                C.TRACK_TYPE_AUDIO -> AndroidMediampTrackKind.Audio
                C.TRACK_TYPE_TEXT -> AndroidMediampTrackKind.Subtitle
                else -> return@mapIndexedNotNull null
            }
            AndroidMediampTrackGroup(
                index = index,
                id = group.mediaTrackGroup.id,
                kind = kind,
                supportedTrackIndices = (0 until group.length).filter { group.isTrackSupported(it) },
                formatIds = (0 until group.length).map { group.getTrackFormat(it).id },
            )
        }
        val plan = when (val resolution = activeMapping.resolve(tracks, selected, groups)) {
            is AndroidMediampTrackResolution.Failure -> return failure(resolution.issue)
            is AndroidMediampTrackResolution.Success -> resolution.plan
        }

        val subtitle = plan.subtitle?.let { chosen ->
            val group = nativeGroups[chosen.index]
            val trackIndex = chosen.supportedTrackIndices.first()
            val format = group.getTrackFormat(trackIndex)
            val groupId = group.mediaTrackGroup.id
            // Recreate MediaMP 0.5.1's value-equal candidate. TrackGroup.candidates is only Flow,
            // so it must not be read with a blocking collector on the player/main thread.
            SubtitleTrack(
                id = "$groupId-$trackIndex",
                internalId = groupId,
                language = format.labels.firstNotNullOfOrNull { it.value } ?: groupId,
                labels = format.labels.map { TrackLabel(it.language, it.value) },
            )
        }
        val subtitleTracks = delegate.subtitleTracks
        if (subtitleTracks == null || !subtitleTracks.select(subtitle)) {
            return failure(
                AndroidMediampTrackIssue(
                    AndroidMediampTrackProblem.SubtitleSelectionRejected,
                    AndroidMediampTrackKind.Subtitle,
                    selected.subtitleTrackId,
                ),
            )
        }

        native.trackSelectionParameters = native.trackSelectionParameters.buildUpon().apply {
            clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            clearOverridesOfType(C.TRACK_TYPE_TEXT)
            setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
            setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subtitle == null)
            setPreferredTextLanguage(subtitle?.internalId)
            listOfNotNull(plan.video, plan.audio, plan.subtitle).forEach { chosen ->
                setOverrideForType(
                    TrackSelectionOverride(nativeGroups[chosen.index].mediaTrackGroup, chosen.supportedTrackIndices),
                )
            }
        }.build()
        // MediaMP's selected-subtitle collector also changes preferredTextLanguage and disabled
        // text type. Synchronizing its selected value above makes either execution order agree.
        // Media3 applies explicit overrides AFTER MediaMP's custom selectTextTrack, so duplicate
        // subtitle labels cannot redirect this choice. Its collector preserves these overrides.
        return PlayerResult.Success(Unit)
    }

    @MainThread
    fun clear() {
        mapping = null
        delegate.subtitleTracks?.select(null)
        val native = delegate.impl
        native.trackSelectionParameters = native.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .setPreferredTextLanguage(null)
            .build()
    }

    private fun failure(issue: AndroidMediampTrackIssue): PlayerResult.Failure {
        // Keep backend diagnostics as technical identifiers, without embedding translated UI
        // prose or source URIs/headers (which may contain credentials) in the error payload.
        val diagnostic = listOfNotNull("Media3", issue.problem.name, issue.kind?.name, issue.trackId).joinToString(":")
        val error = when (issue.problem) {
            AndroidMediampTrackProblem.NoMedia,
            AndroidMediampTrackProblem.DifferentSource,
            AndroidMediampTrackProblem.MissingTrack,
            -> PlayerError.InvalidState(diagnostic)
            AndroidMediampTrackProblem.SubtitleSelectionRejected -> PlayerError.BackendFailure(diagnostic)
            else -> PlayerError.UnsupportedOperation(diagnostic)
        }
        return PlayerResult.Failure(error)
    }
}

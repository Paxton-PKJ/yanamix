package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.domain.http.HttpHeaderValidationResult
import me.paxton.yanamix.domain.http.validateHttpHeaders
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import org.openani.mediamp.source.MediaExtraFiles
import org.openani.mediamp.source.Subtitle
import org.openani.mediamp.source.UriMediaData

internal enum class AndroidMediampTrackKind { Video, Audio, Subtitle }

/** Plain snapshots keep the mapping testable without loading Android's Media3/Looper stubs. */
internal data class AndroidMediampTrackGroup(
    val index: Int,
    val id: String,
    val kind: AndroidMediampTrackKind,
    val supportedTrackIndices: List<Int>,
    val formatIds: List<String?> = emptyList(),
)

internal enum class AndroidMediampTrackProblem {
    NoMedia,
    DifferentSource,
    MissingTrack,
    MissingSubtitleUri,
    InvalidSubtitleUri,
    UnsupportedSubtitleFormat,
    MissingNativeTrack,
    AmbiguousTrackMapping,
    UnsupportedNativeTrack,
    TranscodedTrackChange,
    SubtitleSelectionRejected,
}

internal data class AndroidMediampTrackIssue(
    val problem: AndroidMediampTrackProblem,
    val kind: AndroidMediampTrackKind? = null,
    val trackId: String? = null,
)

internal data class AndroidMediampTrackPlan(
    val video: AndroidMediampTrackGroup?,
    val audio: AndroidMediampTrackGroup?,
    /** Null means explicit subtitle-off, unlike automatic video/audio selection. */
    val subtitle: AndroidMediampTrackGroup?,
)

internal sealed interface AndroidMediampTrackResolution {
    data class Success(val plan: AndroidMediampTrackPlan) : AndroidMediampTrackResolution
    data class Failure(val issue: AndroidMediampTrackIssue) : AndroidMediampTrackResolution
}

/** Session-scoped datasource IDs; no Emby stream ID is ever used as an array index. */
internal class AndroidMediampTrackMapping(
    private val source: PlayerMediaSource,
    tracks: PlayerTracks,
) {
    private val sourceOrigin = parseMediampHttpOrigin(source.uri)
    private val externalSubtitles = tracks.subtitles.filter { it.isMediampExternalSubtitle() }
    private val attachedSubtitles = externalSubtitles.mapNotNull { track ->
        val uri = track.url?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val origin = sourceOrigin ?: return@mapNotNull null
        if (parseMediampHttpOrigin(uri) != origin) return@mapNotNull null
        val mime = androidMediampSubtitleMimeType(track) ?: return@mapNotNull null
        track to Subtitle(
            uri = uri,
            mimeType = mime,
            language = track.language,
            label = track.displayName ?: track.title ?: track.id,
        )
    }

    fun mediaData(): UriMediaData {
        if (sourceOrigin == null) {
            throw IllegalArgumentException("Playback source URI must be a valid http or https URL without userinfo.")
        }
        val validatedHeaders = when (val validation = validateHttpHeaders(source.requiredHttpHeaders)) {
            is HttpHeaderValidationResult.Valid -> validation.headers
            is HttpHeaderValidationResult.Invalid -> throw IllegalArgumentException(validation.failure.safeReason)
        }
        return UriMediaData(
            uri = source.uri,
            headers = validatedHeaders,
            extraFiles = MediaExtraFiles(subtitles = attachedSubtitles.map { it.second }),
        )
    }

    fun resolve(
        tracks: PlayerTracks,
        selected: SelectedTrackState,
        groups: List<AndroidMediampTrackGroup>,
    ): AndroidMediampTrackResolution {
        if (selected.sourceId != null && selected.sourceId != source.id) {
            return failure(AndroidMediampTrackProblem.DifferentSource)
        }
        var issue: AndroidMediampTrackIssue? = null
        fun resolveGroup(kind: AndroidMediampTrackKind, id: String?, ids: List<String>): AndroidMediampTrackGroup? {
            if (id == null || issue != null) return null
            fun reject(problem: AndroidMediampTrackProblem): AndroidMediampTrackGroup? {
                issue = AndroidMediampTrackIssue(problem, kind, id)
                return null
            }
            if (id !in ids) return reject(AndroidMediampTrackProblem.MissingTrack)
            val nativeGroups = groups.filter { it.kind == kind }
            val external = if (kind == AndroidMediampTrackKind.Subtitle) {
                tracks.subtitles.firstOrNull { it.id == id && it.isMediampExternalSubtitle() }
            } else null
            val group = if (external != null) {
                val externalUrl = external.url?.takeIf { it.isNotBlank() }
                    ?: return reject(AndroidMediampTrackProblem.MissingSubtitleUri)
                if (sourceOrigin == null || parseMediampHttpOrigin(externalUrl) != sourceOrigin) {
                    return reject(AndroidMediampTrackProblem.InvalidSubtitleUri)
                }
                if (androidMediampSubtitleMimeType(external) == null) {
                    return reject(AndroidMediampTrackProblem.UnsupportedSubtitleFormat)
                }
                val attachmentIndex = attachedSubtitles.indexOfFirst { it.first.id == id }
                if (attachmentIndex < 0) return reject(AndroidMediampTrackProblem.MissingNativeTrack)
                // MediaMP 0.5.1 appends Subtitle configurations to the primary source. Media3 1.9.0
                // DefaultMediaSourceFactory + MergingMediaPeriod prefix group IDs with child index:
                // primary=0, sidecars=1..N. Labels are not identities (duplicates are legitimate).
                nativeGroups.singleOrNull { it.id.substringBefore(':') == (attachmentIndex + 1).toString() }
                    ?: return reject(AndroidMediampTrackProblem.MissingNativeTrack)
            } else {
                val embeddedGroups = if (attachedSubtitles.isEmpty()) nativeGroups else {
                    nativeGroups.filter { it.id.startsWith("0:") }
                }
                if (embeddedGroups.isEmpty()) return reject(AndroidMediampTrackProblem.MissingNativeTrack)
                val embeddedIds = if (kind == AndroidMediampTrackKind.Subtitle) {
                    tracks.subtitles.filterNot { it.isMediampExternalSubtitle() }.map { it.id }
                } else ids
                val negotiatedId = when (kind) {
                    AndroidMediampTrackKind.Video -> source.selectedTracks.videoTrackId
                    AndroidMediampTrackKind.Audio -> source.selectedTracks.audioTrackId
                    AndroidMediampTrackKind.Subtitle -> source.selectedTracks.subtitleTrackId
                }
                if (source.delivery == PlayerMediaDelivery.Transcoded &&
                    kind != AndroidMediampTrackKind.Subtitle && embeddedGroups.size == 1
                ) {
                    // A server-transcoded stream may expose only the negotiated original audio
                    // track. Another original ID needs renegotiation, never a local ordinal guess.
                    if (shouldRejectTranscodedTrackSwitch(
                            delivery = source.delivery,
                            requestedTrackId = id,
                            negotiatedTrackId = negotiatedId,
                            availableTrackCount = embeddedIds.size,
                            nativeTrackCount = embeddedGroups.size,
                        )
                    ) {
                        return reject(AndroidMediampTrackProblem.TranscodedTrackChange)
                    }
                    embeddedGroups.single()
                } else {
                    val numericIds = embeddedIds.map { it.toLongOrNull() }
                    if (numericIds.all { it != null } && embeddedIds.size == embeddedGroups.size) {
                        val sortedIds = embeddedIds.sortedBy { it.toLong() }
                        embeddedGroups[sortedIds.indexOf(id)]
                    } else if (embeddedIds.size == 1 && embeddedGroups.size == 1) {
                        embeddedGroups.single()
                    } else if (numericIds.any { it == null }) {
                        // Non-Emby providers may supply actual native IDs. Require a unique match;
                        // a numeric container track ID is not Emby's zero-based global stream ID.
                        embeddedGroups.singleOrNull { group ->
                            val prefix = if (attachedSubtitles.isEmpty()) "" else "0:"
                            group.id.removePrefix(prefix) == id || group.formatIds.any { it?.removePrefix(prefix) == id }
                        } ?: return reject(AndroidMediampTrackProblem.AmbiguousTrackMapping)
                    } else {
                        return reject(AndroidMediampTrackProblem.AmbiguousTrackMapping)
                    }
                }
            }
            if (group.supportedTrackIndices.isEmpty()) return reject(AndroidMediampTrackProblem.UnsupportedNativeTrack)
            return group
        }

        val video = resolveGroup(AndroidMediampTrackKind.Video, selected.videoTrackId, tracks.video.map { it.id })
        val audio = resolveGroup(AndroidMediampTrackKind.Audio, selected.audioTrackId, tracks.audio.map { it.id })
        val subtitle = resolveGroup(
            AndroidMediampTrackKind.Subtitle,
            selected.subtitleTrackId,
            tracks.subtitles.map { it.id },
        )
        return issue?.let { AndroidMediampTrackResolution.Failure(it) }
            ?: AndroidMediampTrackResolution.Success(AndroidMediampTrackPlan(video, audio, subtitle))
    }

    private fun failure(problem: AndroidMediampTrackProblem) =
        AndroidMediampTrackResolution.Failure(AndroidMediampTrackIssue(problem))
}

internal fun androidMediampSubtitleMimeType(track: PlayerSubtitleTrack): String? {
    // Emby may return a converted .srt URL while codec still describes the original stream.
    // The delivered extension therefore takes precedence over original codec metadata.
    val extension = track.url?.substringBefore('?')?.substringBefore('#')?.substringAfterLast('/')
        ?.substringAfterLast('.', "")?.lowercase()
    fun mime(format: String?): String? = when (format?.lowercase()) {
        "srt", "subrip", "application/x-subrip" -> "application/x-subrip"
        "vtt", "webvtt", "text/vtt" -> "text/vtt"
        "ass", "ssa", "text/x-ssa" -> "text/x-ssa"
        "ttml", "dfxp", "application/ttml+xml" -> "application/ttml+xml"
        else -> null
    }
    // Standalone bitmap/raw sample formats need container timing/initialization; attaching them
    // as whole-file text subtitles is not equivalent to Media3's embedded PGS/DVB support.
    return mime(extension) ?: mime(track.codec)
}

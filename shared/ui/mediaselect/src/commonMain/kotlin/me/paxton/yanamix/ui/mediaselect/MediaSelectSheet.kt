package me.paxton.yanamix.ui.mediaselect

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

@Composable
fun MediaSelectSheet(
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    modifier: Modifier = Modifier,
    versionNameContext: MediaVersionNameContext = MediaVersionNameContext(),
) {
    val displayNames = versionDisplayNames(sources, versionNameContext)
    Column(modifier = modifier.padding(horizontal = spacingM)) {
        // 视频轨：仅当单个文件真的含多条视频轨时才出现。Emby 的一个版本（MediaSource）通常只有
        // 一条视频轨，此时该分组是只有一个选项的死入口——版本间的画质差异由下方「版本」分组表达。
        if (tracks.video.size > 1) {
            TrackSectionHeader(title = "视频轨")
            tracks.video.forEach { track ->
                TrackRow(
                    label = videoTrackDisplayLabel(track),
                    subtitle = null,
                    selected = selected.videoTrackId == track.id,
                    onClick = { onVideoSelected(track) },
                )
            }
            Spacer(modifier = Modifier.height(spacingM))
        }

        // -- Audio tracks --
        if (tracks.audio.isNotEmpty()) {
            if (tracks.video.size > 1) {
                HorizontalDivider()
                Spacer(modifier = Modifier.height(spacingS))
            }
            TrackSectionHeader(title = "音轨")
            tracks.audio.forEach { track ->
                TrackRow(
                    label = audioTrackDisplayLabel(track),
                    subtitle = trackLanguageCodeSummary(track.language, track.displayName),
                    selected = selected.audioTrackId == track.id,
                    onClick = { onAudioSelected(track) },
                )
            }
            Spacer(modifier = Modifier.height(spacingM))
        }

        // -- Subtitle tracks --
        if (tracks.subtitles.isNotEmpty()) {
            HorizontalDivider()
            Spacer(modifier = Modifier.height(spacingS))
            TrackSectionHeader(title = "字幕")
            TrackRow(
                label = "关闭",
                subtitle = null,
                selected = selected.subtitleTrackId == null,
                onClick = { onSubtitleSelected(null) },
            )
            tracks.subtitles.forEach { track ->
                TrackRow(
                    label = track.displayName ?: track.title ?: track.language ?: track.id,
                    subtitle = subtitleLanguageCodeSummary(track.language, track.title ?: track.displayName),
                    selected = selected.subtitleTrackId == track.id,
                    onClick = { onSubtitleSelected(track) },
                )
            }
            Spacer(modifier = Modifier.height(spacingM))
        }

        // -- Versions (Emby MediaSource：同一集的不同文件) --
        if (sources.size > 1) {
            HorizontalDivider()
            Spacer(modifier = Modifier.height(spacingS))
            TrackSectionHeader(title = "版本")
            sources.forEach { source ->
                TrackRow(
                    label = source.versionTitle(displayNames),
                    subtitle = source.versionTags().takeIf { it.isNotEmpty() }?.joinToString(" · "),
                    selected = selected.sourceId == source.id,
                    onClick = { onSourceSelected(source) },
                )
            }
        }
    }
}

internal fun videoTrackDisplayLabel(track: PlayerVideoTrack): String =
    track.displayName ?: track.resolutionLabel() ?: track.language ?: track.id

internal fun audioTrackDisplayLabel(track: PlayerAudioTrack): String =
    track.displayName ?: track.id

private fun PlayerVideoTrack.resolutionLabel(): String? = when {
    width != null && height != null -> "${width}x${height}"
    height != null -> "${height}p"
    else -> null
}

@Composable
private fun TrackSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(vertical = spacingS),
    )
}

@Composable
private fun TrackRow(
    label: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = spacingXS, horizontal = spacingS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Spacer(modifier = Modifier.width(spacingS))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

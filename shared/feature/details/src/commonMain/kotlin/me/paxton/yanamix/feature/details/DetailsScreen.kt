package me.paxton.yanamix.feature.details

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import kotlin.time.Duration

@Composable
fun DetailsScreen(
    state: DetailsUiState,
    onRetry: () -> Unit,
    onPlay: (MediaRef, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    when (state) {
        is DetailsUiState.Loading -> LoadingState(message = "正在加载详情…")
        is DetailsUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is DetailsUiState.Content -> DetailsContent(
            detail = state.detail,
            onPlay = onPlay,
            onBack = onBack,
        )
    }
}

@Composable
private fun DetailsContent(
    detail: MediaDetail,
    onPlay: (MediaRef, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
    ) {
        Row(modifier = Modifier.padding(16.dp)) {
            MediaPoster(
                images = detail.images,
                title = "",
                modifier = Modifier,
            )

            Spacer(Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = detail.title,
                    style = MaterialTheme.typography.headlineSmall,
                )

                detail.productionYear?.let { year ->
                    Text(
                        text = year.toString(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                detail.runtime?.let { runtime ->
                    Text(
                        text = runtime.formatClock(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(
                    text = detail.type.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(modifier = Modifier.padding(horizontal = 16.dp)) {
            val playbackRef = detail.primaryPlaybackRef()
            YanamixButton(
                text = detail.primaryPlaybackButtonText(),
                onClick = { playbackRef?.let { onPlay(it, false) } },
                modifier = Modifier.weight(1f),
                enabled = playbackRef != null,
            )
        }

        detail.overview?.let { overview ->
            Spacer(Modifier.height(16.dp))
            Text(
                text = "简介",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Text(
                text = overview,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        if (detail.externalIds.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(8.dp))
            Text(
                text = "外部 ID",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            detail.externalIds.forEach { (source, id) ->
                Text(
                    text = "${source.name}: $id",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }

        if (detail.type == MediaType.Series && detail.seasons.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(8.dp))
            Text(
                text = "季",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            detail.seasons.forEach { season ->
                Text(
                    text = "${season.title}（${season.episodeCount ?: "?"} 集）",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
        }

        if (detail.type == MediaType.Series && detail.episodes.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(8.dp))
            Text(
                text = "集",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            detail.episodes.forEach { episode ->
                val season = episode.seasonNumber?.let { "S$it" }.orEmpty()
                val number = episode.episodeNumber?.let { "E$it" }.orEmpty()
                val runtime = episode.runtime?.let { " · ${it.formatClock()}" }.orEmpty()
                YanamixButton(
                    text = listOf(season, number).filter { it.isNotBlank() }.joinToString(" ") + " ${episode.title}$runtime",
                    onClick = { onPlay(MediaRef(detail.ref.serverId, episode.id), false) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

private fun Duration.formatClock(): String {
    val totalSeconds = inWholeSeconds
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return if (h > 0) {
        "${h}:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    } else {
        "${m}:${s.toString().padStart(2, '0')}"
    }
}

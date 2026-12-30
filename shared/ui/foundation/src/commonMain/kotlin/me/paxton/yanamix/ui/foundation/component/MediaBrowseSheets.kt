package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.browse_decades
import me.paxton.yanamix.ui.strings.browse_genres
import me.paxton.yanamix.ui.strings.browse_official_rating
import me.paxton.yanamix.ui.strings.browse_playback_in_progress
import me.paxton.yanamix.ui.strings.browse_playback_status
import me.paxton.yanamix.ui.strings.browse_playback_unwatched
import me.paxton.yanamix.ui.strings.browse_playback_watched
import me.paxton.yanamix.ui.strings.browse_style_backdrop
import me.paxton.yanamix.ui.strings.browse_style_banner
import me.paxton.yanamix.ui.strings.browse_style_list
import me.paxton.yanamix.ui.strings.browse_style_poster
import me.paxton.yanamix.ui.strings.browse_tags
import me.paxton.yanamix.ui.strings.browse_years
import me.paxton.yanamix.ui.strings.common_all
import me.paxton.yanamix.ui.strings.common_confirm
import me.paxton.yanamix.ui.strings.common_display
import me.paxton.yanamix.ui.strings.common_filter
import me.paxton.yanamix.ui.strings.common_list_separator
import me.paxton.yanamix.ui.strings.common_reset
import org.jetbrains.compose.resources.stringResource

/**
 * 媒体结果展示样式（收藏 / 搜索 / 库浏览共用口径）。
 * storageValue 与搜索页 / 收藏页历史键一致。
 */
enum class MediaCardDisplayStyle(val storageValue: String) {
    List("list"),
    PosterGrid("poster_grid"),
    BackdropCards("backdrop_cards"),
    BannerCards("banner_cards");

    companion object {
        fun fromStorageValue(value: String): MediaCardDisplayStyle? =
            entries.firstOrNull { it.storageValue == value }
    }
}

/** 播放状态筛选（收藏 / 库内收藏等复用）。 */
enum class MediaPlaybackFilter { All, Unwatched, InProgress, Watched }

/**
 * 媒体结果筛选态（收藏筛选面板同构：类型/标签/年份/年代/分级/播放状态）。
 */
data class MediaItemFilterState(
    val selectedGenres: Set<String> = emptySet(),
    val selectedTags: Set<String> = emptySet(),
    val selectedYears: Set<Int> = emptySet(),
    val selectedYearDecades: Set<Int> = emptySet(),
    val selectedRatings: Set<String> = emptySet(),
    val playback: MediaPlaybackFilter = MediaPlaybackFilter.All,
)

data class MediaItemFilterOptions(
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val years: List<Int> = emptyList(),
    val yearDecades: List<Int> = emptyList(),
    val ratings: List<String> = emptyList(),
)

/**
 * 卡片样式选择 sheet 内容（收藏 [FavoritesDisplaySheet] / 搜索 DisplaySheet 同构）。
 * 外层由调用方包 [YanamixModalSheet]。
 */
@Composable
fun MediaCardDisplayStyleSheet(
    selected: MediaCardDisplayStyle,
    onSelect: (MediaCardDisplayStyle) -> Unit,
    title: String = mediaBrowseSheetStrings().display,
    label: (MediaCardDisplayStyle) -> String = mediaBrowseSheetStrings()::displayStyleLabel,
) {
    Column(verticalArrangement = Arrangement.spacedBy(spacingXS)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS),
        )
        MediaCardDisplayStyle.entries.forEach { style ->
            YanamixSelectionRow(
                title = label(style),
                selected = style == selected,
                onClick = { onSelect(style) },
            )
        }
        Spacer(modifier = Modifier.height(spacingL))
    }
}

/**
 * 媒体筛选 sheet 内容（收藏 [FavoritesFilterSheet] 同构：多选行 + 子弹窗）。
 * 外层由调用方包 [YanamixModalSheet]。
 *
 * @param showPlaybackFilter 是否显示播放状态字段（库「全部」可关，收藏可开）。
 */
@Composable
fun MediaItemFilterSheet(
    filter: MediaItemFilterState,
    options: MediaItemFilterOptions,
    onApply: (MediaItemFilterState) -> Unit,
    onConfirm: () -> Unit,
    showPlaybackFilter: Boolean = true,
    strings: MediaBrowseSheetStrings = mediaBrowseSheetStrings(),
) {
    var draftFilter by remember(filter) { mutableStateOf(filter) }
    var activePicker by remember { mutableStateOf<MediaFilterPicker?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = spacingL),
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL, vertical = spacingS),
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.filter,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            YanamixTextButton(
                text = strings.resetDefaults,
                onClick = { draftFilter = MediaItemFilterState() },
            )
            YanamixButton(
                text = strings.confirm,
                onClick = {
                    onApply(draftFilter)
                    onConfirm()
                },
            )
        }
        if (showPlaybackFilter) {
            MediaPlaybackField(
                playback = draftFilter.playback,
                strings = strings,
                onPlaybackChange = { draftFilter = draftFilter.copy(playback = it) },
            )
        }
        MediaFilterPickerRow(
            title = strings.genres,
            selectedLabels = options.genres.filter { it in draftFilter.selectedGenres },
            onClick = { activePicker = MediaFilterPicker.Genres },
        )
        MediaFilterPickerRow(
            title = strings.tags,
            selectedLabels = options.tags.filter { it in draftFilter.selectedTags },
            onClick = { activePicker = MediaFilterPicker.Tags },
        )
        MediaFilterPickerRow(
            title = strings.years,
            selectedLabels = options.yearDecades
                .filter { it in draftFilter.selectedYearDecades }
                .map { strings.decadeLabel(it) } +
                options.years.filter { it in draftFilter.selectedYears }.map { it.toString() },
            onClick = { activePicker = MediaFilterPicker.Years },
        )
        MediaFilterPickerRow(
            title = strings.officialRating,
            selectedLabels = options.ratings.filter { it in draftFilter.selectedRatings },
            onClick = { activePicker = MediaFilterPicker.Ratings },
        )
    }

    when (activePicker) {
        MediaFilterPicker.Genres -> MediaMultiSelectDialog(
            title = strings.genres,
            items = options.genres,
            selectedItems = draftFilter.selectedGenres,
            confirmText = strings.confirm,
            onSelectionChange = { draftFilter = draftFilter.copy(selectedGenres = it) },
            onDismiss = { activePicker = null },
        )
        MediaFilterPicker.Tags -> MediaMultiSelectDialog(
            title = strings.tags,
            items = options.tags,
            selectedItems = draftFilter.selectedTags,
            confirmText = strings.confirm,
            onSelectionChange = { draftFilter = draftFilter.copy(selectedTags = it) },
            onDismiss = { activePicker = null },
        )
        MediaFilterPicker.Years -> MediaYearDialog(
            decades = options.yearDecades,
            years = options.years,
            selectedDecades = draftFilter.selectedYearDecades,
            selectedYears = draftFilter.selectedYears,
            strings = strings,
            onDecadeSelectionChange = { draftFilter = draftFilter.copy(selectedYearDecades = it) },
            onYearSelectionChange = { draftFilter = draftFilter.copy(selectedYears = it) },
            onDismiss = { activePicker = null },
        )
        MediaFilterPicker.Ratings -> MediaMultiSelectDialog(
            title = strings.officialRating,
            items = options.ratings,
            selectedItems = draftFilter.selectedRatings,
            confirmText = strings.confirm,
            onSelectionChange = { draftFilter = draftFilter.copy(selectedRatings = it) },
            onDismiss = { activePicker = null },
        )
        null -> Unit
    }
}

fun List<MediaItem>.toMediaItemFilterOptions(): MediaItemFilterOptions {
    val years = mapNotNull { it.productionYear }.distinct().sortedDescending()
    return MediaItemFilterOptions(
        genres = flatMap { it.genres }.filter { it.isNotBlank() }.distinct().sorted(),
        tags = flatMap { it.tags }.filter { it.isNotBlank() }.distinct().sorted(),
        years = years,
        yearDecades = years.toYearDecades(),
        ratings = mapNotNull { it.contentRating?.takeIf { r -> r.isNotBlank() } }.distinct().sorted(),
    )
}

fun List<MediaItem>.applyMediaItemFilter(filter: MediaItemFilterState): List<MediaItem> =
    filter { item ->
        (filter.selectedGenres.isEmpty() || item.genres.any { it in filter.selectedGenres }) &&
            (filter.selectedTags.isEmpty() || item.tags.any { it in filter.selectedTags }) &&
            item.matchesYearFilter(filter) &&
            (filter.selectedRatings.isEmpty() || item.contentRating in filter.selectedRatings) &&
            item.matchesPlayback(filter.playback)
    }

private fun MediaItem.matchesYearFilter(filter: MediaItemFilterState): Boolean {
    if (filter.selectedYears.isEmpty() && filter.selectedYearDecades.isEmpty()) return true
    val year = productionYear ?: return false
    return year in filter.selectedYears || year.toYearDecade() in filter.selectedYearDecades
}

private fun MediaItem.matchesPlayback(filter: MediaPlaybackFilter): Boolean = when (filter) {
    MediaPlaybackFilter.All -> true
    MediaPlaybackFilter.Unwatched ->
        watchedState == null || watchedState?.status == WatchStatus.Unwatched
    MediaPlaybackFilter.InProgress -> watchedState?.status == WatchStatus.InProgress
    MediaPlaybackFilter.Watched -> watchedState?.status == WatchStatus.Watched
}

private fun Int.toYearDecade(): Int = this / 10 * 10

private fun Iterable<Int>.toYearDecades(): List<Int> =
    map { it.toYearDecade() }.distinct().sortedDescending()

private enum class MediaFilterPicker { Genres, Tags, Years, Ratings }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaPlaybackField(
    playback: MediaPlaybackFilter,
    strings: MediaBrowseSheetStrings,
    onPlaybackChange: (MediaPlaybackFilter) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL)) {
        Column(verticalArrangement = Arrangement.spacedBy(spacingXS)) {
            Text(
                text = strings.playbackStatus,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            YanamixActionSurface(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
                contentDescription = strings.playbackStatus,
                shape = RoundedCornerShape(cornerRadiusM),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                contentPadding = PaddingValues(horizontal = spacingM, vertical = spacingM),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = strings.playbackFieldValue(playback),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(imageVector = Icons.Filled.ArrowDropDown, contentDescription = null)
                }
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            MediaPlaybackFilter.entries.forEach { item ->
                DropdownMenuItem(
                    text = { Text(strings.playbackFieldValue(item)) },
                    onClick = {
                        onPlaybackChange(item)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun MediaFilterPickerRow(
    title: String,
    selectedLabels: List<String>,
    onClick: () -> Unit,
) {
    YanamixActionSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        contentDescription = title,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(horizontal = spacingL, vertical = spacingM),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(spacingS)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Icon(imageVector = Icons.Filled.Add, contentDescription = null)
            }
            if (selectedLabels.isNotEmpty()) {
                Text(
                    text = selectedLabels.joinToString(stringResource(Res.string.common_list_separator)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MediaMultiSelectDialog(
    title: String,
    items: List<String>,
    selectedItems: Set<String>,
    confirmText: String,
    onSelectionChange: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(primaryText = confirmText, onPrimaryClick = onDismiss)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            items.forEach { item ->
                YanamixCheckboxRow(
                    title = item,
                    checked = item in selectedItems,
                    onCheckedChange = { checked ->
                        onSelectionChange(
                            if (checked) selectedItems + item else selectedItems - item,
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
        }
    }
}

@Composable
private fun MediaYearDialog(
    decades: List<Int>,
    years: List<Int>,
    selectedDecades: Set<Int>,
    selectedYears: Set<Int>,
    strings: MediaBrowseSheetStrings,
    onDecadeSelectionChange: (Set<Int>) -> Unit,
    onYearSelectionChange: (Set<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    YanamixDialog(
        title = strings.years,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(primaryText = strings.confirm, onPrimaryClick = onDismiss)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            Text(
                text = strings.decades,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS),
            )
            decades.forEach { decade ->
                YanamixCheckboxRow(
                    title = strings.decadeLabel(decade),
                    checked = decade in selectedDecades,
                    onCheckedChange = { checked ->
                        onDecadeSelectionChange(
                            if (checked) selectedDecades + decade else selectedDecades - decade,
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
            Text(
                text = strings.years,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS),
            )
            years.forEach { year ->
                YanamixCheckboxRow(
                    title = year.toString(),
                    checked = year in selectedYears,
                    onCheckedChange = { checked ->
                        onYearSelectionChange(
                            if (checked) selectedYears + year else selectedYears - year,
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
            Spacer(modifier = Modifier.height(spacingL))
        }
    }
}

data class MediaBrowseSheetStrings(
    val filter: String,
    val display: String,
    val confirm: String,
    val resetDefaults: String,
    val genres: String,
    val tags: String,
    val years: String,
    val decades: String,
    val officialRating: String,
    val playbackStatus: String,
    val playbackAll: String,
    val playbackUnwatched: String,
    val playbackInProgress: String,
    val playbackWatched: String,
    val styleList: String,
    val stylePoster: String,
    val styleBackdrop: String,
    val styleBanner: String,
) {
    fun decadeLabel(decade: Int): String = "${decade}s"

    fun playbackFieldValue(playback: MediaPlaybackFilter): String = when (playback) {
        MediaPlaybackFilter.All -> playbackAll
        MediaPlaybackFilter.Unwatched -> playbackUnwatched
        MediaPlaybackFilter.InProgress -> playbackInProgress
        MediaPlaybackFilter.Watched -> playbackWatched
    }

    fun displayStyleLabel(style: MediaCardDisplayStyle): String = when (style) {
        MediaCardDisplayStyle.List -> styleList
        MediaCardDisplayStyle.PosterGrid -> stylePoster
        MediaCardDisplayStyle.BackdropCards -> styleBackdrop
        MediaCardDisplayStyle.BannerCards -> styleBanner
    }
}

@Composable
fun mediaBrowseSheetStrings(): MediaBrowseSheetStrings = MediaBrowseSheetStrings(
    filter = stringResource(Res.string.common_filter),
    display = stringResource(Res.string.common_display),
    confirm = stringResource(Res.string.common_confirm),
    resetDefaults = stringResource(Res.string.common_reset),
    genres = stringResource(Res.string.browse_genres),
    tags = stringResource(Res.string.browse_tags),
    years = stringResource(Res.string.browse_years),
    decades = stringResource(Res.string.browse_decades),
    officialRating = stringResource(Res.string.browse_official_rating),
    playbackStatus = stringResource(Res.string.browse_playback_status),
    playbackAll = stringResource(Res.string.common_all),
    playbackUnwatched = stringResource(Res.string.browse_playback_unwatched),
    playbackInProgress = stringResource(Res.string.browse_playback_in_progress),
    playbackWatched = stringResource(Res.string.browse_playback_watched),
    styleList = stringResource(Res.string.browse_style_list),
    stylePoster = stringResource(Res.string.browse_style_poster),
    styleBackdrop = stringResource(Res.string.browse_style_backdrop),
    styleBanner = stringResource(Res.string.browse_style_banner),
)
